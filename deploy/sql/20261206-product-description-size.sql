BEGIN;
SET LOCAL lock_timeout = '5s';
ALTER TABLE products ALTER COLUMN description TYPE varchar(2000);
COMMIT;
