BEGIN;

SET LOCAL lock_timeout = '5s';

ALTER TABLE products DROP CONSTRAINT IF EXISTS products_status_check;
ALTER TABLE products ADD CONSTRAINT products_status_check
    CHECK (status IN ('ACTIVE', 'HIDDEN', 'SOLD', 'DELETED', 'REMOVED', 'PENDING_APPRAISAL'));

COMMIT;
