\set ON_ERROR_STOP on
BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;
SET LOCAL statement_timeout = '15s';
SET LOCAL lock_timeout = '2s';
SET LOCAL search_path = pg_catalog, public;

SELECT current_setting('server_version') AS postgresql, current_setting('transaction_read_only') AS read_only;
SELECT table_schema, table_name, column_name, data_type
FROM information_schema.columns
WHERE table_schema NOT IN ('pg_catalog', 'information_schema')
  AND table_name IN ('flyway_schema_history', 'job_offers', 'offer_content_revision', 'offer_lifecycle',
                     'offer_assessment_batch', 'offer_assessment', 'offer_provider_identity')
ORDER BY table_schema, table_name, ordinal_position
LIMIT 250;

SELECT to_regclass('public.flyway_schema_history') IS NOT NULL AS flyway,
       to_regclass('public.job_offers') IS NOT NULL AS offers,
       to_regclass('public.offer_lifecycle') IS NOT NULL AND to_regclass('public.offer_content_revision') IS NOT NULL
           AND EXISTS (SELECT FROM information_schema.columns
                       WHERE table_schema = 'public' AND table_name = 'offer_lifecycle'
                         AND column_name = 'current_revision_id') AS revisions,
       EXISTS (SELECT FROM information_schema.columns
               WHERE table_schema = 'public' AND table_name = 'offer_content_revision'
                 AND column_name = 'source_metadata') AS metadata
\gset
\if :flyway
SELECT installed_rank, version, success
FROM public.flyway_schema_history ORDER BY installed_rank DESC LIMIT 25;
\endif
\if :offers
SELECT count(*) AS stored_offers FROM public.job_offers;
\endif
\if :revisions
SELECT count(*) AS current_revisions FROM public.offer_lifecycle l
JOIN public.offer_content_revision r ON (r.offer_id, r.id) = (l.offer_id, l.current_revision_id);
SELECT processing_state, recommendation_band, count(*) FROM public.offer_lifecycle GROUP BY 1, 2 ORDER BY 1, 2;
\if :metadata
SELECT coalesce(r.source_metadata #>> '{opportunity,type}', 'UNRECORDED') AS opportunity_type,
       coalesce(r.ingestion_provider, 'UNRECORDED') AS provider, r.provenance, count(*)
FROM public.offer_lifecycle l
JOIN public.offer_content_revision r ON (r.offer_id, r.id) = (l.offer_id, l.current_revision_id)
GROUP BY 1, 2, 3 ORDER BY count(*) DESC, 1, 2, 3 LIMIT 80;
\else
SELECT coalesce(r.ingestion_provider, 'UNRECORDED') AS provider, r.provenance, count(*)
FROM public.offer_lifecycle l
JOIN public.offer_content_revision r ON (r.offer_id, r.id) = (l.offer_id, l.current_revision_id)
GROUP BY 1, 2 ORDER BY count(*) DESC, 1, 2 LIMIT 80;
\endif
\elif :offers
SELECT status, count(*) FROM public.job_offers GROUP BY 1 ORDER BY 2 DESC, 1 LIMIT 30;
\endif
ROLLBACK;
