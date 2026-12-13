SET LOCAL lock_timeout = '5s';

-- Only new observations from a V22 writer can enter the outbox. No backfill,
-- including unprocessed offers and previously eligible NOT_SENT rows.
ALTER TABLE offer_lifecycle ADD COLUMN outbox_eligible boolean NOT NULL DEFAULT false;

CREATE TABLE notification_outbox (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    route text NOT NULL CHECK (route IN ('INSTANT','PENDING','DIGEST','LEGACY_FALLBACK')),
    state text NOT NULL DEFAULT 'QUEUED' CHECK (state IN
        ('QUEUED','CLAIMED','SENDING','RETRY_WAIT','SENT','UNKNOWN','DEAD_LETTER','CANCELLED')),
    nonce uuid NOT NULL UNIQUE DEFAULT gen_random_uuid(),
    created_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    due_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    lease_token uuid,
    lease_until timestamptz,
    send_token uuid,
    payload_sha256 text CHECK (payload_sha256 ~ '^[0-9a-f]{64}$'),
    retry_unknown boolean NOT NULL DEFAULT false,
    attempts integer NOT NULL DEFAULT 0 CHECK (attempts BETWEEN 0 AND 4),
    generation integer NOT NULL DEFAULT 0 CHECK (generation >= 0),
    transport text CHECK (transport IN ('BOT','WEBHOOK')),
    last_error text,
    message_id text CHECK (message_id ~ '^[1-9][0-9]{0,19}$'),
    sent_at timestamptz,
    CHECK ((state IN ('CLAIMED','SENDING')) = (lease_token IS NOT NULL)),
    CHECK ((lease_until IS NULL) = (lease_token IS NULL)),
    CHECK ((state = 'SENT') = (message_id IS NOT NULL)),
    CHECK ((state = 'SENT') = (sent_at IS NOT NULL))
);
CREATE INDEX notification_due ON notification_outbox(due_at, id) WHERE state IN ('QUEUED','RETRY_WAIT');
CREATE INDEX notification_digest_order ON notification_outbox(id) WHERE route='DIGEST' AND state IN ('QUEUED','RETRY_WAIT');
-- A single in-flight HTTP request across instances, including during restart.
CREATE UNIQUE INDEX notification_active ON notification_outbox ((true)) WHERE state IN ('CLAIMED','SENDING');
CREATE INDEX notification_unresolved ON notification_outbox(id) WHERE state IN ('UNKNOWN','DEAD_LETTER');

CREATE TABLE notification_item (
    offer_id uuid PRIMARY KEY REFERENCES offer_lifecycle(offer_id),
    revision_id bigint NOT NULL,
    assessment_id bigint,
    candidate_activation bigint,
    url_hash text NOT NULL,
    notification_id bigint NOT NULL REFERENCES notification_outbox(id),
    position smallint NOT NULL CHECK (position BETWEEN 0 AND 19),
    cancelled boolean NOT NULL DEFAULT false,
    UNIQUE (notification_id, position),
    FOREIGN KEY (offer_id,revision_id) REFERENCES offer_content_revision(offer_id,id),
    FOREIGN KEY (offer_id,assessment_id) REFERENCES offer_assessment_batch(offer_id,id)
);

CREATE TABLE notification_control (
    singleton boolean PRIMARY KEY DEFAULT true CHECK (singleton),
    cooldown_until timestamptz
);
INSERT INTO notification_control DEFAULT VALUES;

CREATE TABLE notification_recovery (
    notification_id bigint NOT NULL REFERENCES notification_outbox(id),
    generation integer NOT NULL,
    recorded_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    actor text NOT NULL,
    previous_state text NOT NULL CHECK (previous_state IN ('UNKNOWN','DEAD_LETTER')),
    previous_error text,
    attempts integer NOT NULL,
    action text NOT NULL CHECK (action IN ('RETRY','CANCEL','CONFIRM_SENT')),
    duplicate_risk_acknowledged boolean NOT NULL,
    message_id text,
    CHECK (action <> 'RETRY' OR previous_state <> 'UNKNOWN' OR duplicate_risk_acknowledged),
    PRIMARY KEY (notification_id, generation)
);
CREATE TRIGGER notification_recovery_append_only
    BEFORE UPDATE OR DELETE OR TRUNCATE ON notification_recovery
    FOR EACH STATEMENT EXECUTE FUNCTION reject_persistence_history_change();

-- Fence the V21 reserve-before-HTTP update even if an old process is started
-- accidentally. Already running HTTP requests must be drained before migration.
CREATE FUNCTION require_notification_sender() RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS (
        SELECT FROM notification_item i JOIN notification_outbox n ON n.id=i.notification_id
        WHERE i.offer_id=OLD.offer_id AND NOT i.cancelled AND n.state='SENDING'
    ) THEN
        RAISE EXCEPTION 'Notification attempt requires a sending outbox entry' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER require_notification_sender
    BEFORE UPDATE OF notification_attempted_at ON offer_lifecycle
    FOR EACH ROW WHEN (OLD.notifications_allowed AND OLD.user_decision='NONE'
        AND NEW.notification_attempted_at IS NOT NULL)
    EXECUTE FUNCTION require_notification_sender();
