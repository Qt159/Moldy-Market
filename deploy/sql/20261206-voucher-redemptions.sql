BEGIN;
SET LOCAL lock_timeout = '5s';

CREATE TABLE IF NOT EXISTS voucher_redemptions (
    voucher_id uuid NOT NULL REFERENCES vouchers(id),
    user_id uuid NOT NULL REFERENCES users(id),
    checkout_id uuid NOT NULL REFERENCES checkout_groups(id),
    PRIMARY KEY (voucher_id, user_id)
);

-- One checkout can use both a store and a platform voucher.
ALTER TABLE voucher_redemptions DROP CONSTRAINT IF EXISTS voucher_redemptions_checkout_id_key;
CREATE UNIQUE INDEX IF NOT EXISTS uq_voucher_redemption_checkout_voucher
    ON voucher_redemptions (checkout_id, voucher_id);

-- Backfill only legacy checkouts. Never recreate a released redemption on a rerun.
INSERT INTO voucher_redemptions (voucher_id, user_id, checkout_id)
SELECT DISTINCT ON (c.voucher_id, c.buyer_id) c.voucher_id, c.buyer_id, c.id
FROM checkout_groups c
JOIN vouchers v ON v.id = c.voucher_id
JOIN users u ON u.id = c.buyer_id
WHERE c.status IN (0, 1, 4)
  AND NOT EXISTS (SELECT 1 FROM checkout_vouchers cv WHERE cv.checkout_group_id = c.id)
  AND NOT EXISTS (SELECT 1 FROM orders o WHERE o.checkout_group_id = c.id AND o.cancelled_at IS NOT NULL)
ORDER BY c.voucher_id, c.buyer_id, CASE WHEN c.status = 1 THEN 0 ELSE 1 END, c.id
ON CONFLICT DO NOTHING;

COMMIT;
