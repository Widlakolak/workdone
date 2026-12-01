INSERT INTO job_offers (id, fingerprint, source_url, title, company, location, status, matching_score,
                        priority_score, content, raw_description, metadata, tech_stack, embedding,
                        created_at, updated_at, published_at)
SELECT ('00000000-0000-0000-0000-' || lpad(fixture.number::text, 12, '0'))::uuid,
       'fixture-' || fixture.name, 'https://fixture.invalid/' || fixture.name,
       'Fixture ' || fixture.name, 'Synthetic company', 'Remote', fixture.status,
       fixture.match, fixture.priority, 'Original text', 'Distinct raw description',
       '{"tags":["fixture"],"sourcePlatform":"synthetic"}'::jsonb, '["java","postgresql"]'::jsonb,
       CASE WHEN fixture.number % 2 = 0 THEN array_fill(1::real, ARRAY[1024])::vector END,
       '2024-01-02T03:04:05+00'::timestamptz, '2024-03-04T05:06:07+00'::timestamptz,
       CASE WHEN fixture.number % 2 = 0 THEN '2024-03-03T05:06:07+00'::timestamptz END
FROM (VALUES
    (1, 'analyzed', 'ANALYZED', 0.79, 83.5),
    (2, 'sent', 'SENT', 0.95, NULL),
    (3, 'ghost', 'GHOST_JOB', NULL, NULL),
    (4, 'archived', 'ARCHIVED', 0.25, 16.3),
    (5, 'unknown', 'FIXTURE_UNKNOWN', 0.51, 45),
    (6, 'writer-v8', 'NEW', NULL, NULL),
    (7, 'writer-restart', 'NEW', 0.62, 65.5),
    (8, 'writer-pr4', 'NEW', 0.75, 70.0)
) AS fixture(number, name, status, match, priority);

-- Populate the table Spring AI initialized when the V7 application started.
INSERT INTO vector_store (id, content, metadata, embedding)
VALUES ('00000000-0000-0000-0001-000000000001', 'Historical vector store fixture',
        '{"offerId":"00000000-0000-0000-0000-000000000002"}', array_fill(0.5::real, ARRAY[1024])::vector);
