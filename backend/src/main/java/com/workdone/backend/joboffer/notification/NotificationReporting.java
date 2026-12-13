package com.workdone.backend.joboffer.notification;

import com.workdone.backend.configuration.SearchProfile.Key;
import com.workdone.backend.joboffer.storage.OfferStore.NotificationRoute;
import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Service
public class NotificationReporting {
    public enum State { QUEUED, CLAIMED, SENDING, RETRY_WAIT, SENT, UNKNOWN, DEAD_LETTER, CANCELLED }

    public record RouteSummary(NotificationRoute route, Key profile, State state, long messages,
                               long confirmedOffers, Instant lastConfirmedAt) {}

    public record ProfileDigest(Key profile, LocalDate cycleDate, Instant dueAt, int configurationRevision,
                                long configurationActivationVersion, long outboxMessages, Instant finishedAt) {}

    @Schema(name = "NotificationReport")
    public record Report(boolean dispatcherEnabled, Instant cooldownUntil, Map<State, Long> counts,
                         long confirmedOffers, Instant lastConfirmedAt, List<RouteSummary> routes,
                         List<ProfileDigest> latestProfileDigests) {}

    private final JdbcTemplate db;
    private final boolean enabled;
    private final Optional<ProfileDigestScheduler> scheduler;

    NotificationReporting(JdbcTemplate db, Optional<ProfileDigestScheduler> scheduler,
            @Value("${workdone.discord.dispatcher-enabled:false}") boolean enabled) {
        this.db = db;
        this.enabled = enabled;
        this.scheduler = scheduler;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, timeout = 2)
    public Report snapshot() {
        var cooldown = db.queryForObject("""
                SELECT CASE WHEN cooldown_until > transaction_timestamp() THEN cooldown_until END
                FROM notification_control
                """, (rs, row) -> {
            var until = rs.getObject(1, OffsetDateTime.class);
            return until == null ? null : until.toInstant();
        });
        return summarize(cooldown, routes(), latestProfileDigests());
    }

    private List<RouteSummary> routes() {
        return db.query("""
                SELECT n.route,p.profile_key,n.state,count(*) AS messages,
                    coalesce(sum(items.confirmed_offers),0) AS confirmed_offers,max(n.sent_at) AS last_confirmed_at
                FROM notification_outbox n LEFT JOIN search_profile p ON p.id=n.search_profile_id
                LEFT JOIN (
                    SELECT i.notification_id,count(*) AS confirmed_offers
                    FROM notification_item i JOIN notification_outbox sent ON sent.id=i.notification_id
                    WHERE sent.state='SENT' AND NOT i.cancelled GROUP BY i.notification_id
                ) items ON items.notification_id=n.id
                GROUP BY n.route,p.profile_key,n.state ORDER BY n.route,p.profile_key,n.state
                """, (rs, row) -> {
            String profile = rs.getString("profile_key");
            var sent = rs.getObject("last_confirmed_at", OffsetDateTime.class);
            return new RouteSummary(NotificationRoute.valueOf(rs.getString("route")),
                    profile == null ? null : Key.valueOf(profile), State.valueOf(rs.getString("state")),
                    rs.getLong("messages"), rs.getLong("confirmed_offers"), sent == null ? null : sent.toInstant());
        });
    }

    static final String LATEST_PROFILE_CYCLES = """
            SELECT DISTINCT ON (p.profile_key) p.profile_key,c.cycle_date,c.due_at,
                c.configuration_revision,c.configuration_activation_version
            FROM notification_digest_cycle c JOIN search_profile p ON p.id=c.search_profile_id
            ORDER BY p.profile_key,c.cycle_date DESC
            """;

    private List<ProfileDigest> latestProfileDigests() {
        var completions = scheduler.map(ProfileDigestScheduler::completedCycles).orElseGet(Map::of);
        return db.query("""
                SELECT c.*,coalesce(counts.messages,0) AS messages
                FROM (%s) c JOIN search_profile p ON p.profile_key=c.profile_key
                LEFT JOIN (
                    SELECT search_profile_id,cycle_date,count(*) AS messages
                    FROM notification_outbox WHERE cycle_date IS NOT NULL GROUP BY search_profile_id,cycle_date
                ) counts ON counts.search_profile_id=p.id AND counts.cycle_date=c.cycle_date
                ORDER BY c.profile_key
                """.formatted(LATEST_PROFILE_CYCLES), (rs, row) -> {
            var profile = Key.valueOf(rs.getString("profile_key"));
            var date = rs.getObject("cycle_date", LocalDate.class);
            long activation = rs.getLong("configuration_activation_version");
            var completed = completions.get(profile);
            var finishedAt = completed != null && date.equals(completed.date()) && activation == completed.activationVersion()
                    ? completed.finishedAt() : null;
            return new ProfileDigest(profile, date, rs.getObject("due_at", OffsetDateTime.class).toInstant(),
                    rs.getInt("configuration_revision"), activation, rs.getLong("messages"), finishedAt);
        });
    }

    private Report summarize(Instant cooldown, List<RouteSummary> routes, List<ProfileDigest> cycles) {
        var counts = new EnumMap<State, Long>(State.class);
        for (var state : State.values()) counts.put(state, 0L);
        long confirmed = 0;
        Instant latest = null;
        for (var route : routes) {
            counts.merge(route.state(), route.messages(), Long::sum);
            confirmed += route.confirmedOffers();
            var sent = route.lastConfirmedAt();
            if (sent != null && (latest == null || sent.isAfter(latest))) latest = sent;
        }
        return new Report(enabled, cooldown, Map.copyOf(counts), confirmed, latest,
                List.copyOf(routes), List.copyOf(cycles));
    }
}
