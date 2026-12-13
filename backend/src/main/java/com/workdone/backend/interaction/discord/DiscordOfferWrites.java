package com.workdone.backend.interaction.discord;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.function.Supplier;

@Service
@Profile("!test")
class DiscordOfferWrites {
    private final JdbcTemplate jdbc;

    DiscordOfferWrites(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public <T> T once(String interactionId, Supplier<T> action) {
        if (jdbc.update("""
                INSERT INTO discord_offer_interaction(interaction_id) VALUES (?)
                ON CONFLICT DO NOTHING
                """, interactionId) == 0) return null;
        jdbc.update("DELETE FROM discord_offer_interaction WHERE expires_at <= statement_timestamp()");
        return action.get();
    }
}
