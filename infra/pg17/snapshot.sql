-- Run in a read-only repeatable-read transaction. The caller supplies its snapshot.
SET LOCAL search_path = public, pg_catalog;
SET LOCAL TIME ZONE 'UTC';
SET LOCAL DateStyle = 'ISO, YMD';
SET LOCAL IntervalStyle = 'iso_8601';
SET LOCAL extra_float_digits = 3;
SET LOCAL bytea_output = 'hex';

-- Versions are checked by extensions.sql. Only pgvector changes version on restore.
SELECT 'extension', extname, extnamespace::regnamespace
FROM pg_catalog.pg_extension ORDER BY extname COLLATE "C";

-- Hash complete rows without exporting their content. Process fixed batches of
-- distinct hashes so that string_agg remains bounded even for large tables.
SELECT format($sql$
    WITH hashes AS (
        SELECT encode(sha256(convert_to(to_jsonb(t)::text, 'UTF8')), 'hex') AS hash, count(*) AS copies
        FROM ONLY %1$I.%2$I AS t GROUP BY 1
    ), batches AS (
        SELECT hash, copies, (row_number() OVER (ORDER BY hash COLLATE "C") - 1) / 1024 AS batch
        FROM hashes
    )
    SELECT 'table', %3$L, 'count', count(*)::text FROM ONLY %1$I.%2$I
    UNION ALL
    SELECT 'table', %3$L, 'batch-' || batch, encode(sha256(convert_to(
        string_agg(hash || ':' || copies, ',' ORDER BY hash COLLATE "C"), 'UTF8')), 'hex')
    FROM batches GROUP BY batch ORDER BY 3;
$sql$, n.nspname, c.relname, format('%I.%I', n.nspname, c.relname))
FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
WHERE c.relkind = 'r' AND n.nspname = 'public'
ORDER BY c.relname COLLATE "C"
\gexec

SELECT format('SELECT %L, %L, last_value, is_called FROM %I.%I;',
              'sequence', format('%I.%I', n.nspname, c.relname), n.nspname, c.relname)
FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
WHERE c.relkind = 'S' AND n.nspname = 'public' ORDER BY c.relname COLLATE "C"
\gexec

SELECT 'flyway', installed_rank, version, checksum, success,
       encode(sha256(convert_to(to_jsonb(h)::text, 'UTF8')), 'hex')
FROM flyway_schema_history h ORDER BY installed_rank;

-- Only fixed WorkDone tables and state columns. Older schemas omit some.
SELECT format($sql$
    SELECT 'state', %3$L, %1$I, count(*) FROM public.%2$I GROUP BY %1$I ORDER BY %1$I COLLATE "C";
$sql$, a.attname, c.relname, c.relname || '.' || a.attname)
FROM pg_attribute a JOIN pg_class c ON c.oid = a.attrelid
JOIN pg_namespace n ON n.oid = c.relnamespace
WHERE n.nspname = 'public' AND a.attnum > 0 AND NOT a.attisdropped
AND (c.relname, a.attname) IN (
    ('job_offers', 'status'), ('offer_lifecycle', 'processing_state'),
    ('offer_lifecycle', 'user_decision'), ('manual_offer_import', 'state'),
    ('offer_ai_attempt', 'state'), ('notification_outbox', 'state')
)
ORDER BY c.relname COLLATE "C", a.attname COLLATE "C"
\gexec

SELECT 'vector-column', c.relname, a.attname, format_type(a.atttypid, a.atttypmod)
FROM pg_attribute a JOIN pg_class c ON c.oid = a.attrelid
JOIN pg_namespace n ON n.oid = c.relnamespace
WHERE n.nspname = 'public' AND a.atttypid = 'vector'::regtype
  AND a.attnum > 0 AND NOT a.attisdropped
ORDER BY c.relname COLLATE "C", a.attname COLLATE "C";

SELECT 'vector-index', c.relname, am.amname, i.indisvalid, i.indisready, pg_get_indexdef(c.oid)
FROM pg_index i JOIN pg_class c ON c.oid = i.indexrelid
JOIN pg_namespace n ON n.oid = c.relnamespace JOIN pg_am am ON am.oid = c.relam
WHERE n.nspname = 'public' AND am.amname IN ('hnsw', 'ivfflat')
ORDER BY c.relname COLLATE "C";
