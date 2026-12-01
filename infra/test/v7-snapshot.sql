SELECT jsonb_build_object(
    'job_offers', (SELECT jsonb_agg(to_jsonb(row_data) ORDER BY id) FROM job_offers row_data),
    'ai_analysis_cache', (SELECT jsonb_agg(to_jsonb(row_data) ORDER BY fingerprint) FROM ai_analysis_cache row_data),
    'embedding_cache', (SELECT jsonb_agg(to_jsonb(row_data) ORDER BY text_hash) FROM embedding_cache row_data),
    'vector_store', (SELECT jsonb_agg(to_jsonb(row_data) ORDER BY id) FROM vector_store row_data),
    'flyway_v1_v7', (SELECT jsonb_agg(to_jsonb(row_data) ORDER BY installed_rank)
                     FROM flyway_schema_history row_data WHERE version IN ('1','2','3','4','5','6','7'))
);
