CREATE TABLE offer_ai_account (
    provider text NOT NULL,
    account_scope text NOT NULL,
    pooling text NOT NULL CHECK (pooling IN ('MODEL', 'ACCOUNT')),
    PRIMARY KEY (provider, account_scope)
);

CREATE TABLE offer_ai_attempt (
    id uuid PRIMARY KEY,
    provider text NOT NULL,
    account_scope text NOT NULL,
    model text NOT NULL,
    manual boolean NOT NULL,
    reserved_at timestamptz NOT NULL,
    sent_at timestamptz,
    finished_at timestamptz,
    state text NOT NULL CHECK (state IN ('RESERVED','SENDING','SUCCESS','ERROR','UNKNOWN')),
    failure text,
    reserved_tokens integer NOT NULL CHECK (reserved_tokens > 0),
    actual_tokens integer CHECK (actual_tokens > 0),
    cooldown_until timestamptz,
    FOREIGN KEY (provider, account_scope) REFERENCES offer_ai_account
);

CREATE INDEX offer_ai_window ON offer_ai_attempt(provider, account_scope, (coalesce(sent_at, reserved_at)));
CREATE INDEX offer_ai_cooldown ON offer_ai_attempt(provider, account_scope, cooldown_until)
    WHERE cooldown_until IS NOT NULL;
CREATE INDEX offer_ai_pending ON offer_ai_attempt(reserved_at) WHERE state IN ('RESERVED','SENDING');
