BEGIN;
SET LOCAL lock_timeout = '5s';

ALTER TABLE users ADD COLUMN IF NOT EXISTS locked_until timestamptz;
ALTER TABLE user_status_history ADD COLUMN IF NOT EXISTS locked_until timestamptz;
ALTER TABLE stores
    ADD COLUMN IF NOT EXISTS blocked_reason varchar(255),
    ADD COLUMN IF NOT EXISTS blocked_at timestamptz,
    ADD COLUMN IF NOT EXISTS blocked_by uuid,
    ADD COLUMN IF NOT EXISTS blocked_by_owner_lock boolean NOT NULL DEFAULT false;

COMMIT;
