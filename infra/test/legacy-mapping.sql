-- Read-only rehearsal. Stage 03B will map the final authoritative status at cutover.
WITH preview AS (
    SELECT DISTINCT status AS legacy_status,
        CASE status WHEN 'NEW' THEN 'PENDING' WHEN 'ANALYZED' THEN 'PROCESSED' ELSE 'UNKNOWN' END AS processing_state,
        'UNKNOWN' AS recommendation_band,
        CASE WHEN status IN ('APPLIED', 'REJECTED') THEN status ELSE 'UNKNOWN' END AS user_decision,
        CASE status WHEN 'SENT' THEN 'LEGACY_SENT' ELSE 'UNKNOWN' END AS notification_state,
        NULL::timestamptz AS delivered_at
    FROM job_offers
), expected (legacy_status, processing_state, recommendation_band, user_decision, notification_state, delivered_at) AS (
    VALUES ('NEW', 'PENDING', 'UNKNOWN', 'UNKNOWN', 'UNKNOWN', NULL::timestamptz),
           ('ANALYZED', 'PROCESSED', 'UNKNOWN', 'UNKNOWN', 'UNKNOWN', NULL),
           ('ARCHIVED', 'UNKNOWN', 'UNKNOWN', 'UNKNOWN', 'UNKNOWN', NULL),
           ('APPLIED', 'UNKNOWN', 'UNKNOWN', 'APPLIED', 'UNKNOWN', NULL),
           ('REJECTED', 'UNKNOWN', 'UNKNOWN', 'REJECTED', 'UNKNOWN', NULL),
           ('SENT', 'UNKNOWN', 'UNKNOWN', 'UNKNOWN', 'LEGACY_SENT', NULL),
           ('GHOST_JOB', 'UNKNOWN', 'UNKNOWN', 'UNKNOWN', 'UNKNOWN', NULL),
           ('FIXTURE_UNKNOWN', 'UNKNOWN', 'UNKNOWN', 'UNKNOWN', 'UNKNOWN', NULL)
)
SELECT NOT EXISTS ((TABLE preview EXCEPT TABLE expected) UNION ALL (TABLE expected EXCEPT TABLE preview));
