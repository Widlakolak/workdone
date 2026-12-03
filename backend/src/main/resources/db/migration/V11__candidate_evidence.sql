SET LOCAL lock_timeout = '5s';

CREATE TABLE candidate_document (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    detected_at TIMESTAMPTZ NOT NULL DEFAULT statement_timestamp()
);

CREATE TABLE candidate_document_revision (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    document_id UUID NOT NULL REFERENCES candidate_document (id),
    content_sha256 TEXT NOT NULL CHECK (content_sha256 ~ '^[0-9a-f]{64}$'),
    byte_count INTEGER NOT NULL CHECK (byte_count BETWEEN 1 AND 4194304),
    first_relative_ref TEXT NOT NULL CHECK (char_length(first_relative_ref) BETWEEN 1 AND 240),
    detected_at TIMESTAMPTZ NOT NULL DEFAULT statement_timestamp(),
    format TEXT NOT NULL CHECK (format IN ('DOCX', 'PDF', 'TXT', 'MARKDOWN')),
    document_type TEXT NOT NULL CHECK (document_type IN ('CV', 'EMPLOYMENT', 'PROJECT', 'EDUCATION', 'CERTIFICATE', 'UNKNOWN')),
    parser_version INTEGER NOT NULL CHECK (parser_version > 0),
    extraction_state TEXT NOT NULL CHECK (extraction_state IN ('EXTRACTED', 'REVIEW_REQUIRED', 'FAILED', 'LIMITED')),
    proposals JSONB NOT NULL CHECK (jsonb_typeof(proposals) = 'array'),
    UNIQUE (content_sha256, parser_version)
);

CREATE TABLE candidate_document_source (
    relative_ref TEXT PRIMARY KEY CHECK (char_length(relative_ref) BETWEEN 1 AND 240),
    revision_id UUID REFERENCES candidate_document_revision (id),
    state TEXT NOT NULL CHECK (state IN ('AVAILABLE', 'UNAVAILABLE', 'DEFERRED', 'LIMITED')),
    detected_at TIMESTAMPTZ NOT NULL DEFAULT statement_timestamp(),
    CHECK (state <> 'AVAILABLE' OR revision_id IS NOT NULL)
);

CREATE TABLE candidate_draft (
    singleton BOOLEAN PRIMARY KEY DEFAULT TRUE CHECK (singleton),
    revision BIGINT NOT NULL CHECK (revision > 0),
    schema_version INTEGER NOT NULL CHECK (schema_version = 1),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT statement_timestamp(),
    entries JSONB NOT NULL CHECK (jsonb_typeof(entries) = 'array')
);

CREATE TABLE candidate_draft_document (
    revision_id UUID PRIMARY KEY REFERENCES candidate_document_revision (id)
);

-- Rows in candidate_profile_version predating this stage have no approved manifest.
CREATE TABLE candidate_approved (
    version INTEGER PRIMARY KEY REFERENCES candidate_profile_version (version),
    schema_version INTEGER NOT NULL CHECK (schema_version = 1),
    representation_version INTEGER NOT NULL CHECK (representation_version > 0),
    content_sha256 TEXT NOT NULL UNIQUE CHECK (content_sha256 ~ '^[0-9a-f]{64}$')
);

CREATE TABLE candidate_approved_document (
    version INTEGER NOT NULL REFERENCES candidate_approved (version) DEFERRABLE INITIALLY DEFERRED,
    revision_id UUID NOT NULL REFERENCES candidate_document_revision (id),
    PRIMARY KEY (version, revision_id)
);

CREATE FUNCTION reject_sealed_candidate_evidence() RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    PERFORM pg_advisory_xact_lock(574403011);
    IF EXISTS (SELECT 1 FROM candidate_approved WHERE version = NEW.version) THEN
        RAISE EXCEPTION 'Candidate evidence is already sealed' USING ERRCODE = '55000';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER candidate_evidence_before_seal BEFORE INSERT ON candidate_approved_document
    FOR EACH ROW EXECUTE FUNCTION reject_sealed_candidate_evidence();
CREATE TRIGGER candidate_approved_document_append_only BEFORE UPDATE OR DELETE OR TRUNCATE ON candidate_approved_document
    FOR EACH STATEMENT EXECUTE FUNCTION reject_persistence_history_change();
CREATE TRIGGER candidate_approved_append_only BEFORE UPDATE OR DELETE OR TRUNCATE ON candidate_approved
    FOR EACH STATEMENT EXECUTE FUNCTION reject_persistence_history_change();
CREATE TRIGGER candidate_document_append_only BEFORE UPDATE OR DELETE OR TRUNCATE ON candidate_document
    FOR EACH STATEMENT EXECUTE FUNCTION reject_persistence_history_change();
CREATE TRIGGER candidate_document_revision_append_only BEFORE UPDATE OR DELETE OR TRUNCATE ON candidate_document_revision
    FOR EACH STATEMENT EXECUTE FUNCTION reject_persistence_history_change();

CREATE TABLE active_candidate_profile (
    singleton BOOLEAN PRIMARY KEY DEFAULT TRUE CHECK (singleton),
    version INTEGER NOT NULL REFERENCES candidate_approved (version),
    activation_version BIGINT NOT NULL DEFAULT 1 CHECK (activation_version > 0)
);
