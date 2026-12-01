BEGIN;

CREATE FUNCTION pg_temp.expect_sqlstate(statement TEXT, expected TEXT) RETURNS VOID LANGUAGE plpgsql AS $$
BEGIN
    BEGIN
        EXECUTE statement;
    EXCEPTION WHEN OTHERS THEN
        IF SQLSTATE = expected THEN RETURN; END IF;
        RAISE;
    END;
    RAISE EXCEPTION 'Expected SQLSTATE % for %', expected, statement;
END;
$$;

INSERT INTO candidate_profile_version (version, facts) VALUES (1, '{"skills":["test"]}');
INSERT INTO configuration_revision (revision, settings) VALUES (1, '{}'), (2, '{}');
INSERT INTO active_configuration (revision) VALUES (1);
UPDATE active_configuration SET revision = 2;
INSERT INTO search_profile (id, profile_key) VALUES
    ('10000000-0000-0000-0000-000000000001', 'fixture-one'),
    ('10000000-0000-0000-0000-000000000002', 'fixture-two');
INSERT INTO search_profile_revision (search_profile_id, revision, settings) SELECT id, 1, '{}' FROM search_profile;
INSERT INTO search_profile_revision (search_profile_id, revision, settings)
    SELECT id, 2, '{"revised":true}' FROM search_profile WHERE profile_key = 'fixture-one';

SELECT pg_temp.expect_sqlstate($sql$ INSERT INTO candidate_profile_version (version, facts) VALUES (0, '{}') $sql$, '23514');
SELECT pg_temp.expect_sqlstate($sql$ INSERT INTO candidate_profile_version (version, facts) VALUES (1, '{}') $sql$, '23505');
SELECT pg_temp.expect_sqlstate($sql$ INSERT INTO configuration_revision (revision, settings) VALUES (3, '[]') $sql$, '23514');
SELECT pg_temp.expect_sqlstate($sql$ INSERT INTO active_configuration (revision) VALUES (1) $sql$, '23505');
SELECT pg_temp.expect_sqlstate($sql$ INSERT INTO active_configuration (singleton, revision) VALUES (false, 1) $sql$, '23514');
SELECT pg_temp.expect_sqlstate($sql$ UPDATE active_configuration SET revision = 99 $sql$, '23503');
SELECT pg_temp.expect_sqlstate($sql$ INSERT INTO search_profile (profile_key) VALUES ('fixture-one') $sql$, '23505');
SELECT pg_temp.expect_sqlstate($sql$ INSERT INTO search_profile_revision (search_profile_id, revision, settings)
    SELECT id, 1, '{}' FROM search_profile WHERE profile_key = 'fixture-one' $sql$, '23505');
SELECT pg_temp.expect_sqlstate($sql$ INSERT INTO search_profile_revision (search_profile_id, revision, settings)
    VALUES ('10000000-0000-0000-0000-000000000099', 1, '{}') $sql$, '23503');

SELECT pg_temp.expect_sqlstate($sql$ UPDATE candidate_profile_version SET facts = '{}' $sql$, '55000');
SELECT pg_temp.expect_sqlstate($sql$ UPDATE search_profile SET profile_key = 'changed' $sql$, '55000');
SELECT pg_temp.expect_sqlstate($sql$ DELETE FROM search_profile_revision WHERE revision = 1 $sql$, '55000');
SELECT pg_temp.expect_sqlstate($sql$ UPDATE configuration_revision SET settings = '{"changed":true}' $sql$, '55000');

INSERT INTO offer_lifecycle (offer_id) VALUES ('00000000-0000-0000-0000-000000000001');
SELECT pg_temp.expect_sqlstate($sql$ INSERT INTO offer_lifecycle (offer_id) VALUES ('00000000-0000-0000-0000-000000000001') $sql$, '23505');
SELECT pg_temp.expect_sqlstate($sql$ INSERT INTO offer_lifecycle (offer_id) VALUES ('00000000-0000-0000-0000-000000000099') $sql$, '23503');
SELECT pg_temp.expect_sqlstate($sql$ UPDATE offer_lifecycle SET processing_state = 'FABRICATED' $sql$, '23514');
SELECT pg_temp.expect_sqlstate($sql$ UPDATE offer_lifecycle SET notification_state = 'LEGACY_SENT', delivered_at = now() $sql$, '23514');
SELECT pg_temp.expect_sqlstate($sql$ UPDATE offer_lifecycle SET notification_state = 'DELIVERED' $sql$, '23514');

INSERT INTO offer_assessment (offer_id, search_profile_id, search_profile_revision, candidate_profile_version,
                              configuration_revision, algorithm_version, evaluation_source, match_score, priority_score, band, evidence)
VALUES
    ('00000000-0000-0000-0000-000000000001', '10000000-0000-0000-0000-000000000001', 1,
        1, 1, 'fixture-1', 'AUTOMATED', 0, 100, 'INSTANT', '{"reasons":["synthetic"]}'),
    ('00000000-0000-0000-0000-000000000001', '10000000-0000-0000-0000-000000000002', 1,
        NULL, NULL, 'fixture-2', 'AUTOMATED', NULL, NULL, 'UNKNOWN', '{}'),
    ('00000000-0000-0000-0000-000000000001', '10000000-0000-0000-0000-000000000001', 1,
        1, 1, 'fixture-1', 'MANUAL', 76.5, 58.2, 'DIGEST', '{}');

SELECT pg_temp.expect_sqlstate($sql$ UPDATE offer_assessment SET priority_score = 20 $sql$, '55000');
SELECT pg_temp.expect_sqlstate($sql$ DELETE FROM offer_assessment $sql$, '55000');
SELECT pg_temp.expect_sqlstate($sql$ TRUNCATE offer_assessment $sql$, '55000');

DO $$
DECLARE
    statement TEXT := $sql$ INSERT INTO offer_assessment (offer_id, search_profile_id, search_profile_revision,
        candidate_profile_version, configuration_revision, algorithm_version, evaluation_source, match_score, priority_score)
        VALUES ('%s', '%s', %s, %s, %s, 'fixture', 'AUTOMATED', %s, %s) $sql$;
    valid_offer UUID := '00000000-0000-0000-0000-000000000001';
    valid_profile UUID := '10000000-0000-0000-0000-000000000001';
    other_profile UUID := '10000000-0000-0000-0000-000000000002';
    invalid_score TEXT;
BEGIN
    -- Profile two has no revision 2, even though revision 2 exists for profile one.
    PERFORM pg_temp.expect_sqlstate(format(statement, valid_offer, other_profile, 2, 1, 1, 50, 50), '23503');
    PERFORM pg_temp.expect_sqlstate(format(statement, valid_offer, valid_profile, 1, 99, 1, 50, 50), '23503');
    PERFORM pg_temp.expect_sqlstate(format(statement, valid_offer, valid_profile, 1, 1, 99, 50, 50), '23503');
    PERFORM pg_temp.expect_sqlstate(format(statement, '00000000-0000-0000-0000-000000000099', valid_profile, 1, 1, 1, 50, 50), '23503');

    FOREACH invalid_score IN ARRAY ARRAY['-0.01', '100.01', 'NaN', 'Infinity', '-Infinity'] LOOP
        PERFORM pg_temp.expect_sqlstate(format(statement, valid_offer, valid_profile, 1, 1, 1, quote_literal(invalid_score), 50), '23514');
        PERFORM pg_temp.expect_sqlstate(format(statement, valid_offer, valid_profile, 1, 1, 1, 50, quote_literal(invalid_score)), '23514');
    END LOOP;

    IF NOT (SELECT count(*) = 3 AND count(DISTINCT id) = 3 AND count(DISTINCT search_profile_id) = 2
            AND count(*) FILTER (WHERE priority_score IS NULL AND match_score IS NULL AND band = 'UNKNOWN') = 1
            AND count(*) FILTER (WHERE evaluation_source = 'AUTOMATED' AND match_score = 0 AND priority_score = 100
                 AND evidence -> 'reasons' = '["synthetic"]'::jsonb) = 1
            AND count(*) FILTER (WHERE evaluation_source = 'MANUAL' AND match_score = 76.5 AND priority_score = 58.2) = 1
            FROM offer_assessment WHERE offer_id = valid_offer) THEN
        RAISE EXCEPTION 'Assessment history did not retain both profiles, original values and manual re-evaluation';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM offer_lifecycle WHERE offer_id = valid_offer
        AND processing_state = 'UNKNOWN' AND recommendation_band = 'UNKNOWN' AND user_decision = 'UNKNOWN'
        AND notification_state = 'UNKNOWN' AND delivered_at IS NULL AND legacy_status IS NULL) THEN
        RAISE EXCEPTION 'Lifecycle defaults imply unsupported historical facts';
    END IF;
END;
$$;
ROLLBACK;
