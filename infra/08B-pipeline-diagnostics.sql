\set ON_ERROR_STOP on
BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;
SET LOCAL statement_timeout = '20s';
SET LOCAL lock_timeout = '2s';
SET LOCAL timezone = 'UTC';

SELECT
    to_regclass('public.offer_lifecycle') IS NOT NULL
        AND EXISTS (SELECT FROM information_schema.columns
                    WHERE table_schema = 'public' AND table_name = 'offer_lifecycle'
                      AND column_name = 'current_revision_id') AS revisions_available,
    to_regclass('public.offer_assessment_batch') IS NOT NULL
        AND to_regclass('public.offer_assessment') IS NOT NULL
        AND to_regclass('public.search_profile') IS NOT NULL AS assessments_available,
    to_regclass('public.notification_outbox') IS NOT NULL AS outbox_available
\gset

\if :revisions_available
SELECT l.processing_state,
       l.recommendation_band,
       l.notification_state,
       l.notifications_allowed,
       l.attempts,
       count(*) AS offers
FROM public.offer_lifecycle l
GROUP BY 1, 2, 3, 4, 5
ORDER BY 1, 2, 3, 4, 5;

SELECT
    count(*) FILTER (WHERE l.processing_state = 'PENDING') AS pending,
    count(*) FILTER (WHERE l.processing_state = 'CLAIMED') AS claimed,
    count(*) FILTER (WHERE l.processing_state = 'FAILED') AS failed,
    count(*) FILTER (WHERE l.processing_state = 'FILTERED') AS filtered,
    count(*) FILTER (WHERE l.processing_state = 'PROCESSED') AS processed,
    min(r.captured_at) FILTER (WHERE l.processing_state = 'PENDING') AS oldest_pending_captured_at,
    min(l.work_due_at) FILTER (WHERE l.processing_state = 'PENDING') AS oldest_pending_due_at
FROM public.offer_lifecycle l
JOIN public.offer_content_revision r
  ON (r.offer_id, r.id) = (l.offer_id, l.current_revision_id);
\endif

\if :assessments_available
SELECT b.status,
       count(*) AS batches,
       min(b.evaluated_at) AS oldest_evaluated,
       max(b.evaluated_at) AS newest_evaluated
FROM public.offer_assessment_batch b
GROUP BY 1
ORDER BY 1;

SELECT sp.profile_key,
       a.evidence->>'eligibility' AS eligibility,
       count(*) AS assessments
FROM public.offer_assessment_batch b
JOIN public.offer_assessment a ON a.batch_id = b.id
JOIN public.search_profile sp ON sp.id = a.search_profile_id
GROUP BY 1, 2
ORDER BY 1, 2;
\endif

\if :outbox_available
SELECT route, state, count(*) AS messages
FROM public.notification_outbox
GROUP BY 1, 2
ORDER BY 1, 2;
\endif

ROLLBACK;
