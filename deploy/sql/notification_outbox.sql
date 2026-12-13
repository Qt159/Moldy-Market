CREATE TABLE IF NOT EXISTS notification_outbox (
    id uuid PRIMARY KEY,
    event_id varchar(36) NOT NULL,
    notification_id varchar(36) NOT NULL,
    aggregate_type varchar(80) NOT NULL,
    aggregate_id varchar(160) NOT NULL,
    event_type varchar(160) NOT NULL,
    payload jsonb NOT NULL,
    status varchar(20) NOT NULL DEFAULT 'PENDING'
        CHECK (status IN ('PENDING', 'PROCESSING', 'PUBLISHED', 'FAILED')),
    retry_count integer NOT NULL DEFAULT 0,
    next_attempt_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    locked_until timestamptz,
    lock_token uuid,
    last_error varchar(1000),
    published_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_notification_outbox_event_id UNIQUE (event_id)
);

CREATE INDEX IF NOT EXISTS idx_notification_outbox_poll
    ON notification_outbox (status, next_attempt_at, created_at, id);

CREATE INDEX IF NOT EXISTS idx_notification_outbox_processing_lease
    ON notification_outbox (status, locked_until);
