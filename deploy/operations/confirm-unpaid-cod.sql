-- Manual, per-order review only. Loading this file alone changes no rows.
-- The function only exists in the operator's session. Stop writers while reviewing.
-- After commit the normal settlement job can release this order to the verified owner.
CREATE OR REPLACE FUNCTION pg_temp.confirm_unpaid_cod(
    expected_id uuid, expected_code text, expected_owner uuid, expected_amount numeric,
    review_reference text, confirmed_not_paid boolean
) RETURNS void LANGUAGE plpgsql AS $review$
BEGIN
    IF confirmed_not_paid IS NOT TRUE OR review_reference IS NULL
       OR length(btrim(review_reference)) NOT BETWEEN 5 AND 160 THEN
        RAISE EXCEPTION 'Explicit unpaid confirmation and a review reference are required';
    END IF;
    PERFORM 1 FROM orders WHERE id = expected_id FOR UPDATE;
    PERFORM 1 FROM order_funds WHERE order_id = expected_id FOR UPDATE;
    UPDATE order_funds f
    SET state = 'HELD', reconciled_owner_id = expected_owner,
        reconciliation_reference = btrim(review_reference), reconciled_by = session_user,
        reconciled_at = clock_timestamp()
    FROM orders o
    JOIN stores s ON s.id = o.store_id
    JOIN users u ON u.id = s.owner_id
    JOIN checkout_groups c ON c.id = o.checkout_group_id
    JOIN payments p ON p.checkout_group_id = c.id
    WHERE f.order_id = o.id AND o.id = expected_id AND o.order_code = expected_code
      AND f.state = 'RECONCILIATION_REQUIRED' AND f.reconciled_at IS NULL
      AND f.settled_at IS NULL AND f.settlement_requested_at IS NULL
      AND f.transfer_evidence_file_id IS NULL AND f.transfer_claimed_by IS NULL
      AND o.order_status = 4 AND o.completed_at IS NOT NULL AND o.return_deadline <= now()
      AND o.cancelled_at IS NULL AND o.paid_at = f.recorded_at
      AND s.owner_id = expected_owner AND u.status = 'ACTIVE' AND u.id <> o.buyer_id
      AND expected_amount > 0 AND o.total_amount = expected_amount
      AND f.buyer_paid_amount = expected_amount AND f.seller_payout_amount = expected_amount
      AND c.status = 1 AND c.buyer_id = o.buyer_id AND c.total_amount = expected_amount
      AND p.method = 'COD' AND p.status = 'SUCCESSFUL' AND p.amount = expected_amount
      AND p.payer_id = o.buyer_id AND p.paid_at = o.paid_at
      AND NOT EXISTS (SELECT 1 FROM orders x WHERE x.checkout_group_id = c.id AND x.id <> o.id)
      AND NOT EXISTS (SELECT 1 FROM payments x WHERE x.checkout_group_id = c.id AND x.id <> p.id)
      AND NOT EXISTS (SELECT 1 FROM dispute_requests d WHERE d.order_id = o.id
                      AND d.status NOT IN ('REJECTED', 'CANCELLED'))
      AND NOT EXISTS (SELECT 1 FROM escrow_holds h WHERE lower(h.order_id) = o.id::text)
      AND NOT EXISTS (SELECT 1 FROM wallet_transaction t WHERE t.reference_id = o.id::text
                      OR t.idempotency_key = 'order-payout:' || o.id::text)
      AND NOT EXISTS (SELECT 1 FROM transfer_evidence e WHERE e.reference_id = o.id::text);
    IF NOT FOUND THEN
        RAISE EXCEPTION 'Order not eligible, already reviewed or inconsistent evidence';
    END IF;
END
$review$;
