BEGIN;
SET LOCAL lock_timeout = '5s';

CREATE TABLE IF NOT EXISTS order_funds (
    order_id uuid PRIMARY KEY REFERENCES orders(id),
    buyer_paid_amount numeric(19, 2) NOT NULL CHECK (buyer_paid_amount >= 0),
    seller_payout_amount numeric(19, 2) NOT NULL CHECK (
        seller_payout_amount >= 0 AND seller_payout_amount <= buyer_paid_amount
    ),
    state varchar(30) NOT NULL,
    recorded_at timestamptz NOT NULL,
    settled_at timestamptz
);

-- Upgrade the original schema as well as creating a new one. In the original
-- script order_funds_check protects amounts, order_funds_check1 checks settled_at.
ALTER TABLE order_funds
    DROP CONSTRAINT IF EXISTS order_funds_state_check,
    DROP CONSTRAINT IF EXISTS order_funds_check1,
    DROP CONSTRAINT IF EXISTS order_funds_settlement_check,
    DROP CONSTRAINT IF EXISTS order_funds_bank_transfer_check;

ALTER TABLE order_funds
    ALTER COLUMN state TYPE varchar(30),
    ADD COLUMN IF NOT EXISTS settlement_bank_name varchar(150),
    ADD COLUMN IF NOT EXISTS settlement_bank_account_number varchar(100),
    ADD COLUMN IF NOT EXISTS settlement_bank_account_holder varchar(150),
    ADD COLUMN IF NOT EXISTS settlement_requested_at timestamptz,
    ADD COLUMN IF NOT EXISTS transfer_evidence_file_id uuid;

ALTER TABLE order_funds
    ADD CONSTRAINT order_funds_state_check CHECK (
        state IN ('HELD', 'CAPTURED', 'REFUNDED', 'PENDING_BANK_TRANSFER', 'BANK_TRANSFER_COMPLETED',
                  'BANK_ACCOUNT_INVALID', 'RECONCILIATION_REQUIRED')
    ),
    ADD CONSTRAINT order_funds_settlement_check CHECK (
        (state IN ('HELD', 'PENDING_BANK_TRANSFER', 'RECONCILIATION_REQUIRED')) = (settled_at IS NULL)
    ),
    ADD CONSTRAINT order_funds_bank_transfer_check CHECK (
        state NOT IN ('PENDING_BANK_TRANSFER', 'BANK_TRANSFER_COMPLETED') OR (
            settlement_requested_at IS NOT NULL
            AND NULLIF(btrim(settlement_bank_name), '') IS NOT NULL
            AND NULLIF(btrim(settlement_bank_account_number), '') IS NOT NULL
            AND NULLIF(btrim(settlement_bank_account_holder), '') IS NOT NULL
            AND (state = 'BANK_TRANSFER_COMPLETED') = (transfer_evidence_file_id IS NOT NULL)
        )
    );

CREATE INDEX IF NOT EXISTS idx_orders_settlement_deadline
    ON orders (order_status, return_deadline, id);

COMMIT;
