-- Wywołanie przez rehearse.sh. Wszystkie ustawienia dotyczą tylko tej transakcji.
\set ON_ERROR_STOP on
\set VERBOSITY terse
BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;
SET LOCAL search_path = pg_catalog, public;
SET LOCAL extra_float_digits = 3;
SET LOCAL lock_timeout = '2s';
SET LOCAL statement_timeout = :'budget';
SET LOCAL workdone.stage = :'stage';
SET LOCAL workdone.expected_pg = :'expected_pg';
SET LOCAL workdone.ef = :'ef_search';
SET LOCAL workdone.iteration = :'iteration';
SET LOCAL workdone.scan_limit = :'scan_limit';
SET LOCAL workdone.memory_multiplier = :'memory_multiplier';
SET LOCAL workdone.start_at = :'start_at';
SET LOCAL workdone.sample = :'sample';

DO $acceptance$
DECLARE
    pg_version integer := current_setting('server_version_num')::integer;
    pgvector_version text;
    flyway_version integer;
    stage text := current_setting('workdone.stage');
    ef integer := current_setting('workdone.ef')::integer;
    iteration text := current_setting('workdone.iteration');
    start_at integer := current_setting('workdone.start_at')::integer;
    selected text[] := string_to_array(current_setting('workdone.sample'), ',');
    indexes text[];
    input record;
    variant text;
    mode text;
    modes text[] := CASE WHEN stage = 'full' THEN ARRAY['exact','planner','hnsw'] ELSE ARRAY['hnsw'] END;
    variants text[] := ARRAY['filtered','unfiltered'];
    sample_count integer := 0;
    cache_count integer := 0;
    eligible bigint;
    nearest double precision;
    next_distance double precision;
    ties text;
    tie_count integer;
    expected integer;
    actual_count bigint;
    result record;
    outcome text;
    query text;
    plan jsonb;
    nodes jsonb;
    uses_hnsw boolean;
    warmup jsonb := '{}';
    repetition integer;
    attempts integer := CASE WHEN stage = 'full' THEN 3 ELSE 1 END;
    metrics jsonb[] := '{}';
    seqscan text := current_setting('enable_seqscan');
    indexscan text := current_setting('enable_indexscan');
    indexonlyscan text := current_setting('enable_indexonlyscan');
    bitmapscan text := current_setting('enable_bitmapscan');
    threshold CONSTANT double precision := 0.95;
    tolerance CONSTANT double precision := 1e-9;
    -- SQL aplikacji i projekcja diagnostyczna mają te same warunki i porządek.
    projection CONSTANT text := 'SELECT metadata->>''offerId''';
    diagnostic CONSTANT text := 'SELECT id, metadata->>''offerId'' AS offer, embedding <=> $1::vector AS distance,
        vector_send(embedding) = vector_send($1::vector) AS identical';
    threshold_filter CONSTANT text := ' WHERE 1 - (embedding <=> $1::vector) >= $2';
    distance_order CONSTANT text := ' ORDER BY embedding <=> $3::vector ASC LIMIT $4';
BEGIN
    SELECT extversion INTO pgvector_version FROM pg_extension WHERE extname = 'vector';
    IF current_database() <> 'workdone_rehearsal'
        OR pg_version <> current_setting('workdone.expected_pg')::integer
        OR ((pg_version, pgvector_version) IS DISTINCT FROM (170010, '0.8.2'::text)
            AND (pg_version, pgvector_version) IS DISTINCT FROM (150004, '0.5.1'::text)) THEN
        RAISE EXCEPTION 'Expected an isolated PG17.10/0.8.2 or PG15.4/0.5.1 rehearsal';
    END IF;
    SELECT max(version::integer) INTO flyway_version FROM flyway_schema_history
        WHERE version ~ '^[0-9]+$' AND success;
    IF flyway_version IS NULL OR (pg_version = 170010 AND stage <> 'rebuild' AND flyway_version NOT IN (24, 25, 26, 27))
        OR EXISTS (SELECT FROM flyway_schema_history WHERE NOT success) THEN
        RAISE EXCEPTION 'Expected successful Flyway history (V24 through V27 on migrated PG17)';
    END IF;

    -- Parametr z kropką może być tylko atrapą, zanim zostanie załadowany pgvector.
    PERFORM vector_norm('[1,0]'::vector);
    IF NOT EXISTS (SELECT FROM pg_settings WHERE name = 'hnsw.ef_search'
                   AND ef BETWEEN min_val::int AND max_val::int)
        OR iteration NOT IN ('off','strict_order','relaxed_order') OR (pg_version = 150004 AND iteration <> 'off')
        OR (stage = 'full' AND pg_version = 170010 AND (ef <> 200 OR iteration <> 'off')) THEN
        RAISE EXCEPTION 'Unsupported HNSW configuration';
    END IF;
    PERFORM set_config('hnsw.ef_search', ef::text, true);
    IF pg_version = 170010 THEN
        PERFORM set_config('hnsw.iterative_scan', iteration, true);
        IF iteration <> 'off' THEN
            PERFORM set_config('hnsw.max_scan_tuples', current_setting('workdone.scan_limit'), true);
            PERFORM set_config('hnsw.scan_mem_multiplier', current_setting('workdone.memory_multiplier'), true);
        END IF;
    END IF;
    IF current_setting('hnsw.ef_search')::int <> ef OR
        (pg_version = 170010 AND current_setting('hnsw.iterative_scan', true) IS DISTINCT FROM iteration) THEN
        RAISE EXCEPTION 'HNSW configuration mismatch';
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
    IF EXISTS (SELECT FROM vector_store WHERE embedding IS NULL OR vector_norm(embedding) = 0) THEN
        RAISE EXCEPTION 'NULL or zero vector in cosine corpus, inspect inventory';
    END IF;

    RAISE NOTICE 'settings %', jsonb_build_object('postgres', pg_version, 'pgvector', pgvector_version,
        'stage', stage, 'flyway', flyway_version, 'ef_search', current_setting('hnsw.ef_search')::integer,
        'iterative_scan', current_setting('hnsw.iterative_scan', true), 'indexes', indexes,
        'max_scan_tuples', current_setting('hnsw.max_scan_tuples', true),
        'scan_mem_multiplier', current_setting('hnsw.scan_mem_multiplier', true),
        'threshold', threshold, 'tolerance', tolerance, 'k', 1, 'repetitions', attempts,
        'read_only', current_setting('transaction_read_only'), 'shared_buffers', current_setting('shared_buffers'),
        'work_mem', current_setting('work_mem'), 'timeout', current_setting('statement_timeout'));

    -- MD5 tekstu odtwarza kolejność z ff9af54. SHA-256 formatu binarnego służy do porównania baz.
    FOR input IN
        WITH stored AS MATERIALIZED (
            SELECT DISTINCT ON (fingerprint) md5(embedding::text) COLLATE "C" AS fingerprint, embedding
            FROM vector_store ORDER BY fingerprint, id
        ), cached AS (
            SELECT DISTINCT ON (fingerprint) md5(vector::text) COLLATE "C" AS fingerprint, vector AS embedding
            FROM embedding_cache WHERE vector_norm(vector) > 0 ORDER BY fingerprint, text_hash COLLATE "C"
        ), independent AS (
            SELECT c.*, row_number() OVER (ORDER BY c.fingerprint) AS ordinal, count(*) OVER () AS total
            FROM cached c WHERE NOT EXISTS (SELECT FROM stored s WHERE s.fingerprint = c.fingerprint)
        ), sample AS (
            (SELECT 'stored' AS cohort, fingerprint, embedding, 0 AS ordinal, 0 AS total
             FROM stored WHERE stage <> 'survey' ORDER BY fingerprint LIMIT 16)
            UNION ALL
            SELECT 'cache', fingerprint, embedding, ordinal, total FROM independent
            WHERE CASE WHEN stage = 'survey' THEN ordinal BETWEEN start_at + 1 AND start_at + 32
                       WHEN cardinality(selected) > 0 THEN fingerprint = ANY(selected)
                       ELSE ordinal <= 48 END
        )
        SELECT *, encode(sha256(vector_send(embedding)), 'hex') AS binary_id
        FROM sample ORDER BY cohort COLLATE "C", fingerprint
    LOOP
        sample_count := sample_count + 1;
        IF input.cohort = 'cache' THEN cache_count := cache_count + 1; END IF;
        -- Pełny zbiór odległości, bez LIMIT i bez możliwości użycia grafu jako źródła prawdy.
        SET LOCAL enable_seqscan = on;
        SET LOCAL enable_indexscan = off;
        SET LOCAL enable_indexonlyscan = off;
        SET LOCAL enable_bitmapscan = off;
        WITH distances AS MATERIALIZED (
            SELECT id, embedding <=> input.embedding AS distance FROM vector_store
        ), best AS (SELECT min(distance) AS d FROM distances)
        SELECT count(*) FILTER (WHERE 1 - distance >= threshold), min(distance),
               min(distance) FILTER (WHERE distance > best.d),
               count(*) FILTER (WHERE distance = best.d),
               md5(string_agg(id::text, ',' ORDER BY id) FILTER (WHERE distance = best.d))
        INTO eligible, nearest, next_distance, tie_count, ties FROM distances CROSS JOIN best;
        IF nearest IS NULL OR nearest NOT BETWEEN 0 AND 2 THEN RAISE EXCEPTION 'Invalid exact distance'; END IF;
        IF stage = 'survey' THEN
            RAISE NOTICE 'survey %', concat_ws(E'\t', input.cohort, input.ordinal, input.total, input.fingerprint,
                input.binary_id, eligible, nearest, coalesce(next_distance::text, '-'));
            CONTINUE;
        END IF;
        RAISE NOTICE 'baseline %', concat_ws(E'\t', input.cohort, input.fingerprint, input.binary_id,
            eligible, nearest, tie_count, ties, coalesce(next_distance::text, '-'));

        -- Runda 0 rozgrzewa każdy wariant i identyfikuje zwrócony wiersz.
        -- W kolejnych rundach mierzona jest wyłącznie oryginalna projekcja.
        FOR repetition IN 0..attempts LOOP
            FOR v IN 0..1 LOOP
                variant := variants[1 + (sample_count + repetition + v) % 2];
                expected := CASE WHEN variant = 'filtered' AND eligible = 0 THEN 0 ELSE 1 END;
                query := ' FROM public.vector_store' ||
                         CASE WHEN variant = 'filtered' THEN threshold_filter ELSE '' END || distance_order;
                FOR i IN 0..cardinality(modes)-1 LOOP
                    mode := modes[1 + (sample_count + repetition + i) % cardinality(modes)];
                    PERFORM set_config('enable_seqscan', CASE mode WHEN 'hnsw' THEN 'off' WHEN 'exact' THEN 'on' ELSE seqscan END, true);
                    PERFORM set_config('enable_indexscan', CASE mode WHEN 'hnsw' THEN 'on' WHEN 'exact' THEN 'off' ELSE indexscan END, true);
                    PERFORM set_config('enable_indexonlyscan', CASE WHEN mode = 'exact' THEN 'off' ELSE indexonlyscan END, true);
                    PERFORM set_config('enable_bitmapscan', CASE WHEN mode = 'exact' THEN 'off' ELSE bitmapscan END, true);

                    IF repetition = 0 THEN
                        EXECUTE diagnostic || query INTO result USING input.embedding, threshold, input.embedding, 1;
                        GET DIAGNOSTICS actual_count = ROW_COUNT;
                        outcome := CASE
                            WHEN actual_count = 0 AND expected = 0 THEN 'empty'
                            WHEN actual_count = 0 THEN 'missing'
                            WHEN expected = 0 OR result.distance IS NULL OR result.distance NOT BETWEEN 0 AND 2
                                OR (variant = 'filtered' AND 1 - result.distance < threshold) THEN 'unexpected'
                            WHEN result.distance = nearest THEN 'nearest'
                            WHEN abs(result.distance - nearest) <= tolerance THEN 'within_tolerance'
                            ELSE 'wrong_neighbor' END;
                        IF mode = 'exact' AND outcome NOT IN ('nearest','empty') THEN
                            RAISE EXCEPTION 'Exact query differs from full scan for %', input.fingerprint;
                        END IF;
                        EXECUTE 'EXPLAIN (FORMAT JSON) ' || diagnostic || query
                            INTO plan USING input.embedding, threshold, input.embedding, 1;
                    ELSE
                        EXECUTE 'EXPLAIN (ANALYZE, BUFFERS, TIMING OFF, SETTINGS, FORMAT JSON) ' || projection || query
                            INTO plan USING input.embedding, threshold, input.embedding, 1;
                    END IF;

                    SELECT bool_or((node->>'Index Name') = ANY(indexes)),
                           jsonb_agg(jsonb_strip_nulls(jsonb_build_object(
                               'Node Type', node->'Node Type', 'Index Name', node->'Index Name',
                               'Actual Rows', node->'Actual Rows', 'Rows Removed by Filter', node->'Rows Removed by Filter',
                               'Shared Hit Blocks', node->'Shared Hit Blocks', 'Shared Read Blocks', node->'Shared Read Blocks',
                               'Temp Read Blocks', node->'Temp Read Blocks', 'Temp Written Blocks', node->'Temp Written Blocks')))
                    INTO uses_hnsw, nodes
                    FROM jsonb_path_query(plan, 'strict $.** ? (exists(@."Node Type"))') AS p(node);
                    uses_hnsw := coalesce(uses_hnsw, false);
                    IF (mode = 'exact' AND (uses_hnsw OR NOT nodes @> '[{"Node Type":"Seq Scan"}]'))
                       OR (mode = 'hnsw' AND NOT uses_hnsw) THEN
                        RAISE EXCEPTION 'Unexpected plan for %/% on input %', variant, mode, input.fingerprint;
                    END IF;
                    IF repetition = 0 THEN
                        warmup := warmup || jsonb_build_object(mode || variant, jsonb_build_array(uses_hnsw, actual_count));
                        RAISE NOTICE 'result %', jsonb_build_object('id', input.fingerprint, 'cohort', input.cohort,
                            'variant', variant, 'mode', mode, 'returned', actual_count, 'expected', expected,
                            'row_hash', md5(result.id::text), 'offer_id_hash', md5(result.offer), 'outcome', outcome,
                            'identical', result.identical, 'exact_ties', tie_count,
                            'exact_distance', nearest, 'distance', result.distance, 'delta', result.distance - nearest);
                        metrics := array_append(metrics, jsonb_build_object('cohort', input.cohort, 'variant', variant,
                            'mode', mode, 'outcome', outcome, 'expected', expected, 'hnsw', uses_hnsw, 'returned', actual_count));
                    ELSE
                        IF warmup->(mode || variant) IS DISTINCT FROM
                           jsonb_build_array(uses_hnsw, (plan->0->'Plan'->>'Actual Rows')::bigint) THEN
                            RAISE EXCEPTION 'Projection changed plan or result size for %', input.fingerprint;
                        END IF;
                        IF repetition = 1 THEN
                            RAISE NOTICE 'plan % % % %', input.fingerprint, variant, mode, jsonb_build_object(
                                'nodes', nodes, 'planning_ms', plan->0->'Planning Time', 'execution_ms', plan->0->'Execution Time');
                        END IF;
                        metrics := array_append(metrics, jsonb_build_object('cohort', input.cohort, 'variant', variant,
                            'mode', mode, 'hnsw', uses_hnsw, 'exec_ms', (plan->0->>'Execution Time')::numeric,
                            'total_ms', (plan->0->>'Execution Time')::numeric + (plan->0->>'Planning Time')::numeric));
                    END IF;
                END LOOP;
            END LOOP;
        END LOOP;
    END LOOP;
    IF sample_count = 0 THEN RAISE EXCEPTION 'No eligible inputs in this batch'; END IF;
    IF cardinality(selected) > 0 AND cache_count <> cardinality(selected) THEN
        RAISE EXCEPTION 'Requested cache inputs missing or repeated';
    END IF;
    FOR input IN
        SELECT m.cohort, m.variant, m.mode, count(m.outcome) AS inputs,
            count(*) FILTER (WHERE m.expected = 1) AS positives,
            avg((m.outcome IN ('nearest','within_tolerance'))::int) FILTER (WHERE m.expected = 1) AS recall_at_1,
            count(*) FILTER (WHERE m.returned <> m.expected) AS incomplete,
            count(*) FILTER (WHERE m.outcome = 'missing') AS missing,
            count(*) FILTER (WHERE m.outcome = 'unexpected') AS unexpected,
            count(*) FILTER (WHERE m.outcome = 'wrong_neighbor') AS wrong_neighbor,
            count(*) FILTER (WHERE m.outcome = 'within_tolerance') AS within_tolerance,
            count(*) FILTER (WHERE m.hnsw AND m.exec_ms IS NOT NULL) AS hnsw_plans, count(m.exec_ms) AS measured_plans,
            percentile_disc(0.50) WITHIN GROUP (ORDER BY m.exec_ms) AS exec_p50_ms,
            percentile_disc(0.95) WITHIN GROUP (ORDER BY m.exec_ms) AS exec_p95_ms,
            percentile_disc(0.95) WITHIN GROUP (ORDER BY m.total_ms) AS total_p95_ms,
            max(m.total_ms) AS total_max_ms
        FROM jsonb_to_recordset(to_jsonb(metrics)) AS m(
            cohort text, variant text, mode text, outcome text, hnsw boolean, expected integer,
            returned integer, exec_ms numeric, total_ms numeric
        )
        GROUP BY m.cohort, m.variant, m.mode ORDER BY m.cohort, m.variant, m.mode
    LOOP
        RAISE NOTICE 'summary %', to_jsonb(input);
    END LOOP;
END
$acceptance$;

ROLLBACK;
