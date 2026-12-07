BEGIN;
SET LOCAL lock_timeout = '5s';

CREATE TABLE IF NOT EXISTS order_funds (
    order_id uuid PRIMARY KEY REFERENCES orders(id),
    buyer_paid_amount numeric(19, 2) NOT NULL CHECK (buyer_paid_amount >= 0),
    seller_payout_amount numeric(19, 2) NOT NULL CHECK (
        seller_payout_amount >= 0 AND seller_payout_amount <= buyer_paid_amount
    ),
    state varchar(20) NOT NULL CHECK (state IN ('HELD', 'CAPTURED', 'REFUNDED')),
    recorded_at timestamptz NOT NULL,
    settled_at timestamptz,
    CHECK ((state = 'HELD' AND settled_at IS NULL) OR (state <> 'HELD' AND settled_at IS NOT NULL))
);

CREATE INDEX IF NOT EXISTS idx_orders_settlement_deadline
    ON orders (order_status, return_deadline, id);

COMMIT;
