-- Run after 20261226-invalid-settlement-account.sql, with application writers stopped.
-- Install the guarantees missing from Hibernate-created ledgers. Never change a
-- wallet, replace an existing ledger entry, or infer that a legacy payout is due.
BEGIN;
SET LOCAL lock_timeout = '5s';
LOCK TABLE orders, checkout_groups, payments, dispute_requests, wallet,
    wallet_transaction, escrow_holds, transfer_evidence IN SHARE MODE;

ALTER TABLE order_funds
    ADD COLUMN IF NOT EXISTS reconciled_owner_id uuid,
    ADD COLUMN IF NOT EXISTS reconciliation_reference varchar(160),
    ADD COLUMN IF NOT EXISTS reconciled_at timestamptz,
    ADD COLUMN IF NOT EXISTS reconciled_by text,
    ALTER COLUMN order_id SET NOT NULL,
    ALTER COLUMN buyer_paid_amount SET NOT NULL,
    ALTER COLUMN seller_payout_amount SET NOT NULL,
    DROP CONSTRAINT IF EXISTS order_funds_amount_bounds,
    DROP CONSTRAINT IF EXISTS order_funds_state_check,
    DROP CONSTRAINT IF EXISTS order_funds_settlement_check,
    DROP CONSTRAINT IF EXISTS order_funds_reconciliation_check,
    DROP CONSTRAINT IF EXISTS order_funds_review_trace_check;

-- Keep an equivalent, non-cascading FK even when its name differs.
DO $migration$
DECLARE existing_fk name;
BEGIN
    SELECT c.conname INTO existing_fk
    FROM pg_constraint c
    JOIN pg_attribute a ON a.attrelid = c.conrelid AND c.conkey = ARRAY[a.attnum]
    JOIN pg_attribute b ON b.attrelid = c.confrelid AND c.confkey = ARRAY[b.attnum]
    WHERE c.contype = 'f' AND c.conrelid = 'order_funds'::regclass
      AND c.confrelid = 'orders'::regclass AND a.attname = 'order_id' AND b.attname = 'id'
      AND c.confdeltype IN ('a', 'r');
    IF existing_fk IS NULL THEN
        ALTER TABLE order_funds ADD CONSTRAINT order_funds_order_id_fkey
            FOREIGN KEY (order_id) REFERENCES orders(id);
    ELSE
        EXECUTE format('ALTER TABLE order_funds VALIDATE CONSTRAINT %I', existing_fk);
    END IF;
END
$migration$;

-- Validation is atomic. Bad existing rows must be investigated, not deleted or clamped.
ALTER TABLE order_funds
    ADD CONSTRAINT order_funds_amount_bounds CHECK (
        buyer_paid_amount >= 0 AND buyer_paid_amount < 'Infinity'::numeric
        AND seller_payout_amount BETWEEN 0 AND buyer_paid_amount
    ),
    ADD CONSTRAINT order_funds_state_check CHECK (
        state IN ('HELD', 'CAPTURED', 'REFUNDED', 'PENDING_BANK_TRANSFER',
                  'BANK_TRANSFER_COMPLETED', 'BANK_ACCOUNT_INVALID', 'RECONCILIATION_REQUIRED')
    ),
    ADD CONSTRAINT order_funds_settlement_check CHECK (
        (state IN ('HELD', 'PENDING_BANK_TRANSFER', 'RECONCILIATION_REQUIRED')) = (settled_at IS NULL)
    ),
    ADD CONSTRAINT order_funds_review_trace_check CHECK (
        num_nonnulls(reconciled_owner_id, reconciliation_reference, reconciled_at, reconciled_by) = 0
        OR (num_nonnulls(reconciled_owner_id, reconciliation_reference, reconciled_at, reconciled_by) = 4
            AND state <> 'RECONCILIATION_REQUIRED' AND length(btrim(reconciliation_reference)) >= 5)
    ),
    ADD CONSTRAINT order_funds_reconciliation_check CHECK (
        state <> 'RECONCILIATION_REQUIRED' OR (
            settlement_requested_at IS NULL AND transfer_evidence_file_id IS NULL
            AND transfer_claimed_by IS NULL AND transfer_claimed_at IS NULL
        )
    );

-- Only reconstruct verifiable single-order legacy COD collections.
-- Order status is ordinal (4 COMPLETED, 8 REFUNDED), checkout status 1 is PAID.
-- Ambiguous collections stay in the audit report for manual investigation.
WITH collected AS (
    SELECT o.id, o.order_status, o.buyer_id, o.seller_id, o.total_amount, o.paid_at
    FROM orders o
    JOIN checkout_groups c ON c.id = o.checkout_group_id
    JOIN payments p ON p.checkout_group_id = c.id
    WHERE o.order_status IN (4, 8) AND o.paid_at IS NOT NULL AND o.total_amount > 0
      AND c.status = 1 AND c.buyer_id = o.buyer_id AND c.total_amount = o.total_amount
      AND p.status = 'SUCCESSFUL' AND p.method = 'COD' AND p.payer_id = o.buyer_id
      AND p.paid_at = o.paid_at AND p.amount = o.total_amount
      AND NOT EXISTS (SELECT 1 FROM orders other WHERE other.checkout_group_id = c.id AND other.id <> o.id)
      AND NOT EXISTS (SELECT 1 FROM payments other WHERE other.checkout_group_id = c.id AND other.id <> p.id)
      AND NOT EXISTS (SELECT 1 FROM escrow_holds h WHERE lower(h.order_id) = o.id::text)
      AND NOT EXISTS (SELECT 1 FROM order_funds f WHERE f.order_id = o.id)
), verified_refunds AS (
    SELECT o.id, coalesce(t.created_at, d.reviewed_at) AS refunded_at
    FROM collected o
    JOIN dispute_requests d ON d.order_id = o.id AND d.status = 'APPROVED'
        AND d.buyer_id = o.buyer_id AND d.seller_id = o.seller_id
    JOIN wallet_transaction t ON t.reference_id = o.id::text AND t.reference_type = 'DISPUTE_REFUND'
        AND t.transaction_type = 'REFUND' AND t.amount = o.total_amount
        AND t.idempotency_key = 'dispute-refund:' || o.id::text
    JOIN wallet w ON w.id = t.wallet_id AND w.user_id = o.buyer_id
    WHERE o.order_status = 8 AND d.reviewed_at >= o.paid_at
      AND coalesce(t.created_at, d.reviewed_at) >= o.paid_at
      AND NOT EXISTS (SELECT 1 FROM dispute_requests x WHERE x.order_id = o.id AND x.id <> d.id
                      AND x.status <> 'CANCELLED')
      AND NOT EXISTS (SELECT 1 FROM wallet_transaction x WHERE x.reference_id = o.id::text AND x.id <> t.id)
      AND NOT EXISTS (SELECT 1 FROM transfer_evidence e WHERE e.reference_id = o.id::text
                      AND e.reference_type = 'ORDER_PAYOUT')
)
INSERT INTO order_funds (order_id, buyer_paid_amount, seller_payout_amount, recorded_at, state, settled_at)
SELECT o.id, o.total_amount, o.total_amount, o.paid_at,
       CASE WHEN r.id IS NOT NULL THEN 'REFUNDED' ELSE 'RECONCILIATION_REQUIRED' END, r.refunded_at
FROM collected o LEFT JOIN verified_refunds r ON r.id = o.id
ON CONFLICT (order_id) DO NOTHING;
COMMIT;
