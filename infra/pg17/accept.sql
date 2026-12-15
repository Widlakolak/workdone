-- Only via psql in the isolated physical copy. No ANN or model calls.
\if :{?flyway_version}
\else
\set flyway_version 24
\endif
BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;
SET LOCAL search_path = pg_catalog, public;
SELECT 'server', current_database()='workdone_rehearsal'
    AND current_setting('server_version_num')='170010'
    AND NOT pg_is_in_recovery();
SELECT 'extensions', count(*)=4 AND bool_and(extversion=expected AND extnamespace=ns::regnamespace)
FROM (VALUES ('vector','0.8.2','public'), ('hstore','1.8','public'),
             ('uuid-ossp','1.1','public'), ('plpgsql','1.0','pg_catalog')) e(name,expected,ns)
JOIN pg_extension ON extname=name;
SELECT 'flyway', count(*)=:flyway_version AND bool_and(success AND version=installed_rank::text
    AND installed_rank BETWEEN 1 AND :flyway_version AND checksum IS NOT NULL)
    AND (:flyway_version < 25 OR (SELECT count(*)=2 AND bool_and(has_table_privilege(oid,'SELECT'))
        FROM pg_class WHERE relnamespace='public'::regnamespace AND relkind='r'
        AND relname IN ('email_alert_message','email_alert_lead')))
FROM public.flyway_schema_history;
SELECT 'dimensions', count(*)=4 AND bool_and(atttypid='vector'::regtype AND atttypmod=dims)
FROM (VALUES ('job_offers','embedding',1024), ('vector_store','embedding',1024),
             ('embedding_cache','vector',1024), ('semantic_embedding_cache','embedding',384)) v(t,col,dims)
JOIN pg_attribute ON attrelid=to_regclass('public.'||t) AND attname=col AND NOT attisdropped;
SELECT 'indexes', count(*)=2 AND bool_and(indisvalid AND indisready AND indislive
    AND amname='hnsw' AND opcname='vector_cosine_ops' AND opcnamespace='public'::regnamespace
    AND indnatts=1 AND indpred IS NULL AND indexprs IS NULL AND attname='embedding')
FROM (VALUES ('job_offers','idx_offers_embedding'), ('vector_store','spring_ai_vector_index')) v(t,idx)
JOIN pg_index i ON indexrelid=to_regclass('public.'||idx) AND indrelid=to_regclass('public.'||t)
JOIN pg_class c ON c.oid=indexrelid JOIN pg_am ON pg_am.oid=c.relam
JOIN pg_opclass op ON op.oid=i.indclass[0]
JOIN pg_attribute ON attrelid=indrelid AND attnum=i.indkey[0];
-- The 07B restore uses a single bootstrap owner. Check effective privileges
-- and fingerprint ACLs separately. Source grants still need reconciliation.
SELECT 'role', current_user=:'app' AND session_user=current_user
    AND (SELECT datdba=current_user::regrole FROM pg_database WHERE datname=current_database())
    AND has_database_privilege(current_database(),'CONNECT')
    AND has_schema_privilege('public','USAGE') AND has_schema_privilege('public','CREATE')
    AND (SELECT bool_and(relowner=current_user::regrole AND CASE WHEN relkind='r' THEN
        has_table_privilege(oid,'SELECT') AND has_table_privilege(oid,'INSERT')
        AND has_table_privilege(oid,'UPDATE') AND has_table_privilege(oid,'DELETE')
        WHEN relkind='S' THEN has_sequence_privilege(oid,'USAGE') ELSE true END)
        FROM pg_class WHERE relnamespace='public'::regnamespace AND relkind IN ('r','S','i'));
SELECT 'v19_v24', count(*)=11 AND bool_and(has_table_privilege(oid,'SELECT'))
FROM pg_class WHERE relnamespace='public'::regnamespace AND relkind='r'
AND relname IN ('offer_ai_account','offer_ai_attempt','offer_ai_cache','offer_ai_release',
    'notification_outbox','notification_item','notification_control','notification_recovery',
    'notification_digest_cycle','notification_instant_quota','discord_offer_interaction');
SELECT 'offers', EXISTS (SELECT FROM job_offers)
    AND NOT EXISTS (SELECT FROM offer_lifecycle l LEFT JOIN offer_content_revision r
        ON r.id=l.current_revision_id AND r.offer_id=l.offer_id
        WHERE l.current_revision_id IS NOT NULL AND r.id IS NULL)
    AND NOT EXISTS (SELECT FROM offer_lifecycle WHERE outbox_eligible);
SELECT 'cache', (SELECT count(vector) FROM embedding_cache)>0
    AND (SELECT count(embedding) FROM semantic_embedding_cache)>=0;
-- Hash the object inventory including physical identities and permissions.
WITH objects AS (
    SELECT jsonb_build_array(c.oid,c.relname,c.relkind,c.relowner,c.relacl,c.relfilenode,
        i.indisvalid,i.indisready,pg_get_indexdef(i.indexrelid))::text AS item
    FROM pg_class c LEFT JOIN pg_index i ON i.indexrelid=c.oid
    WHERE c.relnamespace='public'::regnamespace AND c.relkind IN ('r','i','S')
    UNION ALL SELECT jsonb_build_array(nspowner,nspacl)::text FROM pg_namespace WHERE nspname='public'
    UNION ALL SELECT jsonb_build_array(datdba,datacl)::text FROM pg_database WHERE datname=current_database()
    UNION ALL SELECT jsonb_build_array(oid,rolsuper,rolcanlogin,rolinherit)::text FROM pg_roles
)
SELECT 'catalog', encode(sha256(convert_to(string_agg(item,',' ORDER BY item COLLATE "C"),'UTF8')),'hex')
FROM objects;
COMMIT;
