package com.workdone.backend.common.util;

import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.SqlArrayValue;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.Map;

@Component
@DependsOnDatabaseInitialization
@Profile("!test")
public class ProviderPollStore {
    private final JdbcTemplate jdbc;

    public ProviderPollStore(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public boolean reserve(String provider, Duration interval) {
        return jdbc.update("""
                INSERT INTO provider_poll_window (provider, next_at)
                VALUES (?, statement_timestamp() + (? * INTERVAL '1 second'))
                ON CONFLICT (provider) DO UPDATE SET next_at=EXCLUDED.next_at
                WHERE provider_poll_window.next_at <= statement_timestamp()
                """, provider, interval.toSeconds()) == 1;
    }

    public record SearchAttempt(String signature, Instant attemptedAt) {}

    public Map<String, SearchAttempt> searchAttempts(String provider) {
        var history = new HashMap<String, SearchAttempt>();
        jdbc.query("""
                SELECT slot.key, slot.value ->> 'signature',
                       (slot.value ->> 'attemptedAt')::timestamptz
                FROM provider_poll_window CROSS JOIN LATERAL jsonb_each(search_attempts) AS slot
                WHERE provider=?
                """, rs -> {
            history.put(rs.getString(1), new SearchAttempt(rs.getString(2),
                    rs.getObject(3, OffsetDateTime.class).toInstant()));
        }, provider);
        return history;
    }

    public void recordSearchAttempts(String provider, Map<String, String> attempts) {
        if (attempts.isEmpty()) return;
        var slots = attempts.keySet().toArray(String[]::new);
        var signatures = java.util.Arrays.stream(slots).map(attempts::get).toArray(String[]::new);
        jdbc.update("""
                INSERT INTO provider_poll_window (provider, next_at, search_attempts)
                SELECT ?, '-infinity'::timestamptz,
                       jsonb_object_agg(slot, jsonb_build_object('signature', signature, 'attemptedAt', statement_timestamp()))
                FROM unnest(?::text[], ?::text[]) AS attempted(slot, signature)
                ON CONFLICT (provider) DO UPDATE
                SET search_attempts=provider_poll_window.search_attempts || COALESCE((
                    SELECT jsonb_object_agg(incoming.key, incoming.value)
                    FROM jsonb_each(EXCLUDED.search_attempts) AS incoming
                    WHERE (provider_poll_window.search_attempts -> incoming.key ->> 'attemptedAt')::timestamptz IS NULL
                       OR (provider_poll_window.search_attempts -> incoming.key ->> 'attemptedAt')::timestamptz
                            <= (incoming.value ->> 'attemptedAt')::timestamptz
                ), '{}'::jsonb)
                """, provider, new SqlArrayValue("text", (Object[]) slots),
                new SqlArrayValue("text", (Object[]) signatures));
    }

    void defer(String provider, Long seconds) {
        jdbc.update("""
                UPDATE provider_poll_window SET next_at=GREATEST(next_at,
                    CASE WHEN CAST(? AS bigint) IS NULL THEN 'infinity'::timestamptz
                         ELSE statement_timestamp() + (? * INTERVAL '1 second') END)
                WHERE provider=?
                """, seconds, seconds, provider);
    }
}
