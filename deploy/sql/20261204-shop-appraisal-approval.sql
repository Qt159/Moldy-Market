BEGIN;

SET LOCAL lock_timeout = '5s';

ALTER TABLE stores ADD COLUMN IF NOT EXISTS appraisal_rejections integer NOT NULL DEFAULT 0;
ALTER TABLE stores ADD COLUMN IF NOT EXISTS appraisal_cooldown_until timestamptz;
ALTER TABLE products ADD COLUMN IF NOT EXISTS verified_appraiser_id uuid;

ALTER TABLE appraisal_assignments DROP CONSTRAINT IF EXISTS appraisal_assignments_source_type_check;
ALTER TABLE appraisal_assignments ADD CONSTRAINT appraisal_assignments_source_type_check
    CHECK (source_type IN ('SELLER_INVITATION', 'APPRAISER_APPLICATION', 'DIRECT_CLAIM'));

COMMIT;
