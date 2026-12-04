SET LOCAL lock_timeout = '5s';

ALTER TABLE offer_content_revision ADD COLUMN source_metadata JSONB
    CHECK (source_metadata IS NULL OR jsonb_typeof(source_metadata) = 'object');

CREATE TABLE provider_poll_window (
    provider TEXT PRIMARY KEY CHECK (provider IN ('JOBICY', 'REMOTIVE')),
    next_at TIMESTAMPTZ NOT NULL
);
