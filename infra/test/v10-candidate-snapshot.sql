SELECT jsonb_build_object(
    'search_profiles', (SELECT jsonb_agg(to_jsonb(row_data) ORDER BY id) FROM search_profile row_data),
    'search_revisions', (SELECT jsonb_agg(to_jsonb(row_data) ORDER BY search_profile_id, revision) FROM search_profile_revision row_data),
    'configuration', (SELECT jsonb_agg(to_jsonb(row_data) ORDER BY revision) FROM configuration_revision row_data),
    'configuration_profiles', (SELECT jsonb_agg(to_jsonb(row_data) ORDER BY configuration_revision, search_profile_id)
        FROM configuration_search_profile row_data),
    'active_configuration', (SELECT to_jsonb(row_data) FROM active_configuration row_data),
    'flyway_v10', (SELECT to_jsonb(row_data) FROM flyway_schema_history row_data WHERE version='10')
);
