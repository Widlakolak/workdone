-- Run through rehearse.sh on a private copy. No application or worker is started.
\set ON_ERROR_STOP on
BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;
SET LOCAL search_path = pg_catalog, public;
SET LOCAL extra_float_digits = 3;
SET LOCAL lock_timeout = '2s';
SET LOCAL statement_timeout = '8min';
SET LOCAL workdone.acceptance_version = :'expected_pg';
SET LOCAL hnsw.ef_search = :'ef_search';

DO $acceptance$
DECLARE
    pg_version integer := current_setting('server_version_num')::integer;
    pgvector_version text;
    flyway_version integer;
    indexes text[];
    input record;
    variant text;
    mode text;
    mode_seqscan text;
    sample_count integer := 0;
    eligible bigint;
    nearest double precision;
    actual_count bigint;
    offer_id text;
    returned_distance double precision;
    hit boolean;
    query text;
    plan jsonb;
    uses_hnsw boolean;
    repetition integer;
    metrics jsonb := '[]';
    seqscan text := current_setting('enable_seqscan');
    indexscan text := current_setting('enable_indexscan');
    indexonlyscan text := current_setting('enable_indexonlyscan');
    bitmapscan text := current_setting('enable_bitmapscan');
    -- Same projection, filter, order and limit as OfferVectorStore.findSimilarOfferIds(float[], double, int).
    offer_query CONSTANT text := 'SELECT metadata->>''offerId'' FROM public.vector_store';
    threshold_filter CONSTANT text := ' WHERE 1 - (embedding <=> $1::vector) >= $2';
    distance_order CONSTANT text := ' ORDER BY embedding <=> $3::vector ASC LIMIT $4';
BEGIN
    SELECT extversion INTO pgvector_version FROM pg_extension WHERE extname = 'vector';
    IF current_database() <> 'workdone_rehearsal'
        OR pg_version <> current_setting('workdone.acceptance_version')::integer
        OR ((pg_version, pgvector_version) IS DISTINCT FROM (170010, '0.8.2'::text)
            AND (pg_version, pgvector_version) IS DISTINCT FROM (150004, '0.5.1'::text)) THEN
        RAISE EXCEPTION 'Expected an isolated PG17.10/0.8.2 or PG15.4/0.5.1 rehearsal';
    END IF;
    SELECT max(version::integer) INTO flyway_version FROM flyway_schema_history
        WHERE version ~ '^[0-9]+$' AND success;
    IF flyway_version IS NULL OR (pg_version = 170010 AND flyway_version <> 24)
        OR EXISTS (SELECT FROM flyway_schema_history WHERE NOT success) THEN
        RAISE EXCEPTION 'Expected successful Flyway history (V24 on PG17)';
    END IF;
    -- Load the extension before reading its effective GUCs.
    PERFORM '[1,0]'::vector <=> '[0,1]'::vector;
    IF pg_version = 170010 AND
        (current_setting('hnsw.ef_search') <> '200' OR current_setting('hnsw.iterative_scan') <> 'off') THEN
        RAISE EXCEPTION 'Expected ef_search=200 and iterative_scan=off on PG17';
    END IF;
    IF (SELECT count(*) FROM pg_attribute WHERE atttypid = 'vector'::regtype AND atttypmod = 1024
        AND NOT attisdropped AND ((attrelid = 'vector_store'::regclass AND attname = 'embedding')
            OR (attrelid = 'embedding_cache'::regclass AND attname = 'vector'))) <> 2 THEN
        RAISE EXCEPTION 'Expected 1024 dimensions in vector_store and embedding_cache';
    END IF;

    SELECT array_agg(c.relname ORDER BY c.relname) INTO indexes
    FROM pg_index i JOIN pg_class c ON c.oid = i.indexrelid
    JOIN pg_am am ON am.oid = c.relam JOIN pg_opclass op ON op.oid = i.indclass[0]
    JOIN pg_attribute a ON a.attrelid = i.indrelid AND a.attnum = i.indkey[0]
    WHERE i.indrelid = 'vector_store'::regclass AND a.attname = 'embedding'
        AND am.amname = 'hnsw' AND op.opcname = 'vector_cosine_ops'
        AND i.indisvalid AND i.indisready AND i.indpred IS NULL;
    IF indexes IS NULL THEN RAISE EXCEPTION 'No valid HNSW cosine index on vector_store.embedding'; END IF;

    RAISE NOTICE 'settings %', jsonb_build_object('postgres', pg_version, 'pgvector', pgvector_version,
        'flyway', flyway_version, 'ef_search', current_setting('hnsw.ef_search')::integer,
        'iterative_scan', current_setting('hnsw.iterative_scan', true), 'indexes', indexes,
        'threshold', 0.95, 'k', 1, 'repetitions', 3, 'read_only', current_setting('transaction_read_only'),
        'shared_buffers', current_setting('shared_buffers'), 'work_mem', current_setting('work_mem'));
    RAISE NOTICE 'corpus %', (SELECT jsonb_build_object('stored', count(*),
        'null', count(*) FILTER (WHERE embedding IS NULL),
        'zero', count(*) FILTER (WHERE vector_norm(embedding) = 0),
        'missing_offer_id', count(*) FILTER (WHERE metadata->>'offerId' IS NULL),
        'cache', (SELECT count(*) FROM embedding_cache))
        FROM vector_store);

    -- Compare identical, deterministic inputs on both versions. Deduplicate inputs by a
    -- digest of the stored vector and keep cache inputs without an identical indexed vector.
    FOR input IN
        WITH stored AS MATERIALIZED (
            SELECT md5(embedding::text) COLLATE "C" AS fingerprint, id, embedding
            FROM vector_store WHERE vector_norm(embedding) > 0
        ), cached AS (
            SELECT md5(vector::text) COLLATE "C" AS fingerprint, text_hash, vector AS embedding
            FROM embedding_cache WHERE vector_norm(vector) > 0
        ), sample AS (
            (SELECT DISTINCT ON (fingerprint) 'stored' AS cohort, fingerprint, embedding
                FROM stored ORDER BY fingerprint, id LIMIT 16)
            UNION ALL
            (SELECT DISTINCT ON (c.fingerprint) 'cache', c.fingerprint, c.embedding FROM cached c
                WHERE NOT EXISTS (SELECT FROM stored s WHERE s.fingerprint = c.fingerprint)
                ORDER BY c.fingerprint, c.text_hash COLLATE "C" LIMIT 48)
        )
        SELECT * FROM sample ORDER BY cohort COLLATE "C", fingerprint
    LOOP
        sample_count := sample_count + 1;
        -- A full scan gives the eligible population and the tie boundary for top 1.
        PERFORM set_config('enable_seqscan', 'on', true);
        SELECT count(*) FILTER (WHERE 1 - distance >= 0.95), min(distance)
        INTO eligible, nearest
        FROM (SELECT embedding <=> input.embedding AS distance FROM vector_store) AS distances;
        RAISE NOTICE 'input %', jsonb_build_object('cohort', input.cohort, 'id', input.fingerprint,
            'eligible', eligible, 'nearest_distance', nearest);

        FOREACH variant IN ARRAY ARRAY['filtered', 'unfiltered'] LOOP
            query := offer_query || CASE WHEN variant = 'filtered' THEN threshold_filter ELSE '' END || distance_order;
            FOREACH mode IN ARRAY ARRAY['exact', 'planner', 'hnsw'] LOOP
                mode_seqscan := CASE mode WHEN 'hnsw' THEN 'off' WHEN 'exact' THEN 'on' ELSE seqscan END;
                PERFORM set_config('enable_seqscan', mode_seqscan, true);
                PERFORM set_config('enable_indexscan', CASE mode WHEN 'hnsw' THEN 'on' WHEN 'exact' THEN 'off' ELSE indexscan END, true);
                PERFORM set_config('enable_indexonlyscan', CASE WHEN mode = 'exact' THEN 'off' ELSE indexonlyscan END, true);
                PERFORM set_config('enable_bitmapscan', CASE WHEN mode = 'exact' THEN 'off' ELSE bitmapscan END, true);

                -- Fetch the same result as JDBC, including the distinction between zero rows and a NULL offer ID.
                EXECUTE query INTO offer_id USING input.embedding, 0.95::double precision, input.embedding, 1;
                GET DIAGNOSTICS actual_count = ROW_COUNT;
                hit := NULL;
                returned_distance := NULL;
                IF actual_count = 1 THEN
                    PERFORM set_config('enable_seqscan', 'on', true);
                    SELECT min(embedding <=> input.embedding) INTO returned_distance FROM vector_store
                    WHERE (metadata->>'offerId') IS NOT DISTINCT FROM offer_id
                        AND (variant = 'unfiltered' OR 1 - (embedding <=> input.embedding) >= 0.95);
                    PERFORM set_config('enable_seqscan', mode_seqscan, true);
                    hit := COALESCE(abs(returned_distance - nearest) <= 1e-9, false);
                END IF;

                FOR repetition IN 1..3 LOOP
                    EXECUTE 'EXPLAIN (ANALYZE, BUFFERS, TIMING OFF, SETTINGS, FORMAT JSON) ' || query
                        INTO plan USING input.embedding, 0.95::double precision, input.embedding, 1;
                    SELECT EXISTS (
                        SELECT FROM jsonb_path_query(plan, '$.**."Index Name"') AS p(name)
                        WHERE (p.name #>> '{}') = ANY(indexes)
                    ) INTO uses_hnsw;
                    IF (mode = 'exact' AND (uses_hnsw OR NOT jsonb_path_exists(plan, '$.**."Node Type" ? (@ == "Seq Scan")')))
                        OR (mode = 'hnsw' AND NOT uses_hnsw)
                        OR actual_count <> (plan->0->'Plan'->>'Actual Rows')::bigint THEN
                        RAISE EXCEPTION 'Unexpected plan for %/% on input %', variant, mode, input.fingerprint;
                    END IF;

                    IF repetition = 1 THEN
                        RAISE NOTICE 'result %', jsonb_build_object('id', input.fingerprint, 'cohort', input.cohort,
                            'variant', variant, 'mode', mode, 'returned', actual_count,
                            'offer_id_hash', md5(offer_id), 'distance', returned_distance, 'hit', hit);
                        RAISE NOTICE 'plan % % % %', input.fingerprint, variant, mode,
                            regexp_replace(plan::text, '\[[0-9eE+., -]+\]', '[vector]', 'g');
                    END IF;
                    metrics := metrics || jsonb_build_object('id', input.fingerprint, 'cohort', input.cohort,
                        'variant', variant, 'mode', mode, 'rep', repetition, 'hnsw', uses_hnsw,
                        'expected', CASE WHEN variant = 'filtered' THEN least(1, eligible) ELSE (nearest IS NOT NULL)::int END,
                        'returned', actual_count, 'hit', COALESCE(hit, false),
                        'exec_ms', (plan->0->>'Execution Time')::numeric,
                        'total_ms', (plan->0->>'Execution Time')::numeric + (plan->0->>'Planning Time')::numeric);
                END LOOP;
            END LOOP;
        END LOOP;
    END LOOP;
    IF sample_count = 0 THEN RAISE EXCEPTION 'No eligible stored query vectors'; END IF;

    FOR input IN
        SELECT m.cohort, m.variant, m.mode, count(*) FILTER (WHERE m.rep = 1) AS inputs,
            count(*) FILTER (WHERE m.rep = 1 AND m.expected = 1) AS positives,
            avg(m.hit::int) FILTER (WHERE m.rep = 1 AND m.expected = 1) AS recall_at_1,
            count(*) FILTER (WHERE m.rep = 1 AND m.returned <> m.expected) AS incomplete,
            count(*) FILTER (WHERE m.hnsw) AS hnsw_plans, count(*) AS measured_plans,
            percentile_disc(0.50) WITHIN GROUP (ORDER BY m.exec_ms) AS exec_p50_ms,
            percentile_disc(0.95) WITHIN GROUP (ORDER BY m.exec_ms) AS exec_p95_ms,
            percentile_disc(0.95) WITHIN GROUP (ORDER BY m.total_ms) AS total_p95_ms,
            max(m.total_ms) AS total_max_ms
        FROM jsonb_to_recordset(metrics) AS m(
            cohort text, variant text, mode text, rep integer, hnsw boolean, expected integer,
            returned integer, hit boolean, exec_ms numeric, total_ms numeric
        )
        GROUP BY m.cohort, m.variant, m.mode ORDER BY m.cohort, m.variant, m.mode
    LOOP
        RAISE NOTICE 'summary %', to_jsonb(input);
    END LOOP;
END
$acceptance$;

ROLLBACK;
