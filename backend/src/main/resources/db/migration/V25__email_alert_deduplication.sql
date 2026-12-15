CREATE TABLE email_alert_message (
    mailbox_key TEXT NOT NULL CHECK (mailbox_key ~ '^[A-Za-z0-9_-]{1,64}$'),
    message_id_sha256 TEXT NOT NULL CHECK (message_id_sha256 ~ '^[0-9a-f]{64}$'),
    parser_version INTEGER NOT NULL CHECK (parser_version > 0),
    outcome TEXT NOT NULL CHECK (outcome IN ('PARSED', 'NO_LEADS', 'UNSUPPORTED_MIME')),
    lead_count INTEGER NOT NULL CHECK (lead_count >= 0),
    inserted_count INTEGER NOT NULL CHECK (inserted_count >= 0),
    duplicate_count INTEGER NOT NULL CHECK (duplicate_count >= 0),
    existing_offer_count INTEGER NOT NULL CHECK (existing_offer_count >= 0),
    conflict_count INTEGER NOT NULL CHECK (conflict_count >= 0),
    processed_at TIMESTAMPTZ NOT NULL DEFAULT statement_timestamp(),
    PRIMARY KEY (mailbox_key, message_id_sha256, parser_version),
    CHECK ((outcome = 'PARSED') = (lead_count > 0)),
    CHECK (lead_count = inserted_count + duplicate_count + existing_offer_count + conflict_count)
);

CREATE TABLE email_alert_lead (
    provider_namespace TEXT NOT NULL CHECK (provider_namespace <> ''),
    external_id TEXT NOT NULL CHECK (external_id <> ''),
    canonical_url TEXT NOT NULL UNIQUE CHECK (canonical_url <> ''),
    title TEXT NOT NULL CHECK (title <> ''),
    company TEXT,
    location TEXT,
    state TEXT NOT NULL DEFAULT 'UNVERIFIED_INCOMPLETE' CHECK (state = 'UNVERIFIED_INCOMPLETE'),
    PRIMARY KEY (provider_namespace, external_id)
);
