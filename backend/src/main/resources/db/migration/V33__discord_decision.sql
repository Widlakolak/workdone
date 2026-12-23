CREATE TABLE discord_offer_decision (
    offer_id uuid NOT NULL,
    revision_id bigint NOT NULL,
    assessment_id bigint,
    decision text NOT NULL CHECK (decision IN ('APPLIED','REJECTED')),
    decided_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    PRIMARY KEY (offer_id,revision_id),
    FOREIGN KEY (offer_id,revision_id) REFERENCES offer_content_revision(offer_id,id),
    FOREIGN KEY (offer_id,revision_id,assessment_id) REFERENCES offer_assessment_batch(offer_id,offer_revision_id,id)
);
