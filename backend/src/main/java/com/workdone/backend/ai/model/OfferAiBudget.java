package com.workdone.backend.ai.model;

import com.workdone.backend.joboffer.analysis.AiExecutionPolicy.RunBudget;
import com.workdone.backend.joboffer.analysis.OfferScoringResult.Reason;
import org.springframework.stereotype.Component;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/** One row lock per provider/account. Never hold it across the HTTP exchange. */
@Component
public class OfferAiBudget {
    static final int RECOVERY_SECONDS = 30;

    enum Pooling { MODEL, ACCOUNT }

    record Policy(OfferAiClient.Id provider, String account, String model, Pooling pooling,
                  int rpm, int rpd, int automatic, int manual, int tpm, int tpd, Instant verifiedAt) {
        Policy(OfferAiClient.Id provider, String account, String model, Pooling pooling,
               int rpm, int rpd, int automatic, int manual, int tpm, int tpd) {
            this(provider, account, model, pooling, rpm, rpd, automatic, manual, tpm, tpd, Instant.EPOCH);
        }

        Policy {
            if (provider == OfferAiClient.Id.OPENROUTER && pooling != Pooling.ACCOUNT)
                throw new IllegalArgumentException();
        }

        static Policy parse(OfferAiClient.Id id, OfferAiProperties.Provider p) {
            if (p.model() == null || p.model().isBlank() || !p.model().equals(p.confirmedModel()) || p.accountScope() == null
                    || !p.accountScope().matches("[a-z0-9][a-z0-9._-]{0,95}")
                    || (p.apiKey() != null && !p.apiKey().isBlank() && p.accountScope().contains(p.apiKey()))
                    || p.pooling() == null) {
                throw new IllegalArgumentException();
            }
            return new Policy(id, p.accountScope(), p.model(), Pooling.valueOf(p.pooling()),
                    limit(p.rpm()), limit(p.rpd()), limit(p.automaticDaily()), limit(p.manualDaily()),
                    limit(p.tpm()), limit(p.tpd()), OfferAiAccess.parse(p.noCostVerifiedAt()));
        }

        private static int limit(String value) {
            int n = Integer.parseInt(value);
            if (n < 0) throw new IllegalArgumentException();
            return n;
        }

        String filterModel() {
            return pooling == Pooling.ACCOUNT ? "*" : model;
        }
    }

    record Reservation(UUID id, Reason denial) {}

    public record Attempts(long RESERVED, long SENDING, long SUCCESS, long ERROR, long UNKNOWN) {}

    public record Snapshot(long minute, long daily, long automatic, long manual,
                           long usedMinute, long reservedMinute, long usedDaily, long reservedDaily,
                           long remainingMinute, long remainingDaily, long remainingAutomatic, long remainingManual,
                           long remainingTokensMinute, long remainingTokensDaily, Instant cooldownUntil, Attempts statesDaily) {
        Reason denial(boolean isManual, int tokens) {
            if (cooldownUntil != null) return Reason.COOLDOWN;
            if (remainingMinute == 0) return Reason.RPM;
            if (remainingDaily == 0) return Reason.RPD;
            if (isManual && remainingManual == 0) return Reason.MANUAL_LIMIT;
            if (!isManual && remainingAutomatic == 0) return Reason.AUTOMATIC_LIMIT;
            if (remainingTokensMinute < tokens) return Reason.TPM;
            if (remainingTokensDaily < tokens) return Reason.TPD;
            return null;
        }
    }

    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final Clock clock;

    OfferAiBudget(JdbcTemplate db, PlatformTransactionManager manager, Clock clock) {
        this.db = db;
        this.tx = new TransactionTemplate(manager);
        this.tx.setTimeout(3);
        this.clock = clock;
    }

    private <T> T locked(Policy p, Function<Instant, T> action) {
        return tx.execute(status -> {
            // The aggregate must see all commits made while waiting for the account lock.
            db.execute("SET TRANSACTION ISOLATION LEVEL READ COMMITTED");
            db.update("""
                    INSERT INTO offer_ai_account(provider, account_scope, pooling) VALUES (?,?,?) ON CONFLICT DO NOTHING
                    """, p.provider.name(), p.account, p.pooling.name());
            String mode = db.queryForObject("""
                    SELECT pooling FROM offer_ai_account WHERE provider=? AND account_scope=? FOR UPDATE
                    """, String.class, p.provider.name(), p.account);
            if (!p.pooling.name().equals(mode)) throw new IllegalStateException("Conflicting AI pooling mode");
            return action.apply(clock.instant());
        });
    }

    public record Block(Reason reason, Pooling scope, Instant blockedAt) {}

    // A later explicit verification supersedes this failure without editing the ledger.
    Block block(Policy p) {
        return block(p, p.verifiedAt);
    }

    Block block(Policy p, Instant verifiedAt) {
        return db.query("""
                SELECT failure, finished_at FROM offer_ai_attempt
                WHERE provider=? AND account_scope=? AND state='ERROR' AND finished_at >= ?
                  AND (failure IN ('BILLING_BLOCKED','AUTHENTICATION_FAILED','QUOTA_EXHAUSTED')
                       OR (failure='MODEL_UNAVAILABLE' AND model=?))
                ORDER BY (failure='MODEL_UNAVAILABLE'), finished_at DESC LIMIT 1
                """, (rs, row) -> {
            Reason reason = Reason.valueOf(rs.getString(1));
            return new Block(reason, reason == Reason.MODEL_UNAVAILABLE ? Pooling.MODEL : Pooling.ACCOUNT,
                    rs.getTimestamp(2).toInstant());
        }, p.provider.name(), p.account, Timestamp.from(verifiedAt == null ? Instant.EPOCH : verifiedAt),
                p.model).stream().findFirst().orElse(null);
    }

    Reservation reserve(Policy p, RunBudget run, int tokens) {
        if (TransactionSynchronizationManager.isActualTransactionActive() || tokens <= 0)
            return new Reservation(null, Reason.BUDGET_UNAVAILABLE);
        return locked(p, now -> {
            var blocked = block(p);
            if (blocked != null) return new Reservation(null, blocked.reason());
            // A late dispatch starts its own recovery interval.
            Timestamp cutoff = Timestamp.from(now.minusSeconds(RECOVERY_SECONDS));
            db.update("""
                    UPDATE offer_ai_attempt SET state='UNKNOWN', finished_at=?, failure=state
                    WHERE provider=? AND account_scope=?
                      AND ((state='RESERVED' AND reserved_at <= ?) OR (state='SENDING' AND sent_at <= ?))
                    """, Timestamp.from(now), p.provider.name(), p.account, cutoff, cutoff);
            Reason denied = snapshot(p, now).denial(run.manual(), tokens);
            if (denied != null) return new Reservation(null, denied);
            if (!run.tryReserve()) return new Reservation(null, Reason.BUDGET_EXHAUSTED);
            UUID id = UUID.randomUUID();
            db.update("""
                    INSERT INTO offer_ai_attempt(id,provider,account_scope,model,manual,reserved_at,state,reserved_tokens)
                    VALUES (?,?,?,?,?,?,'RESERVED',?)
                    """, id, p.provider.name(), p.account, p.model, run.manual(), Timestamp.from(now), tokens);
            return new Reservation(id, null);
        });
    }

    boolean sending(Policy p, UUID id, BooleanSupplier claimLease) {
        // Link the cache owner and mark SENDING in the same short account transaction.
        return locked(p, now -> block(p) == null && cooldown(p, now) == null && claimLease.getAsBoolean() && db.update("""
                UPDATE offer_ai_attempt SET state='SENDING', sent_at=?
                WHERE id=? AND state='RESERVED' AND reserved_at > ?
                """, Timestamp.from(now), id, Timestamp.from(now.minusSeconds(RECOVERY_SECONDS))) == 1);
    }

    void finish(Policy p, UUID id, OfferAiClient.Result result) {
        locked(p, now -> {
            String state = result.unknown() ? "UNKNOWN" : result.failure() == null ? "SUCCESS" : "ERROR";
            // Only a dispatched attempt can settle. The first definitive outcome wins.
            int settled = db.update("""
                    UPDATE offer_ai_attempt SET state=?, finished_at=?, failure=?, actual_tokens=?
                    WHERE id=? AND provider=? AND account_scope=? AND model=? AND sent_at IS NOT NULL
                      AND (state='SENDING' OR (state='UNKNOWN' AND ?))
                    """, state, Timestamp.from(now), result.failure() == null ? null : result.failure().name(),
                    result.unknown() ? null : result.tokens(), id, p.provider.name(), p.account, p.model, !result.unknown());
            // Cancellation and a late HTTP result can arrive in either order.
            if (result.cooldownUntil() != null) {
                Timestamp until = Timestamp.from(result.cooldownUntil());
                db.update("""
                        UPDATE offer_ai_attempt SET cooldown_until=?
                        WHERE id=? AND provider=? AND account_scope=? AND model=? AND sent_at IS NOT NULL
                          AND (cooldown_until IS NULL OR cooldown_until < ?)
                        """, until, id, p.provider.name(), p.account, p.model, until);
            }
            return settled;
        });
    }

    private Instant cooldown(Policy p, Instant now) {
        Timestamp until = db.queryForObject("""
                SELECT max(cooldown_until) FROM offer_ai_attempt
                WHERE provider=? AND account_scope=? AND (?='*' OR model=?) AND cooldown_until > ?
                """, Timestamp.class, p.provider.name(), p.account, p.filterModel(), p.model, Timestamp.from(now));
        return until == null ? null : until.toInstant();
    }

    Snapshot inspect(Policy p) {
        return inspect(p, clock.instant());
    }

    // Diagnostics must neither create/lock an account nor recover abandoned attempts.
    Snapshot inspect(Policy p, Instant now) {
        var modes = db.queryForList("""
                SELECT pooling FROM offer_ai_account WHERE provider=? AND account_scope=?
                """, String.class, p.provider.name(), p.account);
        if (!modes.isEmpty() && !p.pooling.name().equals(modes.getFirst())) return null;
        return snapshot(p, now);
    }

    private Snapshot snapshot(Policy p, Instant now) {
        Instant until = cooldown(p, now);
        return db.queryForObject("""
                SELECT count(*) FILTER (WHERE recent), count(*), count(*) FILTER (WHERE manual),
                       sum(actual_tokens) FILTER (WHERE recent),
                       sum(reserved_tokens) FILTER (WHERE recent AND actual_tokens IS NULL),
                       sum(actual_tokens), sum(reserved_tokens) FILTER (WHERE actual_tokens IS NULL),
                       count(*) FILTER (WHERE state='RESERVED'), count(*) FILTER (WHERE state='SENDING'),
                       count(*) FILTER (WHERE state='SUCCESS'), count(*) FILTER (WHERE state='ERROR'),
                       count(*) FILTER (WHERE state='UNKNOWN')
                FROM (SELECT *, coalesce(sent_at, reserved_at) > ? AS recent FROM offer_ai_attempt
                      WHERE provider=? AND account_scope=? AND (?='*' OR model=?)
                      AND coalesce(sent_at, reserved_at) > ?) a
                """, (rs, row) -> {
            long minute = rs.getLong(1), day = rs.getLong(2), manual = rs.getLong(3);
            long used = rs.getLong(4), held = rs.getLong(5), dailyUsed = rs.getLong(6), dailyHeld = rs.getLong(7);
            return new Snapshot(minute, day, day - manual, manual, used, held, dailyUsed, dailyHeld,
                    Math.max(0, p.rpm - minute), Math.max(0, p.rpd - day),
                    Math.max(0, p.automatic - (day - manual)), Math.max(0, p.manual - manual),
                    Math.max(0, p.tpm - used - held), Math.max(0, p.tpd - dailyUsed - dailyHeld), until,
                    new Attempts(rs.getLong(8), rs.getLong(9), rs.getLong(10), rs.getLong(11), rs.getLong(12)));
        }, Timestamp.from(now.minusSeconds(60)), p.provider.name(), p.account, p.filterModel(), p.model,
                Timestamp.from(now.minusSeconds(86400)));
    }
}
