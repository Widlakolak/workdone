-- A separate offer exercises the rebuilt HNSW index without changing shared fixture rows.
WITH offer AS (
    INSERT INTO job_offers (fingerprint, source_url, status, content, embedding)
    VALUES ('fixture-07a-embedding', 'https://fixture.invalid/07a-embedding', 'NEW',
        'Synthetic migration fixture', array_fill(1::real, ARRAY[1024])::vector)
    RETURNING id, source_url, status, content, fingerprint
), alias AS (
    INSERT INTO offer_url_alias (source_url, canonical_url, offer_id)
    SELECT source_url, workdone_canonical_url(source_url), id FROM offer
), revision AS (
    INSERT INTO offer_content_revision (offer_id, provenance, source_url, content_hash, description, similarity_fingerprint)
    SELECT id, 'LEGACY_IMPORT', source_url,
        workdone_revision_hash_v1(NULL, NULL, NULL, content, NULL, NULL, NULL, NULL, NULL, NULL),
        content, fingerprint FROM offer
    RETURNING id, offer_id
)
INSERT INTO offer_lifecycle (offer_id, current_revision_id, actionable_url, processing_state, user_decision,
    notification_state, legacy_status)
SELECT o.id, r.id, o.source_url, 'UNKNOWN', 'UNKNOWN', 'UNKNOWN', o.status
FROM offer o JOIN revision r ON r.offer_id = o.id;

INSERT INTO embedding_cache(text_hash,vector) VALUES ('fixture-07a',array_fill(1::real,ARRAY[1024])::vector);

-- Top-1 fixture with a tie, an independent input above the threshold and one below it.
INSERT INTO vector_store (id, metadata, embedding)
SELECT id, json_build_object('offerId', offer_id),
       (ARRAY[x, y] || array_fill(0::real, ARRAY[1022]))::vector
FROM (VALUES
    ('00000000-0000-0000-0000-000000000001'::uuid, 'tie-a', 1::real, 0::real),
    ('00000000-0000-0000-0000-000000000002',       'tie-b', 1, 0)
) AS v(id, offer_id, x, y);

INSERT INTO embedding_cache (text_hash, vector)
SELECT key, (ARRAY[x, y] || array_fill(0::real, ARRAY[1022]))::vector
FROM (VALUES ('fixture-positive', 0.96::real, 0.28::real),
             ('fixture-negative', 0.94::real, 0.34117445::real)) AS v(key, x, y);

INSERT INTO offer_ai_account VALUES ('fixture-provider','fixture-scope','ACCOUNT');
INSERT INTO offer_ai_attempt(id,provider,account_scope,model,manual,reserved_at,sent_at,state,reserved_tokens)
VALUES (gen_random_uuid(),'fixture-provider','fixture-scope','fixture-model',false,now(),now(),'UNKNOWN',100);
INSERT INTO notification_outbox(route,state) VALUES ('INSTANT','UNKNOWN');
