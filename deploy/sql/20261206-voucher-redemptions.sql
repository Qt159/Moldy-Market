BEGIN;
SET LOCAL lock_timeout = '5s';

CREATE TABLE IF NOT EXISTS voucher_redemptions (
    voucher_id uuid NOT NULL REFERENCES vouchers(id),
    user_id uuid NOT NULL REFERENCES users(id),
    checkout_id uuid NOT NULL UNIQUE REFERENCES checkout_groups(id),
    PRIMARY KEY (voucher_id, user_id)
);

-- Preserve existing paid uses ahead of open checkouts. Checkout statuses are stored as ordinals.
INSERT INTO voucher_redemptions (voucher_id, user_id, checkout_id)
SELECT DISTINCT ON (c.voucher_id, c.buyer_id) c.voucher_id, c.buyer_id, c.id
FROM checkout_groups c
JOIN vouchers v ON v.id = c.voucher_id
JOIN users u ON u.id = c.buyer_id
WHERE c.status IN (0, 1, 4)
ORDER BY c.voucher_id, c.buyer_id, CASE WHEN c.status = 1 THEN 0 ELSE 1 END, c.id
ON CONFLICT DO NOTHING;

COMMIT;
