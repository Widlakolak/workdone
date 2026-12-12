-- V5 fingerprints lack the request contract. Keep those rows and their schema intact.
CREATE TABLE offer_ai_cache (
    cache_key char(64) PRIMARY KEY,
    input_sha256 char(64) NOT NULL,
    endpoint_sha256 char(64) NOT NULL,
    contract text NOT NULL,
    attempt_id uuid REFERENCES offer_ai_attempt(id),
    owner_id uuid,
    score double precision CHECK (score BETWEEN 0 AND 100),
    valid_until timestamptz NOT NULL,
    delete_after timestamptz NOT NULL CHECK (delete_after >= valid_until),
    CHECK ((owner_id IS NOT NULL AND score IS NULL) OR
           (owner_id IS NULL AND score IS NOT NULL AND attempt_id IS NOT NULL))
);
CREATE INDEX offer_ai_cache_retention ON offer_ai_cache(delete_after);
