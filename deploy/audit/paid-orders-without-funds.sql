-- Read only. Keep unresolved collections visible even after a non-payable
-- reconciliation entry has been created.
-- A missing ledger entry does not establish that a payout or refund is due.
-- Reconcile bank evidence, legacy escrow and wallet history before any repair.
SELECT o.id AS order_id, o.order_code, o.order_status, o.total_amount,
       coalesce(f.state, 'MISSING') AS ledger_status,
       o.paid_at, o.return_deadline,
       EXISTS (SELECT 1 FROM escrow_holds h
               WHERE lower(h.order_id) = o.id::text) AS has_legacy_escrow,
       count(t.id) FILTER (WHERE t.reference_type = 'ORDER_PAYOUT') AS wallet_payouts,
       count(t.id) FILTER (WHERE t.reference_type <> 'ORDER_PAYOUT') AS wallet_refunds,
       count(t.id) FILTER (WHERE t.reference_type <> 'ORDER_PAYOUT'
                           AND w.user_id = o.buyer_id AND t.amount = o.total_amount)
           AS matching_buyer_refunds
FROM orders o
LEFT JOIN order_funds f ON f.order_id = o.id
LEFT JOIN wallet_transaction t ON t.reference_id = o.id::text
    AND t.reference_type IN ('ORDER_PAYOUT', 'DISPUTE_REFUND', 'ADMIN_ORDER_REFUND', 'SELLER_CANCEL_REFUND')
LEFT JOIN wallet w ON w.id = t.wallet_id
WHERE o.paid_at IS NOT NULL
  AND (f.order_id IS NULL OR f.state = 'RECONCILIATION_REQUIRED')
GROUP BY o.id, f.state
ORDER BY o.paid_at, o.id;
