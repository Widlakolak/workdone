CREATE TABLE discord_offer_interaction (
    interaction_id text PRIMARY KEY CHECK (interaction_id ~ '^[1-9][0-9]{0,19}$'),
    expires_at timestamptz NOT NULL DEFAULT (statement_timestamp() + INTERVAL '15 minutes')
);
CREATE INDEX discord_offer_interaction_expiry ON discord_offer_interaction(expires_at);
