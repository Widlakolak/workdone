package com.workdone.backend.common.util;

import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;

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

    void defer(String provider, Long seconds) {
        jdbc.update("""
                UPDATE provider_poll_window SET next_at=GREATEST(next_at,
                    CASE WHEN CAST(? AS bigint) IS NULL THEN 'infinity'::timestamptz
                         ELSE statement_timestamp() + (? * INTERVAL '1 second') END)
                WHERE provider=?
                """, seconds, seconds, provider);
    }
}
