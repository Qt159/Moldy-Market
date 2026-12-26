-- Read-only. A difference from today's owner is a review candidate, not proof
-- of mispayment. Check ownership at the time of settlement before acting.
SELECT o.id AS order_id, o.order_code, o.store_id, o.seller_id, s.owner_id,
       f.state, f.seller_payout_amount, f.settled_at,
       t.id AS payout_transaction_id, w.user_id AS wallet_recipient, t.amount,
       w.held_balance AS current_wallet_held_balance
FROM orders o
JOIN order_funds f ON f.order_id = o.id
LEFT JOIN stores s ON s.id = o.store_id
LEFT JOIN wallet_transaction t ON t.reference_type = 'ORDER_PAYOUT'
    AND t.reference_id = o.id::text
LEFT JOIN wallet w ON w.id = t.wallet_id
WHERE (o.store_id IS NOT NULL AND s.owner_id IS DISTINCT FROM o.seller_id)
   OR (t.id IS NOT NULL AND (w.user_id IS DISTINCT FROM COALESCE(s.owner_id, o.seller_id)
       OR t.amount IS DISTINCT FROM f.seller_payout_amount OR f.state NOT IN ('CAPTURED', 'BANK_ACCOUNT_INVALID')))
   OR (f.state IN ('CAPTURED', 'BANK_ACCOUNT_INVALID') AND f.seller_payout_amount > 0 AND t.id IS NULL)
   OR (f.state = 'PENDING_BANK_TRANSFER' AND f.seller_payout_amount = 0)
ORDER BY o.id, t.id;
