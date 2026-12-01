SET LOCAL lock_timeout = '5s';
LOCK TABLE job_offers IN SHARE ROW EXCLUSIVE MODE;

-- Keep paths, query strings, ports and fragments exactly as supplied.
CREATE FUNCTION workdone_canonical_url(url TEXT) RETURNS TEXT LANGUAGE SQL IMMUTABLE STRICT AS $$
    SELECT lower(parts[1] COLLATE "C") || '://' || lower(parts[2] COLLATE "C") || coalesce(parts[3], '') || coalesce(parts[4], '')
    FROM regexp_match(url, '^(https?)://([a-z0-9.-]+|\[[a-f0-9:.]+\])(:[0-9]+)?([/?#][^[:space:][:cntrl:]]*)?$', 'i') AS parts;
$$;

CREATE TABLE offer_url_alias (
    source_url TEXT PRIMARY KEY,
    canonical_url TEXT,
    offer_id UUID NOT NULL REFERENCES job_offers (id)
);
CREATE INDEX idx_offer_alias_canonical ON offer_url_alias (canonical_url) WHERE canonical_url IS NOT NULL;

CREATE TABLE offer_provider_identity (
    provider_namespace TEXT NOT NULL CHECK (provider_namespace <> ''),
    external_id TEXT NOT NULL CHECK (external_id <> ''),
    offer_id UUID NOT NULL UNIQUE REFERENCES job_offers (id),
    PRIMARY KEY (provider_namespace, external_id)
);

CREATE FUNCTION workdone_revision_hash_v1(title TEXT, company TEXT, location TEXT, description TEXT,
        stack JSONB, salary TEXT, raw_salary JSONB, published TIMESTAMPTZ, source_date TEXT, source_platform TEXT)
RETURNS TEXT LANGUAGE SQL IMMUTABLE AS $$
    SELECT encode(sha256(convert_to(jsonb_build_array(1,
        replace(replace(title, E'\r\n', E'\n'), E'\r', E'\n'),
        replace(replace(company, E'\r\n', E'\n'), E'\r', E'\n'),
        replace(replace(location, E'\r\n', E'\n'), E'\r', E'\n'),
        replace(replace(description, E'\r\n', E'\n'), E'\r', E'\n'),
        stack, salary, raw_salary, (extract(epoch FROM published) * 1000000)::bigint, source_date, source_platform
    )::text, 'UTF8')), 'hex');
$$;

CREATE TABLE offer_content_revision (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    offer_id UUID NOT NULL REFERENCES job_offers (id),
    captured_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    provenance TEXT NOT NULL CHECK (provenance IN ('LEGACY_IMPORT', 'PROVIDER')),
    hash_version SMALLINT NOT NULL DEFAULT 1 CHECK (hash_version > 0),
    content_hash TEXT NOT NULL CHECK (length(content_hash) = 64),
    title TEXT,
    company TEXT,
    location TEXT,
    description TEXT,
    tech_stack JSONB,
    salary TEXT,
    raw_salary JSONB CHECK (jsonb_typeof(raw_salary) = 'object'),
    published_at TIMESTAMPTZ,
    source_date TEXT,
    source_platform TEXT,
    ingestion_provider TEXT,
    source_url TEXT NOT NULL,
    similarity_fingerprint TEXT,
    UNIQUE (offer_id, id)
);

ALTER TABLE offer_lifecycle DROP CONSTRAINT offer_lifecycle_processing_state_check;
ALTER TABLE offer_lifecycle
    ADD CHECK (processing_state IN ('UNKNOWN', 'PENDING', 'CLAIMED', 'PROCESSED', 'FILTERED', 'FAILED')),
    ADD COLUMN current_revision_id BIGINT,
    ADD COLUMN actionable_url TEXT,
    ADD COLUMN ghost_job BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN matching_score DOUBLE PRECISION,
    ADD COLUMN priority_score DOUBLE PRECISION,
    ADD COLUMN attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts BETWEEN 0 AND 3),
    ADD COLUMN work_due_at TIMESTAMPTZ,
    ADD COLUMN claim_token UUID,
    ADD COLUMN notifications_allowed BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN notification_attempted_at TIMESTAMPTZ,
    ADD FOREIGN KEY (offer_id, current_revision_id) REFERENCES offer_content_revision (offer_id, id),
    ADD CHECK ((processing_state = 'CLAIMED') = (claim_token IS NOT NULL)),
    ADD CHECK (processing_state NOT IN ('PENDING','CLAIMED') OR work_due_at IS NOT NULL),
    ADD CHECK (processing_state IN ('PENDING','CLAIMED','FAILED') OR work_due_at IS NULL);

INSERT INTO offer_url_alias (source_url, canonical_url, offer_id)
SELECT source_url, workdone_canonical_url(source_url), id FROM job_offers;

INSERT INTO offer_content_revision (offer_id, provenance, content_hash, title, company, location, description,
    tech_stack, published_at, source_platform, source_url, similarity_fingerprint)
SELECT id, 'LEGACY_IMPORT', workdone_revision_hash_v1(title, company, location, coalesce(raw_description, content),
    tech_stack, NULL, NULL, published_at, NULL, metadata->>'sourcePlatform'), title, company, location,
    coalesce(raw_description, content), tech_stack, published_at, metadata->>'sourcePlatform', source_url, fingerprint
FROM job_offers;

INSERT INTO offer_lifecycle (offer_id, current_revision_id, actionable_url, processing_state, user_decision,
    notification_state, legacy_status, ghost_job, matching_score, priority_score, work_due_at)
SELECT o.id, revision.id, o.source_url,
    CASE o.status WHEN 'NEW' THEN 'PENDING' WHEN 'ANALYZED' THEN 'PROCESSED' ELSE 'UNKNOWN' END,
    CASE WHEN o.status IN ('APPLIED', 'REJECTED') THEN o.status ELSE 'UNKNOWN' END,
    CASE WHEN o.status = 'SENT' THEN 'LEGACY_SENT' ELSE 'UNKNOWN' END,
    o.status, o.status = 'GHOST_JOB', o.matching_score, o.priority_score,
    CASE WHEN o.status = 'NEW' THEN CURRENT_TIMESTAMP END
FROM job_offers o JOIN offer_content_revision revision ON revision.offer_id = o.id;

ALTER TABLE offer_lifecycle ALTER COLUMN current_revision_id SET NOT NULL,
    ALTER COLUMN actionable_url SET NOT NULL;
CREATE INDEX idx_offer_lifecycle_due ON offer_lifecycle (work_due_at, offer_id) WHERE work_due_at IS NOT NULL;

CREATE TRIGGER offer_content_revision_append_only BEFORE UPDATE OR DELETE OR TRUNCATE ON offer_content_revision
    FOR EACH STATEMENT EXECUTE FUNCTION reject_persistence_history_change();

-- The old writer must fail even if its Flyway accepts future migrations.
CREATE TRIGGER legacy_offer_update_disabled BEFORE UPDATE ON job_offers
    FOR EACH STATEMENT EXECUTE FUNCTION reject_persistence_history_change();

CREATE FUNCTION require_active_offer_records() RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM offer_lifecycle WHERE offer_id = NEW.id) OR NOT EXISTS (
        SELECT 1 FROM offer_url_alias WHERE source_url = NEW.source_url AND offer_id = NEW.id
    ) THEN
        RAISE EXCEPTION 'Offer insert requires the active lifecycle and URL alias' USING ERRCODE = '23514';
    END IF;
    RETURN NULL;
END;
$$;

CREATE CONSTRAINT TRIGGER require_active_offer_records AFTER INSERT ON job_offers
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION require_active_offer_records();
