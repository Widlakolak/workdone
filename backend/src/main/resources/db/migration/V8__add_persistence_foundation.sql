-- Leave legacy status and all existing rows authoritative. These tables start empty.
SET LOCAL lock_timeout = '5s';

CREATE TABLE offer_lifecycle (
    offer_id UUID PRIMARY KEY REFERENCES job_offers (id),
    processing_state TEXT NOT NULL DEFAULT 'UNKNOWN'
        CHECK (processing_state IN ('UNKNOWN', 'PENDING', 'PROCESSED')),
    recommendation_band TEXT NOT NULL DEFAULT 'UNKNOWN'
        CHECK (recommendation_band IN ('UNKNOWN', 'UNCLASSIFIED', 'INSTANT', 'DIGEST', 'TRACKING', 'ARCHIVED')),
    user_decision TEXT NOT NULL DEFAULT 'UNKNOWN'
        CHECK (user_decision IN ('UNKNOWN', 'NONE', 'APPLIED', 'REJECTED')),
    notification_state TEXT NOT NULL DEFAULT 'UNKNOWN'
        CHECK (notification_state IN ('UNKNOWN', 'NOT_SENT', 'LEGACY_SENT', 'DELIVERED')),
    delivered_at TIMESTAMPTZ,
    legacy_status VARCHAR(50),
    CHECK ((notification_state = 'DELIVERED') = (delivered_at IS NOT NULL))
);

CREATE TABLE candidate_profile_version (
    version INTEGER PRIMARY KEY CHECK (version > 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    facts JSONB NOT NULL CHECK (jsonb_typeof(facts) = 'object')
);

CREATE TABLE search_profile (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    profile_key TEXT NOT NULL UNIQUE CHECK (btrim(profile_key) <> ''),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE search_profile_revision (
    search_profile_id UUID NOT NULL REFERENCES search_profile (id),
    revision INTEGER NOT NULL CHECK (revision > 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    settings JSONB NOT NULL CHECK (jsonb_typeof(settings) = 'object'),
    PRIMARY KEY (search_profile_id, revision)
);

CREATE TABLE configuration_revision (
    revision INTEGER PRIMARY KEY CHECK (revision > 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    settings JSONB NOT NULL CHECK (jsonb_typeof(settings) = 'object')
);

-- No row means no revision has been activated. At most one row can be selected.
CREATE TABLE active_configuration (
    singleton BOOLEAN PRIMARY KEY DEFAULT TRUE CHECK (singleton),
    revision INTEGER NOT NULL REFERENCES configuration_revision (revision)
);

CREATE TABLE offer_assessment (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    offer_id UUID NOT NULL REFERENCES job_offers (id),
    search_profile_id UUID NOT NULL,
    search_profile_revision INTEGER NOT NULL,
    candidate_profile_version INTEGER REFERENCES candidate_profile_version (version),
    configuration_revision INTEGER REFERENCES configuration_revision (revision),
    algorithm_version TEXT NOT NULL CHECK (btrim(algorithm_version) <> ''),
    evaluated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    evaluation_source TEXT NOT NULL CHECK (evaluation_source IN ('AUTOMATED', 'MANUAL')),
    match_score DOUBLE PRECISION CHECK (match_score BETWEEN 0 AND 100),
    priority_score DOUBLE PRECISION CHECK (priority_score BETWEEN 0 AND 100),
    band TEXT NOT NULL DEFAULT 'UNKNOWN'
        CHECK (band IN ('UNKNOWN', 'UNCLASSIFIED', 'INSTANT', 'DIGEST', 'TRACKING', 'ARCHIVED')),
    evidence JSONB NOT NULL DEFAULT '{}'::jsonb CHECK (jsonb_typeof(evidence) = 'object'),
    FOREIGN KEY (search_profile_id, search_profile_revision)
        REFERENCES search_profile_revision (search_profile_id, revision)
);

CREATE INDEX idx_offer_assessment_history
    ON offer_assessment (offer_id, search_profile_id, search_profile_revision, evaluated_at DESC, id DESC);

CREATE FUNCTION reject_persistence_history_change() RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'Rows in % are append-only', TG_TABLE_NAME USING ERRCODE = '55000';
END;
$$;

CREATE TRIGGER candidate_profile_version_append_only
    BEFORE UPDATE OR DELETE OR TRUNCATE ON candidate_profile_version
    FOR EACH STATEMENT EXECUTE FUNCTION reject_persistence_history_change();
CREATE TRIGGER search_profile_append_only
    BEFORE UPDATE OR DELETE OR TRUNCATE ON search_profile
    FOR EACH STATEMENT EXECUTE FUNCTION reject_persistence_history_change();
CREATE TRIGGER search_profile_revision_append_only
    BEFORE UPDATE OR DELETE OR TRUNCATE ON search_profile_revision
    FOR EACH STATEMENT EXECUTE FUNCTION reject_persistence_history_change();
CREATE TRIGGER configuration_revision_append_only
    BEFORE UPDATE OR DELETE OR TRUNCATE ON configuration_revision
    FOR EACH STATEMENT EXECUTE FUNCTION reject_persistence_history_change();
CREATE TRIGGER offer_assessment_append_only
    BEFORE UPDATE OR DELETE OR TRUNCATE ON offer_assessment
    FOR EACH STATEMENT EXECUTE FUNCTION reject_persistence_history_change();
