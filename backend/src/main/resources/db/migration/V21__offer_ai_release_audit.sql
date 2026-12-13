CREATE TABLE offer_ai_release (
    attempt_id uuid PRIMARY KEY REFERENCES offer_ai_attempt(id),
    cache_key char(64) NOT NULL,
    owner_id uuid NOT NULL,
    previous_state text NOT NULL CHECK (previous_state IN ('SENDING', 'UNKNOWN')),
    decided_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    decided_by text NOT NULL CHECK (decided_by = 'owner'),
    reason text NOT NULL CHECK (length(btrim(reason)) BETWEEN 1 AND 500)
);

CREATE INDEX offer_ai_history ON offer_ai_attempt(reserved_at DESC, id DESC);
CREATE INDEX offer_ai_unresolved ON offer_ai_attempt(reserved_at DESC, id DESC)
    WHERE sent_at IS NOT NULL AND state IN ('SENDING', 'UNKNOWN');
CREATE INDEX offer_ai_cache_attempt ON offer_ai_cache(attempt_id) WHERE owner_id IS NOT NULL;
