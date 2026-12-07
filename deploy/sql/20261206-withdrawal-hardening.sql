BEGIN;
SET LOCAL lock_timeout = '5s';

ALTER TABLE withdrawal ADD COLUMN IF NOT EXISTS version bigint NOT NULL DEFAULT 0;
DO $migration$
DECLARE old_constraint text;
BEGIN
    FOR old_constraint IN
        SELECT c.conname FROM pg_constraint c
        JOIN pg_attribute a ON a.attrelid = c.conrelid AND ARRAY[a.attnum] = c.conkey
        WHERE c.conrelid = 'withdrawal'::regclass AND c.contype = 'u'
          AND a.attname = 'idempotency_key'
    LOOP
        EXECUTE format('ALTER TABLE withdrawal DROP CONSTRAINT %I', old_constraint);
    END LOOP;
END $migration$;
CREATE UNIQUE INDEX IF NOT EXISTS uq_withdrawal_wallet_idempotency
    ON withdrawal (wallet_id, idempotency_key);
COMMIT;
