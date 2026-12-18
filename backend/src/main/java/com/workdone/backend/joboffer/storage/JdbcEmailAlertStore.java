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

    public record ProcessingResult(Outcome outcome, int leadCount, int insertedCount, int duplicateCount,
                                   int existingOfferCount, int conflictCount) {}

    public record Completion(boolean newlyProcessed, ProcessingResult result) {}

    public Optional<ProcessingResult> findProcessed(MessageKey key) {
        return jdbc.query("""
                SELECT outcome, lead_count, inserted_count, duplicate_count, existing_offer_count, conflict_count
                FROM email_alert_message WHERE mailbox_key=? AND message_id_sha256=? AND parser_version=?
                """, (rs, row) -> new ProcessingResult(Outcome.valueOf(rs.getString(1)), rs.getInt(2), rs.getInt(3),
                rs.getInt(4), rs.getInt(5), rs.getInt(6)), key.mailboxKey(), key.messageIdSha256(), key.parserVersion())
                .stream().findFirst();
    }

    @Transactional
    public Completion complete(MessageKey key, CompletedAlert alert) {
        offers.lockIdentity();
        var prior = findProcessed(key);
        if (prior.isPresent()) return new Completion(false, prior.get());

        int inserted = 0, duplicates = 0, existingOffers = 0, conflicts = 0;
        for (var lead : alert.leads()) {
            switch (storeLead(alert.providerNamespace(), lead)) {
                case INSERTED -> inserted++;
                case DUPLICATE -> duplicates++;
                case EXISTING_OFFER -> existingOffers++;
                case CONFLICT -> conflicts++;
            }
        }
        jdbc.update("""
                INSERT INTO email_alert_message (mailbox_key, message_id_sha256, parser_version, outcome,
                    lead_count, inserted_count, duplicate_count, existing_offer_count, conflict_count)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, key.mailboxKey(), key.messageIdSha256(), key.parserVersion(), alert.outcome().name(),
                alert.leads().size(), inserted, duplicates, existingOffers, conflicts);
        return new Completion(true, new ProcessingResult(alert.outcome(), alert.leads().size(), inserted,
                duplicates, existingOffers, conflicts));
    }

    private LeadResult storeLead(String providerNamespace, Lead lead) {
        var identity = Objects.requireNonNull(OfferIdentity.of(lead.sourceUrl(), providerNamespace, lead.externalId()));
        var offerMatch = offers.inspectIdentity(identity);
        if (offerMatch == JdbcOfferStore.IdentityMatch.CONFLICT) return LeadResult.CONFLICT;

        var known = jdbc.query("""
                SELECT provider_namespace, external_id, canonical_url, title, company, location FROM email_alert_lead
                WHERE (provider_namespace=? AND external_id=?) OR canonical_url=?
                """, (rs, row) -> new StoredLead(new OfferIdentity(rs.getString(3), rs.getString(1), rs.getString(2)),
                rs.getString(4), rs.getString(5), rs.getString(6)), identity.namespace(), identity.externalId(),
                identity.canonicalUrl());
        if (known.size() > 1 || !known.isEmpty() && !known.getFirst().matches(identity, lead)) {
            return LeadResult.CONFLICT;
        }
        if (offerMatch == JdbcOfferStore.IdentityMatch.EXISTING) return LeadResult.EXISTING_OFFER;
        if (!known.isEmpty()) return LeadResult.DUPLICATE;

        jdbc.update("""
                INSERT INTO email_alert_lead (provider_namespace, external_id, canonical_url, title, company, location)
                VALUES (?, ?, ?, ?, ?, ?)
                """, identity.namespace(), identity.externalId(), identity.canonicalUrl(), lead.title(), lead.company(),
                lead.location());
        return LeadResult.INSERTED;
    }

    private enum LeadResult { INSERTED, DUPLICATE, EXISTING_OFFER, CONFLICT }

    private record StoredLead(OfferIdentity identity, String title, String company, String location) {
        boolean matches(OfferIdentity incomingIdentity, Lead lead) {
            return identity.equals(incomingIdentity) && title.equals(lead.title())
                    && compatible(company, lead.company()) && compatible(location, lead.location());
        }

        private static boolean compatible(String previous, String incoming) {
            return previous == null || incoming == null || previous.equals(incoming);
        }
    }
}
