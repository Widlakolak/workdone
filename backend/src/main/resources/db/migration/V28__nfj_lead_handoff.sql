CREATE TABLE nfj_lead_handoff (
    provider_namespace TEXT NOT NULL CHECK (provider_namespace = 'nofluffjobs'),
    external_id TEXT NOT NULL,
    request_sha256 TEXT NOT NULL CHECK (request_sha256 ~ '^[0-9a-f]{64}$'),
    offer_id UUID NOT NULL,
    offer_revision BIGINT NOT NULL,
    observation TEXT NOT NULL CHECK (observation IN ('CREATED', 'EXISTING')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT statement_timestamp(),
    PRIMARY KEY (provider_namespace, external_id),
    FOREIGN KEY (provider_namespace, external_id) REFERENCES email_alert_lead (provider_namespace, external_id),
    FOREIGN KEY (offer_id, offer_revision) REFERENCES offer_content_revision (offer_id, id)
);
