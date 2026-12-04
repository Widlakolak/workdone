SET LOCAL lock_timeout = '5s';

ALTER TABLE job_offers ALTER COLUMN source_url DROP NOT NULL;
ALTER TABLE offer_lifecycle
    ALTER COLUMN actionable_url DROP NOT NULL,
    ADD CHECK (actionable_url IS NOT NULL OR NOT notifications_allowed);
ALTER TABLE offer_content_revision
    ALTER COLUMN source_url DROP NOT NULL,
    DROP CONSTRAINT offer_content_revision_provenance_check,
    ADD CHECK (provenance IN ('LEGACY_IMPORT', 'PROVIDER', 'MANUAL')),
    ADD CHECK (source_url IS NOT NULL OR provenance = 'MANUAL');

CREATE TABLE manual_offer_text_identity (
    content_hash TEXT PRIMARY KEY CHECK (length(content_hash) = 64),
    offer_id UUID NOT NULL REFERENCES job_offers (id)
);
CREATE INDEX idx_manual_offer_text_offer ON manual_offer_text_identity (offer_id);

CREATE OR REPLACE FUNCTION require_active_offer_records() RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.source_url IS NULL THEN
        IF NOT EXISTS (
            SELECT 1 FROM offer_lifecycle l JOIN offer_content_revision r
                ON r.offer_id = l.offer_id AND r.id = l.current_revision_id
            WHERE l.offer_id = NEW.id AND r.provenance = 'MANUAL' AND r.source_url IS NULL
                AND l.actionable_url IS NULL AND NOT l.notifications_allowed
        ) OR NOT EXISTS (SELECT 1 FROM manual_offer_text_identity WHERE offer_id = NEW.id) THEN
            RAISE EXCEPTION 'Offer without a URL requires a manual revision and identity' USING ERRCODE = '23514';
        END IF;
    ELSIF NOT EXISTS (SELECT 1 FROM offer_lifecycle WHERE offer_id = NEW.id) OR NOT EXISTS (
        SELECT 1 FROM offer_url_alias WHERE source_url = NEW.source_url AND offer_id = NEW.id
    ) THEN
        RAISE EXCEPTION 'Offer insert requires the active lifecycle and URL alias' USING ERRCODE = '23514';
    END IF;
    RETURN NULL;
END;
$$;

CREATE TABLE manual_offer_import (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    state TEXT NOT NULL CHECK (state IN ('DRAFT', 'COMPLETED', 'CANCELLED')),
    source_url TEXT,
    canonical_url TEXT,
    source_platform TEXT,
    draft JSONB CHECK (jsonb_typeof(draft) = 'object' AND octet_length(draft::text) <= 98304),
    draft_version INTEGER NOT NULL DEFAULT 1 CHECK (draft_version > 0),
    offer_id UUID,
    offer_revision BIGINT,
    observation TEXT CHECK (observation IN ('CREATED', 'UPDATED', 'UNCHANGED')),
    completion_key TEXT CHECK (length(completion_key) = 64),
    created_at TIMESTAMPTZ NOT NULL DEFAULT statement_timestamp(),
    completed_at TIMESTAMPTZ,
    FOREIGN KEY (offer_id, offer_revision) REFERENCES offer_content_revision (offer_id, id),
    CHECK ((state = 'COMPLETED') = (offer_id IS NOT NULL)),
    CHECK ((offer_id IS NULL) = (offer_revision IS NULL)),
    CHECK ((offer_id IS NULL) = (observation IS NULL)),
    CHECK ((state = 'COMPLETED') = (completed_at IS NOT NULL)),
    CHECK ((state = 'DRAFT') = (draft IS NOT NULL AND canonical_url IS NOT NULL AND source_url IS NOT NULL)),
    CHECK (state = 'DRAFT' OR (draft IS NULL AND canonical_url IS NULL))
);
CREATE UNIQUE INDEX idx_manual_offer_open_draft ON manual_offer_import (canonical_url) WHERE state = 'DRAFT';
CREATE INDEX idx_manual_offer_import_revision ON manual_offer_import (offer_id, offer_revision);
