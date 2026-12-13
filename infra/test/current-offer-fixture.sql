-- Current-schema inputs for the Java probe's recovery and historical identity assertions.
\if :{?fixture_with_embedding}
\else
    \set fixture_with_embedding false
\endif

WITH fixture(name, source_url, status, processing, decision, notification) AS (VALUES
    ('pending', 'https://fixture.invalid/pending', 'NEW', 'PENDING', 'UNKNOWN', 'UNKNOWN'),
    ('sent', 'https://fixture.invalid/sent', 'SENT', 'UNKNOWN', 'UNKNOWN', 'LEGACY_SENT'),
    ('archived', 'https://fixture.invalid/archived', 'ARCHIVED', 'UNKNOWN', 'UNKNOWN', 'UNKNOWN'),
    ('ghost', 'https://fixture.invalid/ghost', 'GHOST_JOB', 'UNKNOWN', 'UNKNOWN', 'UNKNOWN'),
    ('unknown', 'https://fixture.invalid/unknown', 'UNKNOWN', 'UNKNOWN', 'UNKNOWN', 'UNKNOWN'),
    ('ambiguous-1', 'HTTPS://ambiguous.test/job', 'APPLIED', 'UNKNOWN', 'APPLIED', 'UNKNOWN'),
    ('ambiguous-2', 'https://ambiguous.test/job', 'REJECTED', 'UNKNOWN', 'REJECTED', 'UNKNOWN')
), offers AS (
    INSERT INTO job_offers (fingerprint, source_url, status, content, embedding)
    SELECT 'fixture-' || name, source_url, status, 'Synthetic historical text',
        CASE WHEN :'fixture_with_embedding'::boolean AND name = 'pending'
            THEN array_fill(1::real, ARRAY[1024])::vector END
    FROM fixture
    RETURNING id, source_url, status, fingerprint, content
), aliases AS (
    INSERT INTO offer_url_alias (source_url, canonical_url, offer_id)
    SELECT source_url, workdone_canonical_url(source_url), id FROM offers
), revisions AS (
    INSERT INTO offer_content_revision (offer_id, provenance, source_url, content_hash, description, similarity_fingerprint)
    SELECT id, 'LEGACY_IMPORT', source_url,
        workdone_revision_hash_v1(NULL, NULL, NULL, content, NULL, NULL, NULL, NULL, NULL, NULL),
        content, fingerprint FROM offers
    RETURNING id, offer_id
)
INSERT INTO offer_lifecycle (offer_id, current_revision_id, actionable_url, processing_state, user_decision,
    notification_state, legacy_status, ghost_job, work_due_at)
SELECT o.id, r.id, o.source_url, f.processing, f.decision, f.notification, o.status,
    o.status = 'GHOST_JOB', CASE WHEN f.processing = 'PENDING' THEN statement_timestamp() END
FROM offers o JOIN revisions r ON r.offer_id = o.id JOIN fixture f ON f.source_url = o.source_url;
