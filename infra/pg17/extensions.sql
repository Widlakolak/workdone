-- pg_restore creates extensions at the target's default version. Check the
-- supported source versions and the actual restored versions independently.
DO $extensions$
DECLARE
    extension record;
    source_server boolean := current_setting('server_version_num')::integer / 10000 = 15;
BEGIN
    FOR extension IN
        WITH supported(name, schema_name, target_version, required) AS (VALUES
            ('plpgsql', 'pg_catalog', '1.0', true),
            ('uuid-ossp', 'public', '1.1', true),
            ('vector', 'public', '0.8.2', true),
            ('hstore', 'public', '1.8', false)
        )
        SELECT coalesce(s.name, e.extname::text) AS name, s.required, s.target_version,
               s.schema_name, e.extversion, n.nspname
        FROM supported s FULL JOIN pg_catalog.pg_extension e ON e.extname::text = s.name
        LEFT JOIN pg_catalog.pg_namespace n ON n.oid = e.extnamespace
        ORDER BY 1
    LOOP
        IF extension.target_version IS NULL THEN
            RAISE EXCEPTION 'Unreviewed extension % version % in schema % requires a separate compatibility check',
                extension.name, extension.extversion, extension.nspname;
        ELSIF extension.extversion IS NULL THEN
            IF extension.required THEN
                RAISE EXCEPTION 'Missing required extension %', extension.name;
            END IF;
            CONTINUE;
        END IF;
        IF extension.nspname <> extension.schema_name THEN
            RAISE EXCEPTION 'Extension % version % is in schema %, expected %',
                extension.name, extension.extversion, extension.nspname, extension.schema_name;
        END IF;
        IF source_server AND extension.name = 'vector' THEN
            IF extension.extversion !~ '^0[.]([5-7][.][0-9]+|8[.][0-2])$' THEN
                RAISE EXCEPTION 'Unsupported source pgvector %, expected 0.5.x through 0.8.2', extension.extversion;
            END IF;
        ELSIF extension.extversion <> extension.target_version THEN
            RAISE EXCEPTION 'Unsupported extension % version %, expected %',
                extension.name, extension.extversion, extension.target_version;
        END IF;
    END LOOP;
END
$extensions$;
