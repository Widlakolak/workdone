-- A lease that remains out of the runnable queue throughout the migration rehearsal.
UPDATE offer_lifecycle l SET processing_state='CLAIMED', work_due_at=statement_timestamp() + INTERVAL '1 day',
    attempts=1, claim_token='00000000-0000-4000-8000-000000000910', notifications_allowed=TRUE
FROM job_offers o WHERE l.offer_id=o.id AND o.fingerprint='fixture-new';

INSERT INTO offer_provider_identity (provider_namespace, external_id, offer_id)
SELECT 'fixture-provider', 'synthetic-id', id FROM job_offers WHERE fingerprint='fixture-new';

INSERT INTO offer_url_alias (source_url, canonical_url, offer_id)
SELECT 'https://fixture.invalid/synthetic-alias', 'https://fixture.invalid/synthetic-alias', id
FROM job_offers WHERE fingerprint='fixture-new';

INSERT INTO candidate_profile_version (version, facts) VALUES (1, '{"fixture":true}');
