package com.workdone.backend.ai.model;

import com.workdone.backend.ai.model.OfferAiBudget.Policy;
import com.workdone.backend.ai.model.OfferAiBudget.Pooling;
import com.workdone.backend.ai.model.OfferAiBudget.Snapshot;
import com.workdone.backend.ai.model.OfferAiClient.Id;
import com.workdone.backend.joboffer.analysis.AiExecutionPolicy;
import com.workdone.backend.joboffer.analysis.AiExecutionPolicy.ScanType;
import com.workdone.backend.joboffer.analysis.OfferScoringResult.Reason;
import com.workdone.backend.joboffer.analysis.OfferScoringService;
import lombok.RequiredArgsConstructor;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, timeout = 5)
public class OfferAiDiagnostics {
    private final JdbcTemplate db;
    private final Clock clock;
    private final Environment environment;
    private final OfferAiProperties properties;
    private final AiExecutionPolicy runs;
    private final OfferAiBudget budget;
    private final OfferAiEndpoints endpoints;
    private final Optional<OfferScoringService> scorer;
    private final List<OfferAiClient> clients;

    public record AiStatus(boolean experimentActive, int maxAttempts, boolean validOrder, List<Id> order, String apiAvailability,
                  List<ProviderStatus> providers) {}
    public record ProviderStatus(Id provider, boolean enabled, boolean configurationComplete, boolean noCostConfirmed,
                    String model, Integer position, Pooling pooling, Instant cooldownUntil, boolean quarantined,
                    Instant noCostVerifiedAt, Instant noCostValidUntil, boolean noCostValid,
                    boolean paidOveragesBlocked, String approvedModel, String routingPolicy,
                    OfferAiBudget.Block accessBlock, boolean limitsAvailable, List<String> unavailableReasons) {}

    public AiStatus status() {
        var order = OfferAiConfiguration.order(properties);
        boolean validOrder = OfferAiConfiguration.validOrder(order);
        boolean active = environment.matchesProfiles("offer-ai-experiment");
        var providers = new ArrayList<ProviderStatus>();
        Instant now = clock.instant();
        for (Id id : Id.values()) {
            var config = properties.provider(id);
            Policy policy = OfferAiConfiguration.policy(id, config);
            var access = OfferAiAccess.read(id, config);
            boolean complete = policy != null && OfferAiConfiguration.validConnection(id, config, endpoints);
            String denial = access.denial(now);
            boolean valid = complete && denial == null;
            var block = policy == null ? null : budget.block(policy, valid ? access.verifiedAt() : null);
            boolean enabled = config != null && Boolean.parseBoolean(config.enabled());
            boolean confirmed = config != null && Boolean.parseBoolean(config.noCostConfirmed());
            boolean quarantined = scorer.map(service -> service.quarantined(id)).orElse(false);
            Snapshot usage = policy == null ? null : budget.inspect(policy, now);
            Instant until = usage == null ? null : usage.cooldownUntil();
            var reasons = new ArrayList<String>();
            if (!active) reasons.add("EXPERIMENT_DISABLED");
            if (runs.maxAttempts() == 0) reasons.add("NO_RUN_BUDGET");
            if (!enabled) reasons.add("DISABLED");
            if (!confirmed) reasons.add("NO_COST_UNCONFIRMED");
            if (denial != null) reasons.add(denial);
            if (block != null) reasons.add(block.reason().name());
            if (id == Id.OPENROUTER && !complete && !endpoints.permits(id, OfferAiEndpoints.base(id)))
                reasons.add("FREE_ROUTING_UNVERIFIED");
            if (!complete) reasons.add("INVALID_CONFIGURATION");
            if (!validOrder) reasons.add("INVALID_ORDER");
            if (!order.contains(id)) reasons.add("NOT_IN_ORDER");
            if (quarantined) reasons.add("QUARANTINED");
            if (policy != null && usage == null) reasons.add("POOLING_CONFLICT");
            if (usage != null && usage.denial(false, 1) != null && usage.denial(true, 1) != null)
                reasons.add(until == null ? "BUDGET_EXHAUSTED" : "COOLDOWN");
            providers.add(new ProviderStatus(id, enabled, complete, confirmed,
                    config == null ? null : safeModel(id, config.model()),
                    order.contains(id) ? order.indexOf(id) + 1 : null, pooling(config), until, quarantined,
                    access.verifiedAt(), access.validUntil(), valid,
                    access.overagesBlocked(), config == null ? null : safeModel(id, config.confirmedModel()),
                    access.routing(), block, usage != null && (usage.denial(false, 1) == null
                            || usage.denial(true, 1) == null), reasons));
        }
        return new AiStatus(active, runs.maxAttempts(), validOrder, order, "UNVERIFIED", providers);
    }

    private static Pooling pooling(OfferAiProperties.Provider config) {
        for (Pooling mode : Pooling.values())
            if (config != null && mode.name().equals(config.pooling())) return mode;
        return null;
    }

    // Never echo raw configuration or a URL pasted into a model field.
    private String safeModel(Id id, String model) {
        if (!OfferAiConfiguration.validModel(id, model) || model.contains("://")) return null;
        for (Id other : Id.values()) {
            var config = properties.provider(other);
            if (config != null && config.apiKey() != null && !config.apiKey().isBlank()
                    && model.contains(config.apiKey())) return null;
        }
        return model;
    }

    public record Limits(int rpm, int rpd, int automaticDaily, int manualDaily, int tpm, int tpd) {}
    public record Pool(Id provider, Pooling pooling, String model, Limits limits, Snapshot usage,
                Reason automaticDenial, Reason manualDenial, String error) {}
    public record Budgets(Instant asOf, String financialCost, List<Pool> pools) {}

    public Budgets budgets() {
        Instant now = clock.instant();
        var pools = new ArrayList<Pool>();
        // One configured model per provider. ACCOUNT already aggregates every model in that scope.
        for (Id id : Id.values()) {
            Policy p = OfferAiConfiguration.policy(id, properties.provider(id));
            if (p == null) continue;
            Snapshot usage = budget.inspect(p, now);
            pools.add(new Pool(id, p.pooling(), p.pooling() == Pooling.MODEL ? safeModel(id, p.model()) : null,
                    new Limits(p.rpm(), p.rpd(), p.automatic(), p.manual(), p.tpm(), p.tpd()), usage,
                    usage == null ? Reason.BUDGET_UNAVAILABLE : usage.denial(false, 1),
                    usage == null ? Reason.BUDGET_UNAVAILABLE : usage.denial(true, 1),
                    usage == null ? "POOLING_CONFLICT" : null));
        }
        return new Budgets(now, "UNKNOWN", pools);
    }

    public record Cache(Map<Id, OfferAiMetrics.CacheCounters> process, PersistentCache postgres) {}
    public record PersistentCache(long currentResults, long expiredResults, long activeLeases,
                           long unresolvedLocks, long abandonedLeases) {}

    public Cache cache() {
        var process = new EnumMap<Id, OfferAiMetrics.CacheCounters>(Id.class);
        clients.forEach(client -> process.put(client.id(), client.metrics().snapshot()));
        var persisted = db.queryForObject("""
                SELECT count(*) FILTER (WHERE score IS NOT NULL AND active),
                       count(*) FILTER (WHERE score IS NOT NULL AND NOT active),
                       count(*) FILTER (WHERE score IS NULL AND active),
                       count(*) FILTER (WHERE score IS NULL AND NOT active AND pending),
                       count(*) FILTER (WHERE score IS NULL AND NOT active AND NOT pending)
                FROM (SELECT c.score, c.valid_until > statement_timestamp() AS active,
                             a.sent_at IS NOT NULL AND a.state IN ('SENDING','UNKNOWN') AS pending
                      FROM offer_ai_cache c LEFT JOIN offer_ai_attempt a ON a.id=c.attempt_id) entries
                """, (rs, row) -> new PersistentCache(rs.getLong(1), rs.getLong(2), rs.getLong(3),
                rs.getLong(4), rs.getLong(5)));
        return new Cache(process, persisted);
    }

    public record Overview(AiStatus status, Budgets budgets, Cache cache) {}

    public Overview overview() {
        return new Overview(status(), budgets(), cache());
    }

    enum State { RESERVED, SENDING, SUCCESS, ERROR, UNKNOWN }
    record Attempt(UUID attemptId, Id provider, String model, State state, ScanType scanType, Instant reservedAt,
                   Instant sentAt, Instant finishedAt, int reservedTokens, Integer actualTokens,
                   Instant cooldownUntil, String failure, Instant releasedAt) {}
    record Unresolved(Attempt attempt, String cacheKey, Instant validUntil, boolean releasable) {}
    record Page<T>(List<T> items, UUID nextBefore) {}

    private static final String HISTORY = """
            SELECT a.*, r.decided_at FROM offer_ai_attempt a
            LEFT JOIN offer_ai_release r ON r.attempt_id=a.id WHERE true
            """;
    private static final String ORDER = " ORDER BY a.reserved_at DESC, a.id DESC LIMIT ?";

    public Page<Attempt> attempts(Id provider, String model, State state, ScanType scanType, Instant from, Instant to,
                                  UUID before, int limit) {
        if ((from != null && to != null && !from.isBefore(to))
                || (model != null && (model.isBlank() || model.length() > 120)))
            throw new IllegalArgumentException();
        var sql = new StringBuilder(HISTORY);
        var params = new ArrayList<>();
        if (provider != null) { sql.append(" AND a.provider=?"); params.add(provider.name()); }
        if (model != null) { sql.append(" AND a.model=?"); params.add(model); }
        if (state != null) { sql.append(" AND a.state=?"); params.add(state.name()); }
        if (scanType != null) { sql.append(" AND a.manual=?"); params.add(scanType == ScanType.MANUAL); }
        if (from != null) { sql.append(" AND a.reserved_at>=?"); params.add(Timestamp.from(from)); }
        if (to != null) { sql.append(" AND a.reserved_at<?"); params.add(Timestamp.from(to)); }
        paginate(sql, params, before, limit);
        var items = db.query(sql.toString(), (rs, row) -> attempt(rs), params.toArray());
        return items.size() <= limit ? new Page<>(items, null)
                : new Page<>(items.subList(0, limit), items.get(limit - 1).attemptId());
    }

    public Page<Unresolved> unresolved(UUID before, int limit) {
        var sql = new StringBuilder("""
                SELECT a.*, r.decided_at, c.cache_key, c.valid_until,
                       c.valid_until <= statement_timestamp() AND a.sent_at <= ? AND r.attempt_id IS NULL AS releasable
                FROM offer_ai_attempt a
                LEFT JOIN offer_ai_cache c ON c.attempt_id=a.id AND c.owner_id IS NOT NULL
                LEFT JOIN offer_ai_release r ON r.attempt_id=a.id
                WHERE a.sent_at IS NOT NULL AND a.state IN ('SENDING','UNKNOWN')
                """);
        var params = new ArrayList<>();
        params.add(Timestamp.from(clock.instant().minusSeconds(OfferAiBudget.RECOVERY_SECONDS)));
        paginate(sql, params, before, limit);
        var items = db.query(sql.toString(), (rs, row) -> new Unresolved(attempt(rs),
                rs.getString("cache_key"), instant(rs, "valid_until"), rs.getBoolean("releasable")), params.toArray());
        return items.size() <= limit ? new Page<>(items, null)
                : new Page<>(items.subList(0, limit), items.get(limit - 1).attempt().attemptId());
    }

    private static void paginate(StringBuilder sql, List<Object> params, UUID before, int limit) {
        if (limit < 1 || limit > 100) throw new IllegalArgumentException();
        if (before != null) {
            sql.append(" AND (a.reserved_at,a.id) < (SELECT reserved_at,id FROM offer_ai_attempt WHERE id=?)");
            params.add(before);
        }
        sql.append(ORDER);
        params.add(limit + 1);
    }

    private static String failureCode(String code) {
        if (code == null || "SENDING".equals(code) || "RESERVED".equals(code)) return code;
        for (var failure : OfferAiClient.Failure.values())
            if (failure.name().equals(code)) return code;
        return "UNKNOWN";
    }

    private Attempt attempt(ResultSet rs) throws SQLException {
        Id provider = Id.valueOf(rs.getString("provider"));
        return new Attempt(rs.getObject("id", UUID.class), provider, safeModel(provider, rs.getString("model")),
                State.valueOf(rs.getString("state")), rs.getBoolean("manual") ? ScanType.MANUAL : ScanType.AUTOMATIC,
                instant(rs, "reserved_at"), instant(rs, "sent_at"), instant(rs, "finished_at"),
                rs.getInt("reserved_tokens"), rs.getObject("actual_tokens", Integer.class),
                instant(rs, "cooldown_until"), failureCode(rs.getString("failure")), instant(rs, "decided_at"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }
}
