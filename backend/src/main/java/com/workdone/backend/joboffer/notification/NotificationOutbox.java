package com.workdone.backend.joboffer.notification;

import com.workdone.backend.common.model.Opportunity;
import com.workdone.backend.configuration.SearchProfile;
import com.workdone.backend.joboffer.notification.DiscordDestination.Target;
import com.workdone.backend.joboffer.notification.DiscordDelivery.Message;
import com.workdone.backend.joboffer.notification.DiscordDelivery.Outcome;
import com.workdone.backend.joboffer.storage.OfferStore;
import com.workdone.backend.joboffer.storage.GmailNotifications;
import org.springframework.beans.factory.annotation.Autowired;
import com.workdone.backend.joboffer.storage.OfferStore.NotificationCandidate;
import com.workdone.backend.joboffer.storage.OfferStore.NotificationRoute;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.UUID;

import static com.workdone.backend.joboffer.notification.DiscordDelivery.HTTP_BUDGET_SECONDS;
import static com.workdone.backend.joboffer.notification.DiscordDelivery.State.*;

@Repository
@RequiredArgsConstructor
class NotificationOutbox {
    record Lease(long id, UUID token, UUID nonce, NotificationRoute route, int attempts, String transport,
                 int generation, String payloadHash, boolean retryUnknown, Target target, SearchProfile.Key profile) {}

    private final JdbcTemplate db;
    private final OfferStore offers;
    private final DiscordDelivery discord;
    private final Clock clock;
    @Autowired(required = false)
    private GmailNotifications gmail;

    @Transactional
    public Lease claim() {
        // Serialize only the short reservation step. The partial unique index also
        // protects against concurrent senders while the connection is released.
        var ready = db.query("""
                SELECT cooldown_until IS NULL OR cooldown_until <= clock_timestamp()
                FROM notification_control FOR UPDATE SKIP LOCKED
                """, (rs, row) -> rs.getBoolean(1));
        if (ready.isEmpty()) return null;
        db.update("""
                UPDATE notification_outbox SET lease_token=NULL, lease_until=NULL,
                    state=CASE state WHEN 'SENDING' THEN 'UNKNOWN' ELSE 'QUEUED' END,
                    last_error=CASE state WHEN 'SENDING' THEN 'SEND_EXPIRED' ELSE 'CLAIM_EXPIRED' END
                WHERE state IN ('CLAIMED','SENDING') AND lease_until <= clock_timestamp()
                """);
        if (!ready.getFirst()) return null;
        return db.query("""
                WITH next AS (
                    SELECT id FROM notification_outbox candidate
                    WHERE state IN ('QUEUED','RETRY_WAIT') AND due_at <= statement_timestamp()
                        AND NOT EXISTS (SELECT FROM notification_outbox WHERE state IN ('CLAIMED','SENDING'))
                        AND (candidate.route <> 'DIGEST' OR NOT EXISTS (
                            SELECT FROM notification_outbox earlier WHERE earlier.route='DIGEST'
                                AND earlier.state IN ('QUEUED','RETRY_WAIT') AND earlier.id<candidate.id
                                AND CASE WHEN candidate.delivery_target='PROFILE_CHANNEL'
                                    THEN earlier.delivery_target='PROFILE_CHANNEL' AND earlier.search_profile_id=candidate.search_profile_id
                                    ELSE earlier.delivery_target IS DISTINCT FROM 'PROFILE_CHANNEL'
                                END
                        ))
                    ORDER BY due_at,id LIMIT 1 FOR UPDATE SKIP LOCKED
                )
                UPDATE notification_outbox n SET state='CLAIMED', lease_token=gen_random_uuid(),
                    lease_until=clock_timestamp()+interval '60 seconds'
                FROM next WHERE n.id=next.id RETURNING n.*,
                    (SELECT profile_key FROM search_profile WHERE id=n.search_profile_id) AS profile_key
                """, (rs, row) -> {
            var kind = rs.getString("delivery_target");
            var target = kind == null ? null : new Target(DiscordDestination.Kind.valueOf(kind),
                    rs.getString("discord_channel_id"), rs.getString("destination_sha256"));
            var profile = rs.getString("profile_key");
            return new Lease(rs.getLong("id"), rs.getObject("lease_token", UUID.class),
                    rs.getObject("nonce", UUID.class), NotificationRoute.valueOf(rs.getString("route")),
                    rs.getInt("attempts"), rs.getString("transport"), rs.getInt("generation"),
                    rs.getString("payload_sha256"), rs.getBoolean("retry_unknown"), target,
                    profile == null ? null : SearchProfile.Key.valueOf(profile));
        }).stream().findFirst().orElse(null);
    }

    @Transactional
    public Message begin(Lease lease) {
        var locked = db.queryForList("""
                SELECT id FROM notification_outbox WHERE id=? AND lease_token=? AND state='CLAIMED'
                    AND lease_until>clock_timestamp() FOR UPDATE
                """, Long.class, lease.id(), lease.token());
        if (locked.isEmpty()) return null;
        boolean lead = db.queryForObject("SELECT EXISTS (SELECT FROM gmail_notification WHERE notification_id=?)",
                Boolean.class, lease.id());
        String content = lead && gmail != null ? gmail.current(lease.id()) : null;
        var valid = lead ? java.util.List.<NotificationCandidate>of() : offers.lockForDelivery(lease.id(), lease.route()).stream().filter(this::current).toList();
        boolean ineligible = valid.isEmpty() && content == null;
        if (ineligible || !discord.enabled(lease.route(), lease.target())) {
            stopBeforeHttp(lease, ineligible ? "INELIGIBLE" : "ROUTE_DISABLED", "CANCELLED");
            return null;
        }
        if (!discord.matches(lease.route(), lease.target())) {
            stopBeforeHttp(lease, "DESTINATION_CHANGED", "DEAD_LETTER");
            return null;
        }
        var message = discord.render(lease.route(), lease.nonce(), valid, lease.target(), lease.profile(), false, content);
        if (message.payload().get("content").toString().length() > 2000) {
            stopBeforeHttp(lease, "PAYLOAD_TOO_LONG", "DEAD_LETTER");
            return null;
        }
        if (lease.transport() != null && !message.transport().name().equals(lease.transport())) {
            stopBeforeHttp(lease, "TRANSPORT_CHANGED", "DEAD_LETTER");
            return null;
        }
        var included = valid.stream().map(item -> UUID.fromString(item.offer().id())).toList();
        String payloadHash = discord.fingerprint(message, valid);
        UUID nonce = lease.nonce();
        if (lease.payloadHash() != null && !payloadHash.equals(lease.payloadHash()) && !lead && lease.route() != NotificationRoute.DIGEST) {
            // Preserve a previously fingerprinted payload when retrying across the button-format upgrade.
            var legacy = discord.render(lease.route(), nonce, valid, lease.target(), lease.profile(), true);
            if (lease.payloadHash().equals(discord.fingerprint(legacy, valid))) {
                message = legacy;
                payloadHash = lease.payloadHash();
            }
        }
        if (!payloadHash.equals(lease.payloadHash())) {
            // V22 jobs have no pinned destination outside their original payload fingerprint.
            if (lease.retryUnknown() || lease.target() == null && lease.payloadHash() != null) {
                stopBeforeHttp(lease, "PAYLOAD_CHANGED", "DEAD_LETTER");
                return null;
            }
            if (lease.payloadHash() != null) {
                nonce = UUID.randomUUID();
                message = discord.render(lease.route(), nonce, valid, lease.target(), lease.profile(), false, content);
                payloadHash = discord.fingerprint(message, valid);
            }
        }
        int started = db.update("""
                UPDATE notification_outbox SET state='SENDING', lease_until=clock_timestamp()+interval '60 seconds',
                    attempts=attempts+1, transport=?, send_token=lease_token, nonce=?, payload_sha256=?
                WHERE id=? AND lease_token=? AND generation=? AND lease_until>clock_timestamp()
                """, message.transport().name(), nonce, payloadHash, lease.id(), lease.token(), lease.generation());
        if (started == 0) return null;
        // Keep the original membership if an unresolved message can no longer be replayed.
        var members = db.queryForList("SELECT offer_id FROM notification_item WHERE notification_id=? AND NOT cancelled",
                UUID.class, lease.id());
        for (var member : members) {
            if (!included.contains(member)) db.update("UPDATE notification_item SET cancelled=true WHERE offer_id=?", member);
        }
        db.update("""
                UPDATE offer_lifecycle l SET notification_state='UNKNOWN', notification_attempted_at=statement_timestamp()
                FROM notification_item i WHERE i.offer_id=l.offer_id AND i.notification_id=? AND NOT i.cancelled
                """, lease.id());
        return message;
    }

    private void stopBeforeHttp(Lease lease, String error, String state) {
        db.update("""
                UPDATE notification_outbox SET state=?, lease_token=NULL, lease_until=NULL, last_error=?
                WHERE id=? AND lease_token=? AND lease_until>clock_timestamp()
                """, lease.retryUnknown() ? "UNKNOWN" : state, error, lease.id(), lease.token());
    }

    public boolean canSend(Lease lease) {
        return Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS (SELECT FROM notification_outbox n CROSS JOIN notification_control c
                    WHERE n.id=? AND n.generation=? AND n.lease_token=? AND n.state='SENDING'
                        AND n.lease_until>clock_timestamp()+? * interval '1 second'
                        AND (c.cooldown_until IS NULL OR c.cooldown_until<=clock_timestamp()))
                """, Boolean.class, lease.id(), lease.generation(), lease.token(), HTTP_BUDGET_SECONDS));
    }

    private boolean current(NotificationCandidate item) {
        var metadata = item.offer().sourceMetadata();
        if (metadata == null) return true;
        var now = clock.instant();
        var opportunity = metadata.opportunity();
        if (opportunity != null && (opportunity.restrictsNotification(now)
                || opportunity.availabilityAt(now) == Opportunity.Availability.UNAVAILABLE)) return false;
        if (metadata.employerPosting() != null && Boolean.FALSE.equals(metadata.employerPosting().publiclyListed())) return false;
        var listing = metadata.listing();
        try {
            return listing == null || listing.validUntil() == null || Instant.parse(listing.validUntil()).isAfter(now);
        } catch (DateTimeParseException invalid) {
            return false;
        }
    }

    @Transactional
    public void settle(Lease lease, Outcome outcome) {
        var state = outcome.state();
        if (state == RETRY_WAIT && lease.attempts() + 1 >= 4) state = DEAD_LETTER;
        long delay = Math.max(outcome.cooldownSeconds(), 5L << lease.attempts());
        // A 429 remains authoritative for the shared cooldown even after operator recovery.
        if (outcome.cooldownSeconds() > 0) {
            db.update("""
                    UPDATE notification_control SET cooldown_until=greatest(cooldown_until,
                        clock_timestamp()+? * interval '1 second')
                    """, outcome.cooldownSeconds());
        }
        if (lease.retryUnknown() && state == DEAD_LETTER) state = UNKNOWN;
        int changed = db.update("""
                UPDATE notification_outbox SET state=?, lease_token=NULL, lease_until=NULL, send_token=NULL,
                    message_id=?, last_error=?, sent_at=CASE WHEN ? THEN statement_timestamp() END,
                    due_at=statement_timestamp()+? * interval '1 second'
                WHERE id=? AND generation=? AND send_token=?
                    AND (state='SENDING' OR (state='UNKNOWN' AND last_error='SEND_EXPIRED'))
                """, state.name(), outcome.messageId(), outcome.error(), state == SENT, delay,
                lease.id(), lease.generation(), lease.token());
        if (changed == 0) return;
        if (state == SENT) markDelivered(db, lease.id());
    }

    static void markDelivered(JdbcTemplate db, long id) {
        db.update("""
                UPDATE offer_lifecycle l SET notification_state='DELIVERED', delivered_at=statement_timestamp()
                FROM notification_item i WHERE i.offer_id=l.offer_id AND i.notification_id=? AND NOT i.cancelled
                """, id);
    }
}
