-- Before enabling the new endpoints, reconcile pending manual transfers against bank statements.
-- Keep the original administrator for any payment already sent. Never resend to recover evidence.
ALTER TABLE order_funds ADD COLUMN IF NOT EXISTS transfer_claimed_by uuid;
ALTER TABLE order_funds ADD COLUMN IF NOT EXISTS transfer_claimed_at timestamptz;
ALTER TABLE withdrawal ADD COLUMN IF NOT EXISTS transfer_claimed_by uuid;
ALTER TABLE withdrawal ADD COLUMN IF NOT EXISTS transfer_claimed_at timestamptz;
