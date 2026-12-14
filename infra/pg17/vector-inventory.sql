-- Wyłącznie agregaty z kopii. Klucze cache, metadane ofert i współrzędne pozostają w bazie.
\set ON_ERROR_STOP on
BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;
SET LOCAL search_path = pg_catalog, public;
SET LOCAL lock_timeout = '2s';
SET LOCAL statement_timeout = '30s';
SET LOCAL max_parallel_workers_per_gather = 0;

DO $check$
BEGIN
    IF current_database() <> 'workdone_rehearsal' OR NOT EXISTS (
        SELECT FROM pg_extension WHERE extname = 'vector'
          AND (current_setting('server_version_num'), extversion) IN (('150004', '0.5.1'), ('170010', '0.8.2'))
    ) THEN
        RAISE EXCEPTION 'Wymagana kopia PG15.4/0.5.1 lub PG17.10/0.8.2 w bazie workdone_rehearsal';
    END IF;
    -- Załadowanie rozszerzenia rejestruje jego parametry w pg_settings.
    PERFORM vector_norm('[1,0]'::vector);
END
$check$;

SELECT 'settings', current_setting('server_version_num'), extversion,
       current_setting('work_mem'), current_setting('maintenance_work_mem'), current_setting('shared_buffers')
FROM pg_extension WHERE extname = 'vector';
SELECT 'parameter', name, setting, min_val, max_val, enumvals
FROM pg_settings WHERE name LIKE 'hnsw.%' ORDER BY name;

-- W obu odbieranych wersjach wartości domyślne m i ef_construction to 16 i 64.
-- Pominięto definicje predykatów i wyrażeń, które mogłyby zawierać literały.
SELECT 'index', c.relname, op.opcname, i.indisvalid, i.indisready, pg_relation_size(c.oid),
       c.reloptions, COALESCE(opts.m, 16) AS m, COALESCE(opts.ef_construction, 64) AS ef_construction,
       CASE WHEN i.indpred IS NULL AND i.indexprs IS NULL THEN pg_get_indexdef(c.oid) END
FROM pg_index i JOIN pg_class c ON c.oid = i.indexrelid
JOIN pg_am am ON am.oid = c.relam JOIN pg_opclass op ON op.oid = i.indclass[0]
CROSS JOIN LATERAL (
    SELECT max(option_value::integer) FILTER (WHERE option_name = 'm') AS m,
           max(option_value::integer) FILTER (WHERE option_name = 'ef_construction') AS ef_construction
    FROM pg_options_to_table(c.reloptions)
) opts
WHERE i.indrelid = 'vector_store'::regclass AND am.amname = 'hnsw'
ORDER BY c.relname;

SELECT 'storage', attrelid::regclass, attname, format_type(atttypid, atttypmod), attstorage,
       pg_table_size(attrelid)
FROM pg_attribute
WHERE (attrelid, attname) IN (('vector_store'::regclass, 'embedding'), ('embedding_cache'::regclass, 'vector'))
ORDER BY attname;

-- Ujemne współrzędne wykluczają wynik aktualnego LocalHashEmbeddingModel.
-- Sam brak takich współrzędnych nie identyfikuje modelu.
WITH vectors AS (
    SELECT 'stored' AS cohort, embedding AS v FROM vector_store
    UNION ALL
    SELECT 'cache', vector FROM embedding_cache
), features AS MATERIALIZED (
    SELECT cohort, sha256(vector_send(v)) AS fingerprint, vector_norm(v) AS norm,
           0::real > ANY(v::real[]) AS has_negative
    FROM vectors
)
SELECT 'distribution', cohort, jsonb_build_object(
    'rows', count(*), 'null', count(*) FILTER (WHERE norm IS NULL),
    'zero', count(*) FILTER (WHERE norm = 0), 'negative_component', count(*) FILTER (WHERE has_negative),
    'unit_1e-5', count(*) FILTER (WHERE abs(norm - 1) <= 1e-5),
    'norm_min', min(norm), 'norm_max', max(norm),
    'norm_p05_p50_p95', percentile_cont(ARRAY[0.05, 0.5, 0.95]) WITHIN GROUP (ORDER BY norm),
    'binary_sha256', encode(sha256(string_agg(fingerprint, ''::bytea ORDER BY fingerprint)), 'hex')
)
FROM features GROUP BY cohort ORDER BY cohort;

-- Identyczność bitowa według vector_send. Różne wektory o równym cosinusie mogą mieć inne skróty.
WITH copies AS (
    SELECT sha256(vector_send(embedding)) AS fingerprint, count(*) AS n
    FROM vector_store WHERE embedding IS NOT NULL GROUP BY 1
)
SELECT 'duplicates', jsonb_build_object(
    'distinct_vectors', count(*), 'repeated_groups', count(*) FILTER (WHERE n > 1),
    'extra_rows', COALESCE(sum(n - 1), 0), 'max_copies', max(n)
) FROM copies;

WITH offers AS (
    SELECT count(*) AS rows_per_offer, count(DISTINCT sha256(vector_send(embedding))) AS distinct_vectors
    FROM vector_store WHERE metadata->>'offerId' IS NOT NULL GROUP BY metadata->>'offerId'
)
SELECT 'per_offer', rows_per_offer, distinct_vectors, count(*) AS offers
FROM offers GROUP BY rows_per_offer, distinct_vectors ORDER BY rows_per_offer, distinct_vectors;

SELECT 'provenance', 'stored', jsonb_build_object(
    'missing_offer_id', count(*) FILTER (WHERE metadata->>'offerId' IS NULL),
    'with_model_key', count(model_key), 'distinct_model_keys', count(DISTINCT model_key)
)
FROM (
    SELECT metadata, COALESCE(metadata->>'embeddingModel', metadata->>'embedding_model', metadata->>'model') AS model_key
    FROM vector_store
) stored;
SELECT 'provenance', 'cache', CASE WHEN text_hash LIKE 'local-v1:%' THEN 'local-v1' ELSE 'unknown' END,
       count(*), count(*) FILTER (WHERE 0::real > ANY(vector::real[]))
FROM embedding_cache GROUP BY 3 ORDER BY 3;
ROLLBACK;
