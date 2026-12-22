ALTER TABLE email_alert_lead
    ADD COLUMN first_observed_at TIMESTAMPTZ,
    ADD COLUMN last_observed_at TIMESTAMPTZ,
    ADD CHECK (first_observed_at <= last_observed_at);

ALTER TABLE email_alert_message
    ADD COLUMN identity_conflict_count INTEGER NOT NULL DEFAULT 0 CHECK (identity_conflict_count BETWEEN 0 AND conflict_count),
    ADD COLUMN title_change_count INTEGER NOT NULL DEFAULT 0 CHECK (title_change_count BETWEEN 0 AND conflict_count),
    ADD COLUMN company_conflict_count INTEGER NOT NULL DEFAULT 0 CHECK (company_conflict_count BETWEEN 0 AND conflict_count),
    ADD COLUMN location_conflict_count INTEGER NOT NULL DEFAULT 0 CHECK (location_conflict_count BETWEEN 0 AND conflict_count),
    ADD COLUMN internal_conflict_count INTEGER NOT NULL DEFAULT 0 CHECK (internal_conflict_count >= 0);

CREATE TABLE email_alert_observation (
    mailbox_key TEXT NOT NULL,
    message_id_sha256 TEXT NOT NULL,
    parser_version INTEGER NOT NULL,
    provider_namespace TEXT NOT NULL,
    external_id TEXT NOT NULL,
    PRIMARY KEY (mailbox_key, message_id_sha256, parser_version, provider_namespace, external_id),
    FOREIGN KEY (mailbox_key, message_id_sha256, parser_version)
        REFERENCES email_alert_message DEFERRABLE INITIALLY DEFERRED,
    FOREIGN KEY (provider_namespace, external_id) REFERENCES email_alert_lead
);

CREATE INDEX email_alert_observation_lead_idx ON email_alert_observation (provider_namespace, external_id);
