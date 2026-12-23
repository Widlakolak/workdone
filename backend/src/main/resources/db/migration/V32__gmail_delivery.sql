SET LOCAL lock_timeout = '5s';

ALTER TABLE email_alert_message ADD COLUMN received_at timestamptz;
CREATE INDEX email_alert_recent ON email_alert_message(received_at DESC) WHERE received_at IS NOT NULL;

CREATE TABLE gmail_notification (
    provider_namespace text NOT NULL,
    external_id text NOT NULL,
    notification_id bigint NOT NULL UNIQUE REFERENCES notification_outbox(id),
    received_at timestamptz NOT NULL,
    content text NOT NULL CHECK (length(content) BETWEEN 1 AND 2000),
    PRIMARY KEY (provider_namespace, external_id),
    FOREIGN KEY (provider_namespace, external_id) REFERENCES email_alert_lead
);
