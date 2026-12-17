SET LOCAL lock_timeout = '5s';

ALTER TABLE provider_poll_window
    ADD COLUMN search_attempts JSONB NOT NULL DEFAULT '{}' CHECK (jsonb_typeof(search_attempts) = 'object'),
    DROP CONSTRAINT provider_poll_window_provider_check,
    ADD CONSTRAINT provider_poll_window_provider_check
        CHECK (provider IN ('JOBICY', 'REMOTIVE', 'SOLID_JOBS', 'FREELANCEHUNT', 'JOOBLE'));
