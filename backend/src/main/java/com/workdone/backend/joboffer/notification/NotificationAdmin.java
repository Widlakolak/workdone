package com.workdone.backend.joboffer.notification;

import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.Map;

@SecurityRequirement(name = "ownerToken")
@RestController
@RequestMapping("/api/admin/notifications")
class NotificationAdmin {
    enum Action { RETRY, CANCEL, CONFIRM_SENT }
    enum Unresolved { UNKNOWN, DEAD_LETTER }
    record Decision(Unresolved expectedState, Integer generation, Action action,
                    boolean acknowledgeDuplicateRisk, String messageId) {}

    private final JdbcTemplate db;
    private final boolean enabled;

    NotificationAdmin(JdbcTemplate db, @Value("${workdone.discord.dispatcher-enabled:false}") boolean enabled) {
        this.db = db;
        this.enabled = enabled;
    }

    @GetMapping
    public ResponseEntity<?> status(@RequestParam(defaultValue = "0") long after) {
        var counts = db.queryForList("SELECT state,count(*) AS total FROM notification_outbox GROUP BY state");
        var control = db.queryForMap("SELECT cooldown_until FROM notification_control");
        var unresolved = db.queryForList("""
                SELECT n.id,n.route,n.state,n.generation,n.attempts,n.transport,n.last_error,n.created_at,
                    p.profile_key,n.search_profile_revision,n.configuration_revision,n.configuration_activation_version,
                    n.delivery_target,n.discord_channel_id,n.cycle_date
                FROM notification_outbox n LEFT JOIN search_profile p ON p.id=n.search_profile_id
                WHERE n.state IN ('UNKNOWN','DEAD_LETTER') AND n.id>? ORDER BY n.id LIMIT 20
                """, after);
        var cycles = db.queryForList("""
                SELECT DISTINCT ON (p.profile_key) p.profile_key,c.cycle_date,c.due_at,
                    c.configuration_revision,c.configuration_activation_version
                FROM notification_digest_cycle c JOIN search_profile p ON p.id=c.search_profile_id
                ORDER BY p.profile_key,c.cycle_date DESC
                """);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of(
                "dispatcherEnabled", enabled, "counts", counts, "control", control, "unresolved", unresolved,
                "profileDigestCycles", cycles));
    }

    @GetMapping("/{id}")
    public ResponseEntity<?> detail(@PathVariable long id) {
        var items = db.queryForList("""
                SELECT n.route,n.state,n.generation,n.attempts,n.transport,n.last_error,n.message_id,n.sent_at,
                    p.profile_key,n.search_profile_revision,n.configuration_revision,n.configuration_activation_version,
                    n.delivery_target,n.discord_channel_id,n.cycle_date,i.offer_id,i.revision_id,i.position,i.cancelled
                FROM notification_outbox n JOIN notification_item i ON i.notification_id=n.id
                LEFT JOIN search_profile p ON p.id=n.search_profile_id
                WHERE n.id=? ORDER BY i.position
                """, id);
        if (items.isEmpty()) return ResponseEntity.notFound().build();
        var audit = db.queryForList("""
                SELECT generation,recorded_at,actor,previous_state,previous_error,attempts,action,
                    duplicate_risk_acknowledged,message_id
                FROM notification_recovery WHERE notification_id=? ORDER BY generation DESC LIMIT 20
                """, id);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of("items", items, "audit", audit));
    }

    @PostMapping("/{id}/recover")
    @Transactional
    public ResponseEntity<Void> recover(@PathVariable long id, @RequestBody Decision request, Principal owner) {
        if (id <= 0 || request.expectedState() == null || request.action() == null
                || request.generation() == null || request.generation() < 0
                || request.action() == Action.RETRY && request.expectedState() == Unresolved.UNKNOWN
                    && !request.acknowledgeDuplicateRisk()) return ResponseEntity.badRequest().build();
        boolean confirm = request.action() == Action.CONFIRM_SENT;
        if (confirm ? request.expectedState() != Unresolved.UNKNOWN || request.messageId() == null
                || !request.messageId().matches("[1-9][0-9]{0,19}") : request.messageId() != null)
            return ResponseEntity.badRequest().build();

        int recorded = db.update("""
                INSERT INTO notification_recovery(notification_id,generation,actor,previous_state,previous_error,
                    attempts,action,duplicate_risk_acknowledged,message_id)
                SELECT id,generation,?,state,last_error,attempts,?,?,?
                FROM notification_outbox WHERE id=? AND generation=? AND state=? FOR UPDATE
                """, owner.getName(), request.action().name(), request.acknowledgeDuplicateRisk(), request.messageId(),
                id, request.generation(), request.expectedState().name());
        if (recorded == 0) return ResponseEntity.status(409).build();
        String next = switch (request.action()) {
            case RETRY -> "QUEUED";
            case CANCEL -> "CANCELLED";
            case CONFIRM_SENT -> "SENT";
        };
        boolean retry = request.action() == Action.RETRY;
        db.update("""
                UPDATE notification_outbox SET state=?, generation=generation+1, last_error=NULL,
                    attempts=CASE WHEN ? THEN 0 ELSE attempts END, due_at=statement_timestamp(),
                    retry_unknown=retry_unknown OR (? AND state='UNKNOWN'),
                    message_id=?, sent_at=CASE WHEN ? THEN statement_timestamp() END WHERE id=?
                """, next, retry, retry, request.messageId(), confirm, id);
        if (confirm) NotificationOutbox.markDelivered(db, id);
        return ResponseEntity.noContent().build();
    }
}
