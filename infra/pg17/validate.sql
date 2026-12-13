SET search_path = public, pg_catalog;
SELECT 'database', current_setting('server_version'), pg_database_size(current_database());
SELECT 'locale', pg_encoding_to_char(encoding), datcollate, datctype,
       datcollversion, pg_database_collation_actual_version(oid)
FROM pg_database WHERE datname = current_database();
SELECT 'extension', extname, extversion FROM pg_extension ORDER BY extname COLLATE "C";
SELECT 'history', installed_rank, version, checksum, success FROM flyway_schema_history ORDER BY installed_rank;

DO $check$
DECLARE
    latest integer;
    dims integer;
    actual integer;
    plan text;
    query text;
    used_index boolean := false;
BEGIN
    SELECT max(version::integer) INTO latest FROM flyway_schema_history
        WHERE success AND version ~ '^[0-9]+$';
    IF latest IS NULL OR EXISTS (SELECT FROM flyway_schema_history WHERE NOT success) THEN
        RAISE EXCEPTION 'Missing or unsuccessfully applied Flyway migrations';
    END IF;
    dims := CASE WHEN latest >= 3 THEN 1024 ELSE 768 END;
    SELECT atttypmod INTO actual FROM pg_attribute
        WHERE attrelid = 'job_offers'::regclass AND attname = 'embedding' AND atttypid = 'vector'::regtype;
    IF actual IS DISTINCT FROM dims OR
        (latest >= 6 AND NOT EXISTS (
            SELECT FROM pg_attribute WHERE attrelid = to_regclass('embedding_cache')
            AND attname = 'vector' AND atttypid = 'vector'::regtype AND atttypmod = 1024
        )) OR
        (latest >= 18 AND NOT EXISTS (
            SELECT FROM pg_attribute WHERE attrelid = to_regclass('semantic_embedding_cache')
            AND attname = 'embedding' AND atttypid = 'vector'::regtype AND atttypmod = 384
        )) THEN
        RAISE EXCEPTION 'Unexpected vector dimensions';
    END IF;
    IF NOT EXISTS (
        SELECT FROM pg_index i JOIN pg_class c ON c.oid = i.indexrelid
        JOIN pg_am am ON am.oid = c.relam JOIN pg_opclass op ON op.oid = i.indclass[0]
        WHERE c.oid = to_regclass('idx_offers_embedding') AND i.indrelid = 'job_offers'::regclass
        AND am.amname = 'hnsw' AND op.opcname = 'vector_cosine_ops' AND i.indisvalid AND i.indisready
    ) THEN
        RAISE EXCEPTION 'HNSW cosine index is missing or invalid';
    END IF;
    PERFORM set_config('enable_seqscan', 'off', true);
    query := format('SELECT id FROM job_offers ORDER BY embedding <=> %L::vector LIMIT 1',
                     array_prepend(1, array_fill(0, ARRAY[dims - 1]))::vector);
    FOR plan IN EXECUTE 'EXPLAIN (COSTS OFF) ' || query LOOP
        used_index := used_index OR plan LIKE '%Index Scan using idx_offers_embedding%';
    END LOOP;
    IF NOT used_index THEN RAISE EXCEPTION 'Cosine query did not use HNSW'; END IF;
    EXECUTE query;
    IF ('[1,2]'::vector <-> '[1,2]'::vector) <> 0 OR uuid_generate_v4() IS NULL THEN
        RAISE EXCEPTION 'Extension smoke check failed';
    END IF;
END
$check$;

SELECT 'HNSW cosine query and extensions verified';
