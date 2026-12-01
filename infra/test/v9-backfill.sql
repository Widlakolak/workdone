SELECT (SELECT count(*) FROM job_offers) = 13
   AND (SELECT count(*) FROM offer_lifecycle) = 13
   AND (SELECT count(*) FROM offer_content_revision) = 13
   AND (SELECT count(*) FROM offer_url_alias) = 13
   AND (SELECT count(*) FROM offer_provider_identity) = 0
   AND (SELECT count(*) FROM offer_assessment) = 0
   AND NOT EXISTS (
       SELECT 1 FROM job_offers o
       LEFT JOIN offer_lifecycle l ON l.offer_id = o.id
       LEFT JOIN offer_content_revision r ON r.offer_id = o.id AND r.id = l.current_revision_id
       LEFT JOIN offer_url_alias a ON a.source_url = o.source_url AND a.offer_id = o.id
       WHERE l.offer_id IS NULL OR r.id IS NULL OR a.offer_id IS NULL
          OR l.legacy_status IS DISTINCT FROM o.status
          OR l.processing_state <> CASE o.status WHEN 'NEW' THEN 'PENDING' WHEN 'ANALYZED' THEN 'PROCESSED' ELSE 'UNKNOWN' END
          OR l.user_decision <> CASE WHEN o.status IN ('APPLIED', 'REJECTED') THEN o.status ELSE 'UNKNOWN' END
          OR l.notification_state <> CASE WHEN o.status = 'SENT' THEN 'LEGACY_SENT' ELSE 'UNKNOWN' END
          OR l.recommendation_band <> 'UNKNOWN' OR l.ghost_job <> (o.status = 'GHOST_JOB')
          OR l.delivered_at IS NOT NULL OR l.notification_attempted_at IS NOT NULL OR l.notifications_allowed
          OR l.actionable_url IS DISTINCT FROM o.source_url
          OR l.matching_score IS DISTINCT FROM o.matching_score OR l.priority_score IS DISTINCT FROM o.priority_score
          OR r.provenance <> 'LEGACY_IMPORT' OR r.raw_salary IS NOT NULL OR r.salary IS NOT NULL
          OR r.published_at IS DISTINCT FROM o.published_at OR r.tech_stack IS DISTINCT FROM o.tech_stack
          OR r.description IS DISTINCT FROM coalesce(o.raw_description, o.content)
   );
