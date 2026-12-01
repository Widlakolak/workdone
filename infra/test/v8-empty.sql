SELECT (SELECT count(*) FROM offer_lifecycle) = 0
   AND (SELECT count(*) FROM candidate_profile_version) = 0
   AND (SELECT count(*) FROM search_profile) = 0
   AND (SELECT count(*) FROM search_profile_revision) = 0
   AND (SELECT count(*) FROM configuration_revision) = 0
   AND (SELECT count(*) FROM active_configuration) = 0
   AND (SELECT count(*) FROM offer_assessment) = 0;
