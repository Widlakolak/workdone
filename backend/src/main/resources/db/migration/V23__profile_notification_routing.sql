SET LOCAL lock_timeout = '5s';

-- V22 jobs have no destination snapshot. Keep their membership and recovery state.
ALTER TABLE notification_outbox
    ADD COLUMN configuration_revision integer REFERENCES configuration_revision(revision),
    ADD COLUMN configuration_activation_version bigint CHECK (configuration_activation_version > 0),
    ADD COLUMN search_profile_id uuid,
    ADD COLUMN search_profile_revision integer,
    ADD COLUMN delivery_target text CHECK (delivery_target IN ('GLOBAL_INSTANT','GLOBAL_DIGEST','PROFILE_CHANNEL')),
    ADD COLUMN discord_channel_id text CHECK (discord_channel_id ~ '^[1-9][0-9]{0,19}$'),
    ADD COLUMN destination_sha256 text CHECK (destination_sha256 ~ '^[0-9a-f]{64}$'),
    ADD COLUMN cycle_date date,
    ADD FOREIGN KEY (configuration_revision, search_profile_id)
        REFERENCES configuration_search_profile(configuration_revision, search_profile_id),
    ADD FOREIGN KEY (search_profile_id, search_profile_revision)
        REFERENCES search_profile_revision(search_profile_id, revision),
    ADD CHECK ((configuration_revision IS NULL) = (configuration_activation_version IS NULL)),
    ADD CHECK ((search_profile_id IS NULL) = (search_profile_revision IS NULL)),
    ADD CHECK (delivery_target IS NULL OR configuration_revision IS NOT NULL),
    ADD CHECK ((delivery_target IS NULL) = (destination_sha256 IS NULL)),
    ADD CHECK (delivery_target IS DISTINCT FROM 'PROFILE_CHANNEL' OR
        (search_profile_id IS NOT NULL AND configuration_revision IS NOT NULL AND discord_channel_id IS NOT NULL)),
    ADD CHECK (cycle_date IS NULL OR (route='DIGEST' AND delivery_target='PROFILE_CHANNEL'));

CREATE TABLE notification_digest_cycle (
    search_profile_id uuid NOT NULL,
    cycle_date date NOT NULL,
    due_at timestamptz NOT NULL,
    configuration_revision integer NOT NULL,
    configuration_activation_version bigint NOT NULL CHECK (configuration_activation_version > 0),
    PRIMARY KEY (search_profile_id, cycle_date),
    FOREIGN KEY (configuration_revision, search_profile_id)
        REFERENCES configuration_search_profile(configuration_revision, search_profile_id)
);

CREATE TABLE notification_instant_quota (
    search_profile_id uuid NOT NULL REFERENCES search_profile(id),
    local_date date NOT NULL,
    reserved integer NOT NULL CHECK (reserved BETWEEN 1 AND 20),
    PRIMARY KEY (search_profile_id, local_date)
);

ALTER TABLE notification_outbox
    ADD FOREIGN KEY (search_profile_id, cycle_date) REFERENCES notification_digest_cycle(search_profile_id, cycle_date);
