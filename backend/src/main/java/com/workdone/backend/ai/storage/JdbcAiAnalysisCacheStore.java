package com.workdone.backend.ai.storage;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Optional;
import java.util.UUID;

import static com.workdone.backend.ai.storage.AiAnalysisCacheStore.State.*;

@Repository
@Profile("!test")
public class JdbcAiAnalysisCacheStore implements AiAnalysisCacheStore {
    // UNKNOWN can also describe an abandoned reservation that never reached SENDING.
    // Once sent, only a definitive settlement permits reuse or removal of this key.
    private static final String UNRESOLVED = """
            EXISTS (SELECT 1 FROM offer_ai_attempt a WHERE a.id = c.attempt_id
                    AND a.sent_at IS NOT NULL AND a.state IN ('SENDING', 'UNKNOWN'))
            """;

    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final int ttlHours;
    private final int retentionHours;

    public JdbcAiAnalysisCacheStore(JdbcTemplate db, PlatformTransactionManager manager,
            @Value("${workdone.ai.offer-analysis.cache.ttl-hours:168}") String ttlHours,
            @Value("${workdone.ai.offer-analysis.cache.retention-hours:336}") String retentionHours) {
        this.db = db;
        this.tx = new TransactionTemplate(manager);
        tx.setTimeout(3);
        this.ttlHours = hours(ttlHours);
        this.retentionHours = hours(retentionHours);
    }

    private static int hours(String value) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException invalid) {
            // Invalid optional settings must not prevent local scoring or cleanup.
            return 0;
        }
    }

    @Override
    public Optional<State> pendingDispatch(String task, String inputHash) {
        // The first contract segment is the task in both legacy and current keys.
        // V21 release removes only the reviewed lease. Late settlement changes a.state.
        return db.query("""
                SELECT c.valid_until > statement_timestamp() AS active
                FROM offer_ai_cache c JOIN offer_ai_attempt a ON a.id=c.attempt_id
                WHERE c.owner_id IS NOT NULL AND c.input_sha256=? AND split_part(c.contract, '/', 1)=?
                  AND a.sent_at IS NOT NULL AND a.state IN ('SENDING','UNKNOWN')
                ORDER BY active LIMIT 1
                """, (rs, row) -> rs.getBoolean("active") ? CACHE_IN_FLIGHT : CACHE_UNRESOLVED,
                inputHash, task).stream().findFirst();
    }

    @Override
    public Lookup acquire(Key key) {
        if (ttlHours < 1 || retentionHours < ttlHours || retentionHours > 2160)
            throw new IllegalStateException("Invalid AI cache lifetime");
        return tx.execute(status -> {
            // Legacy digests protect live leases. Once dispatched, compare the input and target
            // independently of the schema, request options and cache contract version.
            var previous = db.query("""
                    SELECT c.valid_until > clock_timestamp() AS active
                    FROM offer_ai_cache c LEFT JOIN offer_ai_attempt a ON a.id=c.attempt_id
                    WHERE c.owner_id IS NOT NULL AND c.cache_key<>? AND (
                        (c.cache_key IN (?,?) AND c.valid_until > clock_timestamp())
                        OR (c.input_sha256=? AND c.endpoint_sha256=? AND a.provider=? AND a.account_scope=?
                            AND a.model=? AND a.sent_at IS NOT NULL AND a.state IN ('SENDING','UNKNOWN')))
                    LIMIT 1
                    """, (rs, row) -> rs.getBoolean("active") ? CACHE_IN_FLIGHT : CACHE_UNRESOLVED,
                    key.digest(), key.previousDigest(), key.legacyDigest(), key.inputHash(), key.endpointHash(),
                    key.provider(), key.account(), key.model());
            if (!previous.isEmpty()) return new Lookup(previous.getFirst(), null, null);
            Lease lease = new Lease(key.digest(), UUID.randomUUID());
            int inserted = db.update("""
                    INSERT INTO offer_ai_cache(cache_key, input_sha256, endpoint_sha256, contract,
                                               owner_id, valid_until, delete_after)
                    VALUES (?, ?, ?, ?, ?, now() + interval '30 seconds', now() + interval '1 hour')
                    ON CONFLICT DO NOTHING
                    """, key.digest(), key.inputHash(), key.endpointHash(), key.contract(), lease.owner());
            if (inserted == 1) return new Lookup(CACHE_MISS, null, lease);

            // A concurrent release or retention pass may already have removed the row.
            var busy = new Lookup(CACHE_IN_FLIGHT, null, null);
            var current = db.query("""
                    SELECT score, valid_until > clock_timestamp() AS active, %s AS unresolved
                    FROM offer_ai_cache c WHERE cache_key=? FOR UPDATE
                    """.formatted(UNRESOLVED), (rs, row) -> {
                Double score = rs.getObject("score", Double.class);
                if (rs.getBoolean("active")) return score == null ? busy : new Lookup(CACHE_HIT, score, null);
                if (rs.getBoolean("unresolved")) return new Lookup(CACHE_UNRESOLVED, null, null);
                return new Lookup(score == null ? CACHE_MISS : CACHE_EXPIRED, null, lease);
            }, key.digest()).stream().findFirst().orElse(busy);
            if (current.lease() != null) {
                db.update("""
                        UPDATE offer_ai_cache SET owner_id=?, score=NULL, attempt_id=NULL,
                            valid_until=clock_timestamp() + interval '30 seconds',
                            delete_after=clock_timestamp() + interval '1 hour' WHERE cache_key=?
                        """, lease.owner(), key.digest());
            }
            return current;
        });
    }

    @Override
    public boolean dispatch(Lease lease, UUID attempt) {
        // Start a fresh safety interval even if budget reservation took most of the first lease.
        return tx.execute(status -> db.update("""
                UPDATE offer_ai_cache SET attempt_id=?, valid_until=clock_timestamp() + interval '2 minutes'
                WHERE cache_key=? AND owner_id=? AND attempt_id IS NULL AND valid_until > clock_timestamp()
                """, attempt, lease.digest(), lease.owner()) == 1);
    }

    @Override
    public boolean complete(Lease lease, double score) {
        return tx.execute(status -> db.update("""
                UPDATE offer_ai_cache SET score=?, owner_id=NULL,
                    valid_until=statement_timestamp() + ? * interval '1 hour',
                    delete_after=statement_timestamp() + ? * interval '1 hour'
                WHERE cache_key=? AND owner_id=? AND valid_until > clock_timestamp()
                AND EXISTS (SELECT 1 FROM offer_ai_attempt WHERE id=attempt_id AND state='SUCCESS')
                """, score, ttlHours, retentionHours, lease.digest(), lease.owner()) == 1);
    }

    @Override
    public void release(Lease lease) {
        tx.executeWithoutResult(status -> db.update("""
                DELETE FROM offer_ai_cache c WHERE cache_key=? AND owner_id=? AND NOT %s
                """.formatted(UNRESOLVED), lease.digest(), lease.owner()));
    }

    @Scheduled(fixedDelayString = "PT1H", initialDelayString = "PT1M")
    public void purgeExpired() {
        db.update("""
                DELETE FROM offer_ai_cache WHERE cache_key IN (
                    SELECT cache_key FROM offer_ai_cache c WHERE delete_after <= now() AND NOT %s
                    ORDER BY delete_after LIMIT 1000 FOR UPDATE SKIP LOCKED)
                """.formatted(UNRESOLVED));
    }
}
