package com.workdone.backend.joboffer.notification;

import com.workdone.backend.common.model.Opportunity;
import com.workdone.backend.joboffer.notification.DiscordDelivery.Message;
import com.workdone.backend.joboffer.notification.DiscordDelivery.Outcome;
import com.workdone.backend.joboffer.storage.OfferStore;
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

import static com.workdone.backend.joboffer.notification.DiscordDelivery.State.*;

@Repository
@RequiredArgsConstructor
class NotificationOutbox {
    record Lease(long id, UUID token, UUID nonce, NotificationRoute route, int attempts, String transport) {}

    private final JdbcTemplate db;
    private final OfferStore offers;
    private final DiscordDelivery discord;
    private final Clock clock;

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
                        ))
                    ORDER BY due_at,id LIMIT 1 FOR UPDATE SKIP LOCKED
                )
                UPDATE notification_outbox n SET state='CLAIMED', lease_token=gen_random_uuid(),
                    lease_until=clock_timestamp()+interval '60 seconds'
                FROM next WHERE n.id=next.id RETURNING n.*
                """, (rs, row) -> new Lease(rs.getLong("id"), rs.getObject("lease_token", UUID.class),
                rs.getObject("nonce", UUID.class), NotificationRoute.valueOf(rs.getString("route")),
                rs.getInt("attempts"), rs.getString("transport"))).stream().findFirst().orElse(null);
    }

    @Transactional
    public Message begin(Lease lease) {
        var locked = db.queryForList("""
                SELECT id FROM notification_outbox WHERE id=? AND lease_token=? AND state='CLAIMED'
                    AND lease_until>clock_timestamp() FOR UPDATE
                """, Long.class, lease.id(), lease.token());
        if (locked.isEmpty()) return null;
        var valid = offers.lockForDelivery(lease.id(), lease.route()).stream().filter(this::current).toList();
        if (valid.isEmpty() || !discord.enabled(lease.route())) {
            db.update("""
                    UPDATE notification_outbox SET state='CANCELLED', lease_token=NULL, lease_until=NULL, last_error=?
                    WHERE id=?
                    """, valid.isEmpty() ? "INELIGIBLE" : "ROUTE_DISABLED", lease.id());
            return null;
        }
        // Persist exactly which lines participate in this attempt, even if a
        // decision or a new revision arrives during HTTP.
        var included = valid.stream().map(item -> UUID.fromString(item.offer().id())).toList();
        var members = db.queryForList("SELECT offer_id FROM notification_item WHERE notification_id=? AND NOT cancelled",
                UUID.class, lease.id());
        for (var member : members) {
            if (!included.contains(member)) db.update("UPDATE notification_item SET cancelled=true WHERE offer_id=?", member);
        }
        var message = discord.render(lease.route(), lease.nonce(), valid);
        if (lease.transport() != null && !message.transport().name().equals(lease.transport())) {
            db.update("""
                    UPDATE notification_outbox SET state='DEAD_LETTER', lease_token=NULL, lease_until=NULL,
                        last_error='TRANSPORT_CHANGED' WHERE id=?
                    """, lease.id());
            return null;
        }
        int started = db.update("""
                UPDATE notification_outbox SET state='SENDING', lease_until=clock_timestamp()+interval '60 seconds',
                    attempts=attempts+1, transport=?
                WHERE id=? AND lease_token=? AND lease_until>clock_timestamp()
                """, message.transport().name(), lease.id(), lease.token());
        if (started == 0) return null;
        db.update("""
                UPDATE offer_lifecycle l SET notification_state='UNKNOWN', notification_attempted_at=statement_timestamp()
                FROM notification_item i WHERE i.offer_id=l.offer_id AND i.notification_id=? AND NOT i.cancelled
                """, lease.id());
        return message;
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
        if (outcome.cooldownSeconds() > 0) {
            db.queryForObject("SELECT singleton FROM notification_control FOR UPDATE", Boolean.class);
        }
        int changed = db.update("""
                UPDATE notification_outbox SET state=?, lease_token=NULL, lease_until=NULL,
                    message_id=?, last_error=?, sent_at=CASE WHEN ? THEN statement_timestamp() END,
                    due_at=statement_timestamp()+? * interval '1 second'
                WHERE id=? AND lease_token=? AND state='SENDING' AND lease_until>clock_timestamp()
                """, state.name(), outcome.messageId(), outcome.error(), state == SENT, delay, lease.id(), lease.token());
        if (changed == 0) return;
        if (outcome.cooldownSeconds() > 0) {
            db.update("""
                    UPDATE notification_control SET cooldown_until=greatest(cooldown_until,
                        clock_timestamp()+? * interval '1 second')
                    """, outcome.cooldownSeconds());
        }
        if (state == SENT) markDelivered(db, lease.id());
    }

    static void markDelivered(JdbcTemplate db, long id) {
        db.update("""
                UPDATE offer_lifecycle l SET notification_state='DELIVERED', delivered_at=statement_timestamp()
                FROM notification_item i WHERE i.offer_id=l.offer_id AND i.notification_id=? AND NOT i.cancelled
                """, id);
    }
}
