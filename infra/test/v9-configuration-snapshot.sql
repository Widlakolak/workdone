SELECT jsonb_build_object(
    'lifecycle', (SELECT jsonb_agg(to_jsonb(row_data) - ARRAY['current_assessment_batch_id','outbox_eligible'] ORDER BY offer_id) FROM offer_lifecycle row_data),
    'revisions', (SELECT jsonb_agg(to_jsonb(row_data) - 'source_metadata' ORDER BY id) FROM offer_content_revision row_data),
    'aliases', (SELECT jsonb_agg(to_jsonb(row_data) ORDER BY source_url) FROM offer_url_alias row_data),
    'identities', (SELECT jsonb_agg(to_jsonb(row_data) ORDER BY offer_id) FROM offer_provider_identity row_data),
    'assessments', (SELECT jsonb_agg(to_jsonb(row_data) - ARRAY['offer_revision_id', 'batch_id', 'vocabulary_version'] ORDER BY id)
        FROM offer_assessment row_data),
    'candidate', (SELECT jsonb_agg(to_jsonb(row_data) ORDER BY version) FROM candidate_profile_version row_data),
    'flyway_v9', (SELECT to_jsonb(row_data) FROM flyway_schema_history row_data WHERE version='9')
);
