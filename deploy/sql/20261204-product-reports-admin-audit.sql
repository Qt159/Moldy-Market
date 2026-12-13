BEGIN;

CREATE TABLE IF NOT EXISTS product_reports (
    id uuid PRIMARY KEY,
    product_id uuid NOT NULL,
    product_title varchar(255) NOT NULL,
    reporter_id uuid NOT NULL,
    reason varchar(20) NOT NULL CHECK (reason IN ('MISLEADING', 'PROHIBITED', 'SPAM', 'OTHER')),
    detail varchar(500),
    status varchar(20) NOT NULL CHECK (status IN ('PENDING', 'DISMISSED', 'REMOVED')),
    created_at timestamptz NOT NULL,
    resolved_at timestamptz,
    resolution varchar(500)
);

CREATE UNIQUE INDEX IF NOT EXISTS product_reports_unique_pending
    ON product_reports (product_id, reporter_id) WHERE status = 'PENDING';
CREATE INDEX IF NOT EXISTS product_reports_reporter_created_idx
    ON product_reports (reporter_id, created_at DESC, id DESC);
CREATE INDEX IF NOT EXISTS product_reports_status_created_idx
    ON product_reports (status, created_at DESC, id DESC);

CREATE TABLE IF NOT EXISTS admin_audit_entries (
    id uuid PRIMARY KEY,
    actor_id uuid NOT NULL,
    action varchar(40) NOT NULL,
    target_id uuid NOT NULL,
    before_status varchar(40) NOT NULL,
    after_status varchar(40) NOT NULL,
    created_at timestamptz NOT NULL
);

CREATE INDEX IF NOT EXISTS admin_audit_created_idx
    ON admin_audit_entries (created_at DESC, id DESC);
CREATE INDEX IF NOT EXISTS admin_audit_action_created_idx
    ON admin_audit_entries (action, created_at DESC, id DESC);

COMMIT;
