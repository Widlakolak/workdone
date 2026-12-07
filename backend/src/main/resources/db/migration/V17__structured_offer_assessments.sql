CREATE TABLE offer_assessment_batch (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    offer_id uuid NOT NULL,
    offer_revision_id bigint NOT NULL,
    configuration_revision integer NOT NULL REFERENCES configuration_revision (revision),
    configuration_activation_version bigint,
    candidate_profile_version integer NOT NULL REFERENCES candidate_approved (version),
    candidate_activation_version bigint,
    algorithm_version text NOT NULL,
    vocabulary_version text NOT NULL,
    evaluated_at timestamptz NOT NULL,
    evaluation_source text NOT NULL CHECK (evaluation_source IN ('AUTOMATED', 'MANUAL')),
    status text NOT NULL CHECK (status IN ('RECOMMENDATION', 'EXCLUDED', 'NO_APPLICABLE_PROFILE')),
    primary_profile_id uuid REFERENCES search_profile (id),
    route_instant boolean NOT NULL,
    route_pending boolean NOT NULL,
    route_digest boolean NOT NULL,
    summary jsonb NOT NULL CHECK (jsonb_typeof(summary) = 'object' AND octet_length(summary::text) <= 65536),
    FOREIGN KEY (offer_id, offer_revision_id) REFERENCES offer_content_revision (offer_id, id),
    UNIQUE (offer_id, id),
    UNIQUE (offer_id, offer_revision_id, id),
    CHECK ((status = 'NO_APPLICABLE_PROFILE') = (primary_profile_id IS NULL)),
    CHECK (evaluation_source <> 'AUTOMATED' OR
        (configuration_activation_version IS NOT NULL AND candidate_activation_version IS NOT NULL)),
    CHECK (evaluation_source = 'AUTOMATED' AND status = 'RECOMMENDATION'
        OR NOT (route_instant OR route_pending OR route_digest))
);

CREATE INDEX idx_offer_assessment_batch_history
    ON offer_assessment_batch (offer_id, offer_revision_id, id DESC);

CREATE TRIGGER offer_assessment_batch_append_only
    BEFORE UPDATE OR DELETE OR TRUNCATE ON offer_assessment_batch
    FOR EACH STATEMENT EXECUTE FUNCTION reject_persistence_history_change();

ALTER TABLE offer_assessment
    ADD COLUMN offer_revision_id bigint,
    ADD COLUMN batch_id bigint,
    ADD COLUMN vocabulary_version text,
    ADD FOREIGN KEY (offer_id, offer_revision_id, batch_id)
        REFERENCES offer_assessment_batch (offer_id, offer_revision_id, id),
    ADD CHECK (batch_id IS NULL AND offer_revision_id IS NULL AND vocabulary_version IS NULL OR
        batch_id IS NOT NULL AND offer_revision_id IS NOT NULL AND vocabulary_version IS NOT NULL
        AND octet_length(evidence::text) <= 65536);

CREATE UNIQUE INDEX idx_offer_assessment_batch_profile
    ON offer_assessment (batch_id, search_profile_id) WHERE batch_id IS NOT NULL;

ALTER TABLE offer_lifecycle
    ADD COLUMN current_assessment_batch_id bigint,
    ADD FOREIGN KEY (offer_id, current_assessment_batch_id) REFERENCES offer_assessment_batch (offer_id, id);
