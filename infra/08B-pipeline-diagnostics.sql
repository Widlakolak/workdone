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
    to_regclass('public.notification_outbox') IS NOT NULL AS outbox_available,
    to_regclass('public.active_configuration') IS NOT NULL AS active_configuration_available,
    to_regclass('public.active_candidate_profile') IS NOT NULL AS active_candidate_available,
    to_regclass('public.candidate_document_classification') IS NOT NULL AS document_classification_available,
    to_regclass('public.provider_poll_window') IS NOT NULL AS provider_rotation_available
\gset

\if :revisions_available
-- Offer lifecycle is one row per offer. This section does not count revisions.
SELECT l.processing_state, l.recommendation_band, l.notification_state,
       l.notifications_allowed, l.attempts, count(*) AS offers
FROM public.offer_lifecycle l
GROUP BY 1, 2, 3, 4, 5
ORDER BY 1, 2, 3, 4, 5;

-- Pending/claimed/failed are lifecycle states, not assessment counts.
SELECT
    count(*) FILTER (WHERE l.processing_state = 'PENDING') AS pending,
    count(*) FILTER (WHERE l.processing_state = 'CLAIMED') AS claimed,
    count(*) FILTER (WHERE l.processing_state = 'FAILED') AS failed,
    count(*) FILTER (WHERE l.processing_state = 'FILTERED') AS filtered,
    count(*) FILTER (WHERE l.processing_state = 'PROCESSED') AS processed,
    count(*) FILTER (WHERE l.processing_state NOT IN ('PENDING', 'CLAIMED', 'PROCESSED', 'FILTERED', 'FAILED')) AS unknown,
    min(r.captured_at) FILTER (WHERE l.processing_state = 'PENDING') AS oldest_pending_captured_at,
    min(l.work_due_at) FILTER (WHERE l.processing_state = 'PENDING') AS oldest_pending_due_at,
    count(*) AS lifecycle_offers
FROM public.offer_lifecycle l
JOIN public.offer_content_revision r
  ON (r.offer_id, r.id) = (l.offer_id, l.current_revision_id);
\endif

\if :assessments_available
-- All batch history, including stale batches retained for older revisions.
SELECT b.evaluation_source, b.status,
       b.configuration_revision, b.candidate_profile_version,
       count(*) AS batches,
       count(DISTINCT b.offer_id) AS distinct_offers,
       count(DISTINCT (b.offer_id, b.offer_revision_id)) AS distinct_offer_revisions,
       min(b.evaluated_at) AS oldest_evaluated,
       max(b.evaluated_at) AS newest_evaluated
FROM public.offer_assessment_batch b
GROUP BY 1, 2, 3, 4
ORDER BY 1, 2, 3, 4;

-- Newest assessment of only the current offer revision.
SELECT b.status, b.evaluation_source,
       b.configuration_revision, b.candidate_profile_version,
       count(*) AS batches,
       count(DISTINCT b.offer_id) AS distinct_offers
FROM public.offer_lifecycle l
JOIN public.offer_assessment_batch b
  ON b.id = l.current_assessment_batch_id
 AND b.offer_id = l.offer_id
 AND b.offer_revision_id = l.current_revision_id
GROUP BY 1, 2, 3, 4
ORDER BY 1, 2, 3, 4;

-- Batch outcomes do not include REVIEW_REQUIRED; it is a per-profile eligibility result.
SELECT
    count(*) FILTER (WHERE b.status = 'NO_APPLICABLE_PROFILE') AS no_applicable_profile,
    count(*) FILTER (WHERE b.status = 'EXCLUDED') AS excluded,
    count(*) FILTER (WHERE b.status = 'RECOMMENDATION') AS recommendation,
    count(*) AS all_historical_batches
FROM public.offer_assessment_batch b;

-- Per-profile assessments are separate from batch and offer counts.
SELECT sp.profile_key,
       coalesce(a.evidence->>'eligibility', 'UNRECORDED') AS profile_eligibility,
       a.evaluation_source,
       count(*) AS profile_assessments,
       count(DISTINCT a.offer_id) AS distinct_offers,
       count(DISTINCT (a.offer_id, a.offer_revision_id)) AS distinct_offer_revisions
FROM public.offer_assessment a
JOIN public.search_profile sp ON sp.id = a.search_profile_id
GROUP BY 1, 2, 3
ORDER BY 1, 2, 3;

-- REVIEW_REQUIRED exists in profile eligibility evidence, not in batch status.
SELECT coalesce(a.evidence->>'eligibility', 'UNRECORDED') AS profile_eligibility,
       count(*) AS profile_assessments,
       count(DISTINCT a.offer_id) AS distinct_offers
FROM public.offer_assessment a
WHERE a.evidence->>'eligibility' = 'REVIEW_REQUIRED'
GROUP BY 1;

-- Active and stale assessment state for the current lifecycle revision.
SELECT
    count(*) FILTER (WHERE l.current_assessment_batch_id IS NULL) AS current_revision_without_batch,
    count(*) FILTER (WHERE b.id IS NULL) AS current_revision_no_resolvable_batch,
    count(*) FILTER (WHERE b.id IS NOT NULL
        AND b.offer_revision_id = l.current_revision_id
        AND b.configuration_revision = ac.revision
        AND b.configuration_activation_version = ac.activation_version
        AND b.candidate_profile_version = ap.version
        AND b.candidate_activation_version = ap.activation_version) AS current_matches_active_versions,
    count(*) FILTER (WHERE b.id IS NOT NULL
        AND NOT (b.offer_revision_id = l.current_revision_id
              AND b.configuration_revision = ac.revision
              AND b.configuration_activation_version = ac.activation_version
              AND b.candidate_profile_version = ap.version
              AND b.candidate_activation_version = ap.activation_version)) AS current_is_stale
FROM public.offer_lifecycle l
LEFT JOIN public.offer_assessment_batch b ON b.id = l.current_assessment_batch_id
LEFT JOIN public.active_configuration ac ON ac.singleton
LEFT JOIN public.active_candidate_profile ap ON ap.singleton;
\endif

\if :active_configuration_available
-- Active configuration and candidate pointers are listed without candidate facts.
SELECT ac.revision AS active_configuration_revision,
       ac.activation_version AS active_configuration_activation,
       cr.settings->>'matchingMode' AS matching_mode
FROM public.active_configuration ac
JOIN public.configuration_revision cr ON cr.revision = ac.revision
WHERE ac.singleton;
\endif

\if :active_candidate_available
SELECT ap.version AS active_candidate_profile_version,
       ap.activation_version AS active_candidate_activation
FROM public.active_candidate_profile ap
WHERE ap.singleton;
\endif

\if :assessments_available
\if :active_configuration_available
-- Active profile membership and effective criteria stored in JSON settings.
SELECT sp.profile_key,
       csp.search_profile_revision,
       pr.settings->>'enabled' AS enabled,
       pr.settings->'criteria' AS criteria,
       pr.settings->'preferences' AS preferences
FROM public.active_configuration ac
JOIN public.configuration_search_profile csp
  ON csp.configuration_revision = ac.revision
JOIN public.search_profile sp ON sp.id = csp.search_profile_id
JOIN public.search_profile_revision pr
  ON pr.search_profile_id = csp.search_profile_id
 AND pr.revision = csp.search_profile_revision
WHERE ac.singleton
ORDER BY sp.profile_key;
\endif
\endif

\if :document_classification_available
-- Document counts only; no relative paths or parsed document content.
SELECT r.document_type,
       r.extraction_state,
       coalesce(c.classification, 'UNCONFIRMED') AS classification,
       count(*) AS revision_count
FROM public.candidate_document_revision r
LEFT JOIN public.candidate_document_classification c ON c.revision_id = r.id
GROUP BY 1, 2, 3
ORDER BY 1, 2, 3;
\endif

\if :provider_rotation_available
-- Recorded provider-to-profile search slots; signatures are omitted.
SELECT provider,
       count(*) AS search_slots,
       max((slot.value->>'attemptedAt')::timestamptz) AS latest_attempt
FROM public.provider_poll_window p
CROSS JOIN LATERAL jsonb_each(p.search_attempts) slot
WHERE slot.key <> '@lastPool'
GROUP BY provider
ORDER BY provider;

SELECT provider,
       slot.key AS profile_or_market_slot,
       (slot.value->>'attemptedAt')::timestamptz AS attempted_at
FROM public.provider_poll_window p
CROSS JOIN LATERAL jsonb_each(p.search_attempts) slot
WHERE slot.key <> '@lastPool'
ORDER BY attempted_at DESC NULLS LAST, provider, profile_or_market_slot
LIMIT 100;
\endif

\if :outbox_available
SELECT route, state, count(*) AS messages
FROM public.notification_outbox
GROUP BY 1, 2
ORDER BY 1, 2;
\endif

ROLLBACK;
