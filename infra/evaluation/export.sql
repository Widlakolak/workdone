\set ON_ERROR_STOP on
BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;
SET LOCAL statement_timeout = '20s';
SET LOCAL lock_timeout = '2s';
SET LOCAL search_path = pg_catalog, public;
SET LOCAL timezone = 'UTC';

SELECT to_regclass('public.flyway_schema_history') IS NOT NULL
           AND to_regclass('public.job_offers') IS NOT NULL AS supported,
       to_regclass('public.offer_lifecycle') IS NOT NULL AND to_regclass('public.offer_content_revision') IS NOT NULL
           AND EXISTS (SELECT FROM information_schema.columns WHERE table_schema = 'public'
                       AND table_name = 'offer_lifecycle' AND column_name = 'current_revision_id') AS revisions,
       EXISTS (SELECT FROM information_schema.columns WHERE table_schema = 'public'
               AND table_name = 'offer_content_revision' AND column_name = 'source_metadata') AS metadata,
       to_regclass('public.offer_assessment_batch') IS NOT NULL
           AND EXISTS (SELECT FROM information_schema.columns WHERE table_schema = 'public'
                       AND table_name = 'offer_lifecycle' AND column_name = 'current_assessment_batch_id') AS assessments
\gset
\if :supported
SELECT coalesce(max(version::integer) FILTER (WHERE success AND version ~ '^[0-9]+$'), 0) AS flyway,
       coalesce(max(version::integer) FILTER (WHERE success AND version ~ '^[0-9]+$'), 0) BETWEEN 1 AND 18
           AND bool_and(success) AS verified
FROM public.flyway_schema_history
\gset
\else
\set verified false
\endif
\if :verified
SELECT (:flyway::int >= 9) = :'revisions'::boolean
   AND (:flyway::int >= 12) = :'metadata'::boolean
   AND (:flyway::int >= 17) = :'assessments'::boolean AS consistent,
   :flyway::int >= 2 AS publication, :flyway::int >= 4 AS priority, :flyway::int >= 7 AS raw_description
\gset
\else
\set consistent false
\endif
\if :consistent
WITH pool AS MATERIALIZED (
    SELECT id, created_at FROM public.job_offers ORDER BY created_at DESC NULLS LAST, id LIMIT 3000
), candidates AS MATERIALIZED (
\if :revisions
    SELECT r.offer_id AS id, r.id AS revision, r.title, r.location, r.salary,
           r.published_at, r.source_date, r.captured_at AS observed_at, r.provenance,
           r.source_platform, r.ingestion_provider, r.company,
           octet_length(r.description) AS description_bytes,
           l.processing_state, l.recommendation_band, l.user_decision, l.priority_score, l.matching_score,
\if :assessments
           b.status AS assessment_status, b.evaluated_at AS assessment_at, a.evidence->>'eligibility' AS assessed_eligibility,
           b.configuration_revision AS assessed_configuration, b.candidate_profile_version AS assessed_candidate,
\else
           NULL::text AS assessment_status, NULL::timestamptz AS assessment_at, NULL::text AS assessed_eligibility,
           NULL::integer AS assessed_configuration, NULL::integer AS assessed_candidate,
\endif
\if :metadata
           r.source_metadata AS meta
\else
           NULL::jsonb AS meta
\endif
    FROM pool p JOIN public.offer_lifecycle l ON l.offer_id = p.id
    JOIN public.offer_content_revision r ON (r.offer_id, r.id) = (l.offer_id, l.current_revision_id)
\if :assessments
    LEFT JOIN public.offer_assessment_batch b ON (b.offer_id, b.offer_revision_id, b.id) =
                    (l.offer_id, l.current_revision_id, l.current_assessment_batch_id)
    LEFT JOIN public.offer_assessment a ON (a.batch_id, a.search_profile_id) = (b.id, b.primary_profile_id)
\endif
\else
    SELECT o.id, NULL::bigint AS revision, o.title, o.location, NULL::text AS salary,
\if :publication
           o.published_at,
\else
           NULL::timestamptz AS published_at,
\endif
           NULL::text AS source_date, o.created_at AS observed_at,
           'LEGACY_IMPORT' AS provenance, o.metadata->>'sourcePlatform' AS source_platform,
           NULL::text AS ingestion_provider, o.company,
\if :raw_description
           octet_length(coalesce(o.raw_description, o.content)) AS description_bytes,
\else
           octet_length(o.content) AS description_bytes,
\endif
           o.status AS processing_state, NULL::text AS recommendation_band, NULL::text AS user_decision,
\if :priority
           o.priority_score,
\else
           NULL::double precision AS priority_score,
\endif
           o.matching_score,
           NULL::text AS assessment_status, NULL::timestamptz AS assessment_at,
           NULL::text AS assessed_eligibility, NULL::integer AS assessed_configuration,
           NULL::integer AS assessed_candidate, NULL::jsonb AS meta
    FROM pool p JOIN public.job_offers o USING (id)
\endif
), strata AS (
    SELECT *,
        CASE
            WHEN meta #>> '{opportunity,type}' IN ('FREELANCE_PROJECT', 'CONSULTING')
                OR meta->'employmentTypes' ? 'Freelance' OR meta->'employmentTypes' ? 'FREELANCE'
                OR title ~* '(freelanc|zlecenie)' THEN 'FREELANCE'
            WHEN title ~* '(back.?end|full.?stack|(^|[^a-z])java([^a-z]|$))' THEN 'JAVA_BACKEND_FULL_STACK'
            WHEN title ~* '(automat|integrac|integrat|(^|[^a-z])(ai|llm)([^a-z]|$)|machine learning)' THEN 'AI_AUTOMATION_INTEGRATION'
            WHEN title ~* '(support|wsparci|(^|[^a-z])qa([^a-z]|$)|test|project (assistant|coordinat))' THEN 'SUPPORT_QA_PROJECT_SUPPORT'
            ELSE 'PROBLEMATIC'
        END AS stratum,
        CASE
            WHEN processing_state = 'FILTERED' THEN 'filtered'
            WHEN assessed_eligibility = 'REVIEW_REQUIRED' THEN 'review'
            WHEN recommendation_band = 'ARCHIVED' THEN 'archived'
            WHEN coalesce(description_bytes, 0) < 400 THEN 'short'
            WHEN meta->>'workMode' ILIKE 'hybrid' THEN 'hybrid'
            WHEN meta #>> '{opportunity,project,advertisedBudget,period}' IS NOT NULL
                THEN 'budget_' || (meta #>> '{opportunity,project,advertisedBudget,period}')
            WHEN priority_score >= 65 THEN 'higher'
            WHEN priority_score < 65 THEN 'lower'
            WHEN meta->>'workMode' ILIKE 'remote' THEN 'remote'
            WHEN salary IS NOT NULL THEN 'salary'
            ELSE 'other'
        END AS variation
    FROM candidates
), balanced AS (
    SELECT *, row_number() OVER (PARTITION BY stratum, variation ORDER BY md5('05d3-v1:' || id::text), id) AS variation_rank
    FROM strata
), numbered AS (
    SELECT *, row_number() OVER (PARTITION BY stratum ORDER BY variation_rank, md5('05d3-v1:' || id::text), id) AS sample_rank
    FROM balanced
), chosen AS MATERIALIZED (
    SELECT * FROM numbered WHERE sample_rank <= CASE stratum
        WHEN 'JAVA_BACKEND_FULL_STACK' THEN 24 WHEN 'PROBLEMATIC' THEN 8 ELSE 16 END
)
SELECT jsonb_build_object(
    'flyway', :flyway::integer, 'sourceId', c.id, 'revision', c.revision, 'stratum', c.stratum,
    'company', c.company, 'sourcePlatform', c.source_platform, 'ingestionProvider', c.ingestion_provider,
    'sampling', jsonb_build_object('rank', c.sample_rank, 'state', c.processing_state, 'band', c.recommendation_band,
        'decision', c.user_decision, 'priority', c.priority_score, 'match', c.matching_score,
        'assessmentStatus', c.assessment_status, 'assessmentAt', c.assessment_at, 'assessedEligibility', c.assessed_eligibility,
        'assessedConfiguration', c.assessed_configuration, 'assessedCandidate', c.assessed_candidate),
    'offer', jsonb_build_object('title', c.title, 'description', d.description, 'location', c.location, 'salary', c.salary,
        'publishedAt', c.published_at, 'sourceDate', c.source_date, 'observedAt', c.observed_at,
        'provenance', c.provenance, 'techStack', d.tech_stack, 'rawSalary', d.raw_salary, 'sourceMetadata', c.meta))
FROM chosen c
\if :revisions
JOIN public.offer_content_revision d ON (d.offer_id, d.id) = (c.id, c.revision)
\else
JOIN public.job_offers o ON o.id = c.id
\if :raw_description
CROSS JOIN LATERAL (SELECT coalesce(o.raw_description, o.content) AS description, o.tech_stack, NULL::jsonb AS raw_salary) d
\else
CROSS JOIN LATERAL (SELECT o.content AS description, NULL::jsonb AS tech_stack, NULL::jsonb AS raw_salary) d
\endif
\endif
ORDER BY c.stratum, c.sample_rank;
\else
DO $$ BEGIN RAISE EXCEPTION 'Unsupported WorkDone schema. Run inspect.sql.'; END $$;
\endif
ROLLBACK;
