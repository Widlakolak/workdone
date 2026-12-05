package com.workdone.backend.joboffer.ingestion.employer;

import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.OffsetDateTime;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.workdone.backend.joboffer.ingestion.employer.EmployerBoardRegistry.*;

@Component
@DependsOnDatabaseInitialization
class EmployerBoardPollStore {
    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate named;

    EmployerBoardPollStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        this.named = new NamedParameterJdbcTemplate(jdbc);
    }

    List<Board> due(List<Board> boards) {
        if (boards.isEmpty()) return List.of();
        var state = new HashMap<String, PollState>();
        named.query("""
                SELECT board_identity, last_attempted_at, next_at <= statement_timestamp() AS due
                FROM employer_board_poll_window WHERE board_identity IN (:identities)
                """, Map.of("identities", boards.stream().map(Board::identity).toList()), rs -> {
            state.put(rs.getString(1), new PollState(rs.getObject(2, OffsetDateTime.class), rs.getBoolean(3)));
        });
        var blocked = jdbc.queryForList("""
                SELECT origin FROM employer_origin_poll_window WHERE next_at > statement_timestamp()
                """, String.class);
        return boards.stream().filter(board -> !blocked.contains(board.origin().name()))
                .filter(board -> !state.containsKey(board.identity()) || state.get(board.identity()).due())
                .sorted(Comparator.comparing((Board board) -> {
                    var existing = state.get(board.identity());
                    return existing == null ? null : existing.attempted();
                }, Comparator.nullsFirst(Comparator.naturalOrder())).thenComparing(Board::key))
                .toList();
    }

    Reservation reserve(Board board) {
        return jdbc.query("""
                INSERT INTO employer_board_poll_window (board_identity, next_at, last_attempted_at)
                SELECT ?, statement_timestamp() + (? * INTERVAL '1 minute'), statement_timestamp()
                WHERE NOT EXISTS (SELECT 1 FROM employer_origin_poll_window
                                  WHERE origin=? AND next_at > statement_timestamp())
                ON CONFLICT (board_identity) DO UPDATE SET
                    next_at=EXCLUDED.next_at, last_attempted_at=EXCLUDED.last_attempted_at
                WHERE employer_board_poll_window.next_at <= statement_timestamp()
                RETURNING last_attempted_at, rotation_offset
                """, (rs, row) -> new Reservation(rs.getObject(1, OffsetDateTime.class), rs.getInt(2)),
                board.identity(), board.intervalMinutes(), board.origin().name()).stream().findFirst().orElse(null);
    }

    boolean originReady(Origin origin) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT NOT EXISTS (SELECT 1 FROM employer_origin_poll_window WHERE origin=? AND next_at > statement_timestamp())
                """, Boolean.class, origin.name()));
    }

    void defer(Origin origin, long seconds) {
        jdbc.update("""
                INSERT INTO employer_origin_poll_window (origin, next_at)
                VALUES (?, CASE WHEN ? THEN 'infinity'::timestamptz ELSE statement_timestamp() + (? * INTERVAL '1 second') END)
                ON CONFLICT (origin) DO UPDATE SET next_at=GREATEST(employer_origin_poll_window.next_at, EXCLUDED.next_at)
                """, origin.name(), seconds == Long.MAX_VALUE, seconds == Long.MAX_VALUE ? 0L : seconds);
    }

    void succeeded(Board board, Reservation reservation, int nextOffset) {
        jdbc.update("""
                UPDATE employer_board_poll_window SET last_success_at=statement_timestamp(), rotation_offset=?
                WHERE board_identity=? AND last_attempted_at=?
                """, nextOffset, board.identity(), reservation.attempted());
    }

    record Reservation(OffsetDateTime attempted, int offset) {}
    private record PollState(OffsetDateTime attempted, boolean due) {}
}
