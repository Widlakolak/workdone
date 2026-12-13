package com.workdone.backend.ai.model;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.UUID;

@Service
@RequiredArgsConstructor
class OfferAiRelease {
    private final JdbcTemplate db;
    private final Clock clock;

    @Schema(name = "AiReleaseDecision", requiredProperties = {"confirmed", "expectedAttemptId", "expectedCacheKey", "reason"})
    record Decision(@Schema(allowableValues = "true") boolean confirmed, UUID expectedAttemptId,
                    @Schema(pattern = "^[a-f0-9]{64}$") String expectedCacheKey,
                    @Schema(minLength = 1, maxLength = 500) String reason) {
        void validate() {
            if (!confirmed || expectedAttemptId == null || expectedCacheKey == null
                    || !expectedCacheKey.matches("[a-f0-9]{64}") || reason == null || reason.isBlank()
                    || reason.length() > 500 || reason.chars().anyMatch(Character::isISOControl)) {
                throw new IllegalArgumentException();
            }
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, timeout = 3)
    public boolean release(UUID id, Decision decision) {
        decision.validate();
        if (!id.equals(decision.expectedAttemptId())) return false;

        // As in dispatch: account first, then cache, then attempt. Read the attempt
        // again after acquiring the account lock in case finish() won the race.
        var accounts = db.queryForList("""
                SELECT p.provider FROM offer_ai_account p
                JOIN offer_ai_attempt a USING (provider, account_scope)
                WHERE a.id=? FOR UPDATE OF p
                """, String.class, id);
        if (accounts.isEmpty()) return false;
        String key = decision.expectedCacheKey();
        var owners = db.queryForList("""
                SELECT owner_id FROM offer_ai_cache
                WHERE cache_key=? AND attempt_id=? AND owner_id IS NOT NULL AND valid_until <= clock_timestamp()
                FOR UPDATE
                """, UUID.class, key, id);
        if (owners.isEmpty()) return false;

        var now = clock.instant();
        var attempts = db.queryForList("""
                SELECT state FROM offer_ai_attempt
                WHERE id=? AND sent_at <= ? AND state IN ('SENDING','UNKNOWN')
                  AND NOT EXISTS (SELECT 1 FROM offer_ai_release WHERE attempt_id=?)
                FOR UPDATE
                """, String.class, id, Timestamp.from(now.minusSeconds(OfferAiBudget.RECOVERY_SECONDS)), id);
        if (attempts.isEmpty()) return false;

        // A crash may have left SENDING without another reservation to trigger recovery.
        if ("SENDING".equals(attempts.getFirst())) {
            db.update("""
                    UPDATE offer_ai_attempt SET state='UNKNOWN', finished_at=?, failure=state WHERE id=?
                    """, Timestamp.from(now), id);
        }
        db.update("""
                INSERT INTO offer_ai_release(attempt_id,cache_key,owner_id,previous_state,decided_by,reason)
                VALUES (?,?,?,?,'owner',?)
                """, id, key, owners.getFirst(), attempts.getFirst(), decision.reason().strip());
        if (db.update("""
                DELETE FROM offer_ai_cache WHERE cache_key=? AND attempt_id=? AND owner_id=?
                """, key, id, owners.getFirst()) != 1) throw new IllegalStateException();
        return true;
    }
}
