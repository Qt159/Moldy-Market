-- Apply after 20261226-transfer-claims.sql. Re-runnable, no balance updates or backfill.
BEGIN;
SET LOCAL lock_timeout = '5s';

ALTER TABLE order_funds
    ADD COLUMN IF NOT EXISTS invalid_bank_reason varchar(255),
    ADD COLUMN IF NOT EXISTS fallback_wallet_owner_id uuid,
    DROP CONSTRAINT IF EXISTS order_funds_state_check,
    DROP CONSTRAINT IF EXISTS order_funds_invalid_bank_check;

ALTER TABLE order_funds
    ADD CONSTRAINT order_funds_state_check CHECK (
        state IN ('HELD', 'CAPTURED', 'REFUNDED', 'PENDING_BANK_TRANSFER',
                  'BANK_TRANSFER_COMPLETED', 'BANK_ACCOUNT_INVALID', 'RECONCILIATION_REQUIRED')
    ),
    ADD CONSTRAINT order_funds_invalid_bank_check CHECK (
        CASE WHEN state = 'BANK_ACCOUNT_INVALID' THEN
            settled_at IS NOT NULL AND transfer_evidence_file_id IS NULL
            AND transfer_claimed_by IS NOT NULL AND transfer_claimed_at IS NOT NULL
            AND settlement_requested_at IS NOT NULL AND fallback_wallet_owner_id IS NOT NULL
            AND seller_payout_amount > 0
            AND invalid_bank_reason IS NOT NULL AND length(btrim(invalid_bank_reason)) >= 5
        ELSE invalid_bank_reason IS NULL AND fallback_wallet_owner_id IS NULL END
    );
COMMIT;
