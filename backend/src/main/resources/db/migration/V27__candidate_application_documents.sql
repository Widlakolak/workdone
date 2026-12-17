SET LOCAL lock_timeout = '5s';

ALTER TABLE candidate_document_revision ADD COLUMN application_metadata JSONB
    CHECK (jsonb_typeof(application_metadata) = 'object');

CREATE TABLE candidate_document_classification (
    revision_id UUID PRIMARY KEY REFERENCES candidate_document_revision (id),
    classification TEXT NOT NULL CHECK (classification IN ('CV', 'OTHER'))
);
