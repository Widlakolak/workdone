package com.workdone.backend.joboffer.ingestion.employer;

import com.workdone.backend.common.util.ProviderCallExecutor;
import com.workdone.backend.joboffer.ingestion.JobProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;

import static com.workdone.backend.joboffer.ingestion.employer.EmployerBoardRegistry.*;

public final class PostgresEmployerProbe {
    public static JobProvider fixture(RestClient.Builder builder, String config, JdbcTemplate jdbc,
                                      ProviderCallExecutor executor, Clock clock, URI origin) {
        return new EmployerCareersProvider(builder, config, new EmployerBoardPollStore(jdbc), executor, clock, origin);
    }

    public static void main(String[] args) throws Exception {
        var env = System.getenv();
        var source = new DriverManagerDataSource("jdbc:postgresql://" + env.get("DB_HOST") + ":"
                + env.get("DB_PORT") + "/" + env.get("DB_NAME"), env.get("DB_USERNAME"), env.get("DB_PASSWORD"));
        var jdbc = new JdbcTemplate(source);
        var polls = new EmployerBoardPollStore(jdbc);
        var group = IntStream.rangeClosed(1, 8).mapToObj(index -> board("fair-" + index, Ats.GREENHOUSE)).toList();
        var global = new Board("lever-global", Ats.LEVER, "Synthetic employer", "global", Region.GLOBAL, true, true, 120, 10);
        var europe = new Board("lever-eu", Ats.LEVER, "Synthetic employer", "europe", Region.EU, true, true, 120, 10);
        if (args.length > 0) {
            check(polls.reserve(group.getFirst()) == null && !polls.originReady(Origin.LEVER_GLOBAL)
                    && polls.originReady(Origin.LEVER_EU), "Persistent board or origin cooldown was lost after restart");
            check(jdbc.queryForObject("SELECT rotation_offset FROM employer_board_poll_window WHERE board_identity=?",
                    Integer.class, group.getFirst().identity()) == 10, "Rotation did not survive a fresh process");
            return;
        }

        check(polls.due(group.reversed()).equals(group), "New boards were not ordered by stable key");
        for (var board : group.subList(0, 6)) {
            var reservation = polls.reserve(board);
            check(reservation != null, "Due board was not reserved");
            if (board.equals(group.getFirst())) polls.succeeded(board, reservation, 10);
        }
        check(polls.due(group).equals(group.subList(6, 8)), "Unreserved boards did not get their turn");
        check(polls.reserve(group.getFirst()) == null, "Second caller bypassed the board cooldown");

        jdbc.update("UPDATE employer_board_poll_window SET next_at=statement_timestamp() - INTERVAL '1 second' WHERE board_identity IN (?, ?)",
                group.getFirst().identity(), group.get(1).identity());
        jdbc.update("""
                UPDATE employer_board_poll_window SET last_attempted_at=statement_timestamp() - INTERVAL '4 hours'
                WHERE board_identity=?
                """, group.get(1).identity());
        check(polls.due(group).equals(List.of(group.get(6), group.get(7), group.get(1), group.getFirst())),
                "Fair scheduling did not prefer never-attempted boards followed by oldest attempts");
        check(polls.reserve(group.getFirst()).offset() == 10, "The next poll did not reuse the saved rotation");

        var start = new CountDownLatch(1);
        var reservations = new ArrayList<java.util.concurrent.Future<EmployerBoardPollStore.Reservation>>();
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 2; i++) {
                reservations.add(workers.submit(() -> {
                    start.await();
                    return new EmployerBoardPollStore(jdbc).reserve(group.getLast());
                }));
            }
            start.countDown();
            int successes = 0;
            for (var reservation : reservations) if (reservation.get() != null) successes++;
            check(successes == 1, "Concurrent workers reserved the same board");
        }

        polls.defer(Origin.LEVER_GLOBAL, 14_400);
        polls.defer(Origin.LEVER_GLOBAL, 1);
        check(polls.due(List.of(global, europe)).equals(List.of(europe)) && polls.reserve(global) == null,
                "Origin cooldown did not isolate Lever EU");
        check(Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT next_at > statement_timestamp() + INTERVAL '230 minutes'
                FROM employer_origin_poll_window WHERE origin='LEVER_GLOBAL'
                """, Boolean.class)), "A shorter restriction replaced Retry-After");
        System.out.println("Employer PostgreSQL polling verified concurrent reservation, fairness, rotation and origin isolation.");
    }

    private static Board board(String key, Ats ats) {
        return new Board(key, ats, "Synthetic employer", key, null, true, true, 120, 10);
    }

    private static void check(boolean passed, String message) {
        if (!passed) throw new AssertionError(message);
    }
}
