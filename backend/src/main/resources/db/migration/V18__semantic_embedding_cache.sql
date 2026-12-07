CREATE TABLE semantic_embedding_cache (
    representation_id text NOT NULL CHECK (representation_id ~ '^[0-9a-f]{64}$'),
    input_sha256 text NOT NULL CHECK (input_sha256 ~ '^[0-9a-f]{64}$'),
    purpose text NOT NULL CHECK (purpose IN ('QUERY', 'PASSAGE')),
    embedding vector(384) NOT NULL,
    token_count smallint NOT NULL CHECK (token_count BETWEEN 1 AND 128),
    truncated boolean NOT NULL CHECK (NOT truncated OR token_count = 128),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (representation_id, input_sha256, purpose)
);

CREATE INDEX semantic_embedding_cache_retention_idx
    ON semantic_embedding_cache (created_at, representation_id, input_sha256, purpose);
