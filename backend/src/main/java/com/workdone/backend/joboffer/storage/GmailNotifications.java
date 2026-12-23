package com.workdone.backend.joboffer.storage;

import com.workdone.backend.common.util.OfferContentBuilder;
import com.workdone.backend.configuration.ConfigurationStore;
import com.workdone.backend.configuration.Preferences.Priority;
import com.workdone.backend.configuration.SearchProfile;
import com.workdone.backend.joboffer.ingestion.email.GmailImportPass;
import com.workdone.backend.joboffer.matching.LeadProfilePreview;
import com.workdone.backend.joboffer.notification.DiscordDestination;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static com.workdone.backend.common.util.OfferContentBuilder.field;
import static com.workdone.backend.joboffer.storage.OfferStore.NotificationRoute.PENDING;

@Service
@Profile("!test")
@ConditionalOnProperty(name = {"workdone.gmail.enabled", "workdone.gmail.leads-enabled",
        "workdone.discord.dispatcher-enabled"}, havingValue = "true")
public class GmailNotifications {
    private final JdbcTemplate db;
    private final JdbcOfferStore offers;
    private final ConfigurationStore configurations;
    private final DiscordDestination discord;
    private final Set<String> sources;
    private final String mailbox;

    public GmailNotifications(JdbcTemplate db, JdbcOfferStore offers, ConfigurationStore configurations,
                              DiscordDestination discord, @Value("${workdone.gmail.sources}") String sources,
                              @Value("${workdone.gmail.mailbox-key}") String mailbox) {
        this.db = db;
        this.offers = offers;
        this.configurations = configurations;
        this.discord = discord;
        this.mailbox = mailbox;
        this.sources = Arrays.stream(sources.split(",")).map(String::strip)
                .map(GmailImportPass::namespace).collect(Collectors.toSet());
    }

    private record Lead(OfferIdentity identity, String title, String company, String location, OffsetDateTime received) {}

    private record Match(Lead lead, List<SearchProfile.Key> profiles) {}

    @Scheduled(fixedDelay = 300000)
    @Transactional
    public void enqueue() {
        if (!discord.globalEnabled(PENDING)) return;
        var active = configurations.active();
        var profiles = LeadProfilePreview.active(configurations, active.revision());
        profiles.values().removeIf(p -> {
            var operations = p.preferences().operations();
            return p.notifications() != null && !p.notifications().enabled()
                    || operations != null && operations.notificationRoutes() != null
                    && !operations.notificationRoutes().contains(com.workdone.backend.configuration.Preferences.Route.PENDING);
        });
        if (profiles.isEmpty()) return;
        var recent = db.query("""
                SELECT l.provider_namespace,l.external_id,l.canonical_url,l.title,l.company,l.location,max(m.received_at)
                FROM email_alert_message m JOIN email_alert_observation o USING(mailbox_key,message_id_sha256,parser_version)
                JOIN email_alert_lead l ON l.provider_namespace=o.provider_namespace AND l.external_id=o.external_id
                WHERE m.mailbox_key=? AND m.provider_namespace=l.provider_namespace AND l.provider_namespace=ANY(?)
                    AND m.received_at BETWEEN now()-interval '48 hours' AND now()
                    AND l.state='UNVERIFIED_INCOMPLETE' AND m.conflict_count=0 AND m.internal_conflict_count=0
                    AND NOT EXISTS (SELECT FROM gmail_notification g WHERE g.provider_namespace=l.provider_namespace
                        AND g.external_id=l.external_id)
                GROUP BY l.provider_namespace,l.external_id ORDER BY 7 DESC,1,2 LIMIT 500
                """, (rs, row) -> new Lead(new OfferIdentity(rs.getString(3), rs.getString(1), rs.getString(2)),
                rs.getString(4), rs.getString(5), rs.getString(6), rs.getObject(7, OffsetDateTime.class)), mailbox, sources.toArray(String[]::new));
        if (recent.isEmpty()) return;
        var target = discord.snapshot(PENDING, null);
        var main = new ArrayDeque<Match>();
        var other = new ArrayDeque<Match>();
        for (var lead : recent) {
            var matches = LeadProfilePreview.interested(lead.title(), profiles);
            if (matches.isEmpty()) continue;
            boolean primary = matches.stream().anyMatch(key -> profiles.get(key).priority() == Priority.MAIN);
            (primary ? main : other).add(new Match(lead, matches));
        }
        // Jeden limit dla wszystkich instancji, także przy jednoczesnym imporcie pełnej oferty.
        offers.lockIdentity();
        int remaining = 10 - db.queryForObject("""
                SELECT count(*) FROM gmail_notification g JOIN notification_outbox n ON n.id=g.notification_id
                WHERE n.created_at>now()-interval '24 hours'
                """, Integer.class);
        if (remaining <= 0) return;
        // Obie kolejki zachowują kolejność odbioru. Pominięcie nie zużywa miejsca ani kolejki profilu.
        boolean preferMain = true;
        while (remaining > 0 && (!main.isEmpty() || !other.isEmpty())) {
            boolean takeMain = other.isEmpty() || preferMain && !main.isEmpty();
            var match = (takeMain ? main : other).removeFirst();
            var lead = match.lead();
            var matches = match.profiles();
            var identity = lead.identity();
            var url = OfferContentBuilder.link(identity.canonicalUrl());
            var title = field(lead.title(), 150);
            if (title.isBlank() || url.isBlank() || existing(identity)) continue;
            var text = "**Gmail - do sprawdzenia**\n" + title + " | " + fallback(lead.company(), "brak firmy")
                    + " | " + fallback(lead.location(), "brak lokalizacji") + "\nŹródło: " + identity.namespace()
                    + " | Profil: " + matches.stream().map(Enum::name).collect(Collectors.joining(", "))
                    + "\nDopasowanie po tytule. Brak pełnego opisu i weryfikacji warunków.\n<" + url + ">";
            if (text.length() > OfferContentBuilder.MESSAGE_LIMIT) continue;
            var ids = db.queryForList("""
                    INSERT INTO notification_outbox(route,configuration_revision,configuration_activation_version,
                        delivery_target,discord_channel_id,destination_sha256)
                    SELECT 'PENDING',?,?,?,?,? WHERE NOT EXISTS (
                        SELECT FROM gmail_notification WHERE provider_namespace=? AND external_id=?)
                    RETURNING id
                    """, Long.class, active.revision().revision(), active.activationVersion(), target.kind().name(),
                    target.channelId(), target.binding(), identity.namespace(), identity.externalId());
            if (ids.isEmpty()) continue;
            db.update("INSERT INTO gmail_notification VALUES (?,?,?,?,?)", identity.namespace(), identity.externalId(),
                    ids.getFirst(), lead.received(), text);
            remaining--;
            preferMain = !takeMain;
        }
    }

    private static String fallback(String value, String missing) {
        String safe = field(value, 90);
        return safe.isBlank() ? missing : safe;
    }

    private boolean existing(OfferIdentity identity) {
        return offers.inspectIdentity(identity) == JdbcOfferStore.IdentityMatch.EXISTING;
    }

    public String current(long id) {
        offers.lockIdentity();
        return db.query("""
                SELECT l.canonical_url,l.provider_namespace,l.external_id,g.content
                FROM gmail_notification g JOIN email_alert_lead l USING(provider_namespace,external_id)
                JOIN notification_outbox n ON n.id=g.notification_id
                JOIN active_configuration c ON c.singleton AND c.activation_version=n.configuration_activation_version
                WHERE g.notification_id=? AND g.received_at BETWEEN now()-interval '48 hours' AND now()
                AND EXISTS (SELECT FROM email_alert_observation o JOIN email_alert_message m
                    USING(mailbox_key,message_id_sha256,parser_version)
                    WHERE o.provider_namespace=g.provider_namespace AND o.external_id=g.external_id
                    AND m.mailbox_key=? AND m.received_at=g.received_at)
                """, (rs, row) -> {
            var identity = new OfferIdentity(rs.getString(1), rs.getString(2), rs.getString(3));
            return sources.contains(identity.namespace()) && !existing(identity) ? rs.getString(4) : "";
        }, id, mailbox).stream().filter(text -> !text.isBlank()).findFirst().orElse(null);
    }
}
