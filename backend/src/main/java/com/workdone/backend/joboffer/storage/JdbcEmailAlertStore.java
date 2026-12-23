package com.workdone.backend.joboffer.storage;

import com.workdone.backend.joboffer.ingestion.email.EmailAlertParser.CompletedAlert;
import com.workdone.backend.joboffer.ingestion.email.EmailAlertParser.Lead;
import com.workdone.backend.joboffer.ingestion.email.EmailAlertParser.Outcome;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Optional;

@Repository
@Profile("!test")
public class JdbcEmailAlertStore {
    private final JdbcTemplate jdbc;
    private final JdbcOfferStore offers;

    public JdbcEmailAlertStore(JdbcTemplate jdbc, JdbcOfferStore offers) {
        this.jdbc = jdbc;
        this.offers = offers;
    }

    public record MessageKey(String mailboxKey, String messageIdSha256, int parserVersion) {
        public MessageKey {
            if (mailboxKey == null || !mailboxKey.matches("[A-Za-z0-9_-]{1,64}")
                    || messageIdSha256 == null || !messageIdSha256.matches("[0-9a-f]{64}") || parserVersion < 1) {
                throw new IllegalArgumentException("Invalid email alert message key");
            }
        }

        /** The mailbox key is a stable configured alias, independent of email address and credentials. */
        public static MessageKey forGmail(String mailboxKey, String gmailId, int parserVersion) {
            return forGmail(mailboxKey, gmailId, parserVersion, "");
        }

        public static MessageKey forGmail(String mailboxKey, String gmailId, int parserVersion, String providerNamespace) {
            if (gmailId == null || !gmailId.matches("[A-Za-z0-9_-]{1,256}")) {
                throw new IllegalArgumentException("Invalid Gmail message ID");
            }
            // V25 shares version numbers across providers. Preserve existing hashes, including NFJ v2.
            String hashInput = "linkedin".equals(providerNamespace) && parserVersion >= 2
                    ? "linkedin:" + gmailId : gmailId;
            try {
                var hash = MessageDigest.getInstance("SHA-256").digest(hashInput.getBytes(StandardCharsets.UTF_8));
                return new MessageKey(mailboxKey, HexFormat.of().formatHex(hash), parserVersion);
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException("SHA-256 unavailable", e);
            }
        }
    }

    public record ConflictCounts(int identity, int title, int company, int location, int internal) {
        public static final ConflictCounts NONE = new ConflictCounts(0, 0, 0, 0, 0);

        public ConflictCounts plus(ConflictCounts other) {
            return new ConflictCounts(identity + other.identity, title + other.title, company + other.company,
                    location + other.location, internal + other.internal);
        }
    }

    public record ProcessingResult(Outcome outcome, int leadCount, int insertedCount, int duplicateCount,
                                   int existingOfferCount, int conflictCount, ConflictCounts reasons) {
        public ProcessingResult(Outcome outcome, int leadCount, int insertedCount, int duplicateCount,
                                int existingOfferCount, int conflictCount) {
            this(outcome, leadCount, insertedCount, duplicateCount, existingOfferCount, conflictCount, ConflictCounts.NONE);
        }
    }

    public record Completion(boolean newlyProcessed, ProcessingResult result) {}

    public Optional<ProcessingResult> findProcessed(MessageKey key) {
        return jdbc.query("""
                SELECT outcome, lead_count, inserted_count, duplicate_count, existing_offer_count, conflict_count,
                       identity_conflict_count, title_change_count, company_conflict_count, location_conflict_count,
                       internal_conflict_count
                FROM email_alert_message WHERE mailbox_key=? AND message_id_sha256=? AND parser_version=?
                """, (rs, row) -> new ProcessingResult(Outcome.valueOf(rs.getString(1)), rs.getInt(2), rs.getInt(3),
                rs.getInt(4), rs.getInt(5), rs.getInt(6), new ConflictCounts(rs.getInt(7), rs.getInt(8),
                rs.getInt(9), rs.getInt(10), rs.getInt(11))), key.mailboxKey(), key.messageIdSha256(), key.parserVersion())
                .stream().findFirst();
    }

    @Transactional
    public Completion complete(MessageKey key, CompletedAlert alert) {
        offers.lockIdentity();
        var prior = findProcessed(key);
        if (prior.isPresent()) return new Completion(false, prior.get());

        var observedAt = jdbc.queryForObject("SELECT statement_timestamp()", OffsetDateTime.class);
        int inserted = 0, duplicates = 0, existingOffers = 0, conflicts = 0;
        var reasons = new ConflictCounts(0, 0, 0, 0, alert.internalConflicts());
        for (var lead : alert.leads()) {
            var result = storeLead(key, alert.providerNamespace(), lead, observedAt);
            reasons = reasons.plus(result.reasons());
            switch (result.outcome()) {
                case INSERTED -> inserted++;
                case DUPLICATE -> duplicates++;
                case EXISTING_OFFER -> existingOffers++;
                case CONFLICT -> conflicts++;
            }
        }
        jdbc.update("""
                INSERT INTO email_alert_message (mailbox_key, message_id_sha256, parser_version, outcome,
                    lead_count, inserted_count, duplicate_count, existing_offer_count, conflict_count, processed_at,
                    identity_conflict_count, title_change_count, company_conflict_count, location_conflict_count,
                    internal_conflict_count, provider_namespace, no_leads_format)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, key.mailboxKey(), key.messageIdSha256(), key.parserVersion(), alert.outcome().name(),
                alert.leads().size(), inserted, duplicates, existingOffers, conflicts, observedAt,
                reasons.identity(), reasons.title(), reasons.company(), reasons.location(), reasons.internal(),
                alert.providerNamespace(), alert.noLeadsFormat() == null ? null : alert.noLeadsFormat().name());
        if (alert.receivedAt() != null) {
            jdbc.update("""
                    UPDATE email_alert_message SET received_at=?
                    WHERE mailbox_key=? AND message_id_sha256=? AND parser_version=?
                    """, alert.receivedAt().atOffset(java.time.ZoneOffset.UTC), key.mailboxKey(),
                    key.messageIdSha256(), key.parserVersion());
        }
        return new Completion(true, new ProcessingResult(alert.outcome(), alert.leads().size(), inserted,
                duplicates, existingOffers, conflicts, reasons));
    }

    private LeadResult storeLead(MessageKey key, String providerNamespace, Lead lead, OffsetDateTime observedAt) {
        var identity = Objects.requireNonNull(OfferIdentity.of(lead.sourceUrl(), providerNamespace, lead.externalId()));
        var offerMatch = offers.inspectIdentity(identity);
        if (offerMatch == JdbcOfferStore.IdentityMatch.CONFLICT) return LeadResult.COLLISION;

        var known = jdbc.query("""
                SELECT provider_namespace, external_id, canonical_url, title, company, location FROM email_alert_lead
                WHERE (provider_namespace=? AND external_id=?) OR canonical_url=?
                """, (rs, row) -> new StoredLead(new OfferIdentity(rs.getString(3), rs.getString(1), rs.getString(2)),
                rs.getString(4), rs.getString(5), rs.getString(6)), identity.namespace(), identity.externalId(),
                identity.canonicalUrl());
        if (known.size() > 1 || !known.isEmpty() && !known.getFirst().identity().equals(identity)) {
            return LeadResult.COLLISION;
        }
        boolean existingOffer = offerMatch == JdbcOfferStore.IdentityMatch.EXISTING;
        LeadResult result;
        if (known.isEmpty()) {
            if (existingOffer) return LeadResult.EXISTING_OFFER;
            jdbc.update("""
                    INSERT INTO email_alert_lead (provider_namespace, external_id, canonical_url, title, company,
                        location, first_observed_at, last_observed_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    """, identity.namespace(), identity.externalId(), identity.canonicalUrl(), lead.title(),
                    lead.company(), lead.location(), observedAt, observedAt);
            result = LeadResult.INSERTED;
        } else {
            jdbc.update("""
                    UPDATE email_alert_lead SET company=COALESCE(company, ?), location=COALESCE(location, ?),
                        first_observed_at=COALESCE(first_observed_at, ?), last_observed_at=GREATEST(last_observed_at, ?)
                    WHERE provider_namespace=? AND external_id=?
                    """, lead.company(), lead.location(), observedAt, observedAt, identity.namespace(), identity.externalId());
            var reasons = known.getFirst().conflicts(lead);
            result = reasons.equals(ConflictCounts.NONE)
                    ? (existingOffer ? LeadResult.EXISTING_OFFER : LeadResult.DUPLICATE)
                    : new LeadResult(LeadOutcome.CONFLICT, reasons);
        }
        jdbc.update("""
                INSERT INTO email_alert_observation (mailbox_key, message_id_sha256, parser_version, provider_namespace, external_id)
                VALUES (?, ?, ?, ?, ?)
                """, key.mailboxKey(), key.messageIdSha256(), key.parserVersion(), identity.namespace(), identity.externalId());
        return result;
    }

    private enum LeadOutcome { INSERTED, DUPLICATE, EXISTING_OFFER, CONFLICT }

    private record LeadResult(LeadOutcome outcome, ConflictCounts reasons) {
        static final LeadResult INSERTED = new LeadResult(LeadOutcome.INSERTED, ConflictCounts.NONE);
        static final LeadResult DUPLICATE = new LeadResult(LeadOutcome.DUPLICATE, ConflictCounts.NONE);
        static final LeadResult EXISTING_OFFER = new LeadResult(LeadOutcome.EXISTING_OFFER, ConflictCounts.NONE);
        static final LeadResult COLLISION = new LeadResult(LeadOutcome.CONFLICT, new ConflictCounts(1, 0, 0, 0, 0));
    }

    private record StoredLead(OfferIdentity identity, String title, String company, String location) {
        ConflictCounts conflicts(Lead lead) {
            return new ConflictCounts(0, title.equals(lead.title()) ? 0 : 1,
                    conflict(company, lead.company()), conflict(location, lead.location()), 0);
        }

        private static int conflict(String previous, String incoming) {
            return previous != null && incoming != null && !previous.equals(incoming) ? 1 : 0;
        }
    }
}
