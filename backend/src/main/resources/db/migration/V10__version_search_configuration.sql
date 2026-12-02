SET LOCAL lock_timeout = '5s';

ALTER TABLE active_configuration ADD COLUMN activation_version BIGINT NOT NULL DEFAULT 1 CHECK (activation_version > 0);

CREATE TABLE configuration_search_profile (
    configuration_revision INTEGER NOT NULL REFERENCES configuration_revision (revision) DEFERRABLE INITIALLY DEFERRED,
    search_profile_id UUID NOT NULL,
    search_profile_revision INTEGER NOT NULL,
    PRIMARY KEY (configuration_revision, search_profile_id),
    FOREIGN KEY (search_profile_id, search_profile_revision) REFERENCES search_profile_revision (search_profile_id, revision)
);

CREATE FUNCTION reject_sealed_configuration_membership() RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    -- Coordinate with configuration writers before testing whether the revision is sealed.
    PERFORM pg_advisory_xact_lock(574403010);
    IF EXISTS (SELECT 1 FROM configuration_revision WHERE revision = NEW.configuration_revision) THEN
        RAISE EXCEPTION 'Configuration membership is already sealed' USING ERRCODE = '55000';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER configuration_membership_before_seal BEFORE INSERT ON configuration_search_profile
    FOR EACH ROW EXECUTE FUNCTION reject_sealed_configuration_membership();
CREATE TRIGGER configuration_membership_append_only BEFORE UPDATE OR DELETE OR TRUNCATE ON configuration_search_profile
    FOR EACH STATEMENT EXECUTE FUNCTION reject_persistence_history_change();

WITH templates(profile_key, id) AS (VALUES
    ('JAVA_BACKEND', '00000000-0000-4000-8000-000000000101'),
    ('FULL_STACK', '00000000-0000-4000-8000-000000000102'),
    ('INTEGRATION_AUTOMATION', '00000000-0000-4000-8000-000000000103'),
    ('QA_TESTING', '00000000-0000-4000-8000-000000000104'),
    ('DATA_ANALYST', '00000000-0000-4000-8000-000000000105'),
    ('TECHNICAL_SUPPORT', '00000000-0000-4000-8000-000000000106'),
    ('FREELANCE_DEVELOPER', '00000000-0000-4000-8000-000000000107'),
    ('AI_TRAINING_EVALUATION', '00000000-0000-4000-8000-000000000108'),
    ('OTHER_INCOME', '00000000-0000-4000-8000-000000000109')
)
INSERT INTO search_profile (id, profile_key) SELECT id::uuid, profile_key FROM templates;

WITH templates(profile_key, display_name) AS (VALUES
    ('JAVA_BACKEND', 'Java Backend Developer'),
    ('FULL_STACK', 'Full Stack Developer'),
    ('INTEGRATION_AUTOMATION', 'Integration & Automation Specialist'),
    ('QA_TESTING', 'Software Tester / QA'),
    ('DATA_ANALYST', 'Data Analyst'),
    ('TECHNICAL_SUPPORT', 'Technical Support / Implementation'),
    ('FREELANCE_DEVELOPER', 'Freelance Developer'),
    ('AI_TRAINING_EVALUATION', 'AI Training & Evaluation'),
    ('OTHER_INCOME', 'Other income opportunities')
)
INSERT INTO search_profile_revision (search_profile_id, revision, settings)
SELECT p.id, 1, jsonb_build_object('schemaVersion', 1, 'displayName', t.display_name, 'enabled', false,
    'priority', 'MEDIUM', 'roles', jsonb_build_array(t.profile_key))
    || CASE WHEN t.profile_key = 'OTHER_INCOME' THEN
        '{"criteria":{"required":["Opis zakresu i warunków współpracy"],"exclusions":["Opłata za dostęp do oferty"]}}'::jsonb
        ELSE '{}'::jsonb END
FROM templates t JOIN search_profile p USING (profile_key);
