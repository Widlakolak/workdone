ALTER TABLE email_alert_message
    ADD COLUMN provider_namespace TEXT CHECK (provider_namespace ~ '^[a-z0-9_]+$'),
    ADD COLUMN no_leads_format TEXT CHECK (no_leads_format IS NULL OR
        (outcome = 'NO_LEADS' AND no_leads_format ~ '^[A-Z_]+$'));

CREATE VIEW gmail_import_stats AS
SELECT provider_namespace, parser_version, outcome, no_leads_format,
       count(*) AS messages, sum(lead_count) AS lead_occurrences,
       sum(inserted_count) AS inserted, sum(duplicate_count) AS duplicates,
       sum(existing_offer_count) AS existing_offers, sum(conflict_count) AS conflicts,
       sum(identity_conflict_count) AS identity_conflicts, sum(title_change_count) AS title_changes,
       sum(company_conflict_count) AS company_conflicts, sum(location_conflict_count) AS location_conflicts,
       sum(internal_conflict_count) AS internal_conflicts
FROM email_alert_message
GROUP BY provider_namespace, parser_version, outcome, no_leads_format;
