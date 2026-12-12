package com.workdone.backend.ai.model;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.workdone.backend.ai.model.OfferAiBudget.Policy;
import com.workdone.backend.ai.model.OfferAiClient.Id;
import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.joboffer.analysis.AiExecutionPolicy;
import com.workdone.backend.joboffer.analysis.OfferScoringResult.Reason;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static com.workdone.backend.ai.model.OfferAiBudget.Pooling.ACCOUNT;
import static com.workdone.backend.ai.model.OfferAiBudget.Pooling.MODEL;
import static org.assertj.core.api.Assertions.assertThat;

@Tag("ai-postgres")
class OfferAiBudgetPostgresTest {
    private static final String DATABASE = "budget_" + UUID.randomUUID().toString().replace("-", "");
    private static final JdbcTemplate ADMIN = new JdbcTemplate(source("postgres"));
    private static final JdbcTemplate DB = new JdbcTemplate(source(DATABASE));
    private static final Instant NOW = Instant.parse("2026-01-01T23:59:50Z");
    private static String before;
    private final AiExecutionPolicy runs;
    private final OfferAiBudget store = store(0);

    OfferAiBudgetPostgresTest() {
        var env = new MockEnvironment();
        env.setActiveProfiles("offer-ai-experiment");
        runs = new AiExecutionPolicy(new OfferAiProperties(List.of(), "10", null, null, null), env);
    }

    private static DriverManagerDataSource source(String database) {
        return new DriverManagerDataSource("jdbc:postgresql://127.0.0.1:55439/" + database, "postgres", "fixture");
    }

    @BeforeAll
    static void migrate() {
        ADMIN.execute("CREATE DATABASE " + DATABASE);
        Flyway.configure().dataSource(DB.getDataSource()).target("18").load().migrate();
        DB.update("INSERT INTO ai_analysis_cache(fingerprint, ai_score) VALUES ('fixture', 71)");
        DB.update("""
                INSERT INTO semantic_embedding_cache VALUES
                (repeat('a',64),repeat('b',64),'QUERY',array_fill(1::real, ARRAY[384])::vector,5,false,now())
                """);
        before = baseline();
        Flyway.configure().dataSource(DB.getDataSource()).load().migrate();
    }

    private static String baseline() {
        return DB.queryForObject("""
                SELECT jsonb_build_array((SELECT jsonb_agg(a) FROM ai_analysis_cache a),
                  (SELECT jsonb_agg(s) FROM semantic_embedding_cache s),
                  (SELECT jsonb_agg(h ORDER BY installed_rank) FROM flyway_schema_history h WHERE version <> '19'))::text
                """, String.class);
    }

    @AfterAll
    static void cleanup() {
        ADMIN.execute("DROP DATABASE " + DATABASE);
    }

    @Test
    void migrationPreservesV18RowsAndHistory() {
        assertThat(baseline()).isEqualTo(before);
        assertThat(Flyway.configure().dataSource(DB.getDataSource()).load().migrate().migrationsExecuted).isZero();
    }

    private static OfferAiBudget store(int seconds) {
        return new OfferAiBudget(DB, new DataSourceTransactionManager(DB.getDataSource()),
                Clock.fixed(NOW.plusSeconds(seconds), ZoneOffset.UTC));
    }

    @Test
    void independentTransactionsCannotOverbookSharedPool() throws Exception {
        var p = new Policy(Id.GROQ, "race", "m", ACCOUNT, 8, 80, 60, 20, 800, 8000);
        var start = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(16)) {
            var results = IntStream.range(0, 32).mapToObj(i -> workers.submit(() -> {
                start.await();
                return store(0).reserve(p, i % 2 == 0 ? runs.startRun() : runs.startManualRun(), 100);
            })).toList();
            start.countDown();
            int accepted = 0;
            for (var result : results) {
                var reservation = result.get();
                if (reservation.id() != null) accepted++;
                else assertThat(reservation.denial()).isEqualTo(Reason.RPM);
            }
            assertThat(accepted).isEqualTo(8);
        }
        assertThat(store(0).inspect(p).reservedMinute()).isEqualTo(800);
        assertThat(store(59).reserve(p, runs.startRun(), 1).denial()).isEqualTo(Reason.RPM);
        assertThat(store(60).reserve(p, runs.startRun(), 1).id()).isNotNull();
    }

    @Test
    void dailySubLimitsAndTotalSurviveMidnightAndRestart() {
        var p = new Policy(Id.OPENAI, "daily", "m", MODEL, 10, 2, 1, 2, 1000, 1000);
        assertThat(store.reserve(p, runs.startRun(), 1).id()).isNotNull();
        assertThat(store(60).reserve(p, runs.startRun(), 1).denial()).isEqualTo(Reason.AUTOMATIC_LIMIT);
        assertThat(store(60).reserve(p, runs.startManualRun(), 1).id()).isNotNull();
        assertThat(store(86399).reserve(p, runs.startManualRun(), 1).denial()).isEqualTo(Reason.RPD);
        assertThat(store(86400).reserve(p, runs.startRun(), 1).id()).isNotNull();
        assertThat(store(86400).inspect(p).manual()).isOne();
        var manual = new Policy(Id.OPENAI, "daily", "m2", MODEL, 10, 3, 2, 1, 1000, 1000);
        assertThat(store.reserve(manual, runs.startManualRun(), 1).id()).isNotNull();
        assertThat(store.reserve(manual, runs.startManualRun(), 1).denial()).isEqualTo(Reason.MANUAL_LIMIT);
    }

    @Test
    void sharedModeCannotBeBypassedAndHigherUsageBlocksNextReservation() {
        var p = new Policy(Id.GROQ, "shared", "one", ACCOUNT, 10, 10, 10, 10, 200, 200);
        var other = new Policy(Id.GROQ, "shared", "two", ACCOUNT, 10, 10, 10, 10, 200, 200);
        var id = store.reserve(p, runs.startRun(), 100).id();
        assertThat(store.sending(p, id)).isTrue();
        store.finish(p, id, new OfferAiClient.Result(80.0, null, 210, null, false, null));
        assertThat(store(0).reserve(other, runs.startManualRun(), 1).denial()).isEqualTo(Reason.TPM);
        assertThat(store(60).reserve(other, runs.startManualRun(), 1).denial()).isEqualTo(Reason.TPD);
        var conflict = new Policy(Id.GROQ, "shared", "two", MODEL, 10, 10, 10, 10, 200, 200);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> store.reserve(conflict, runs.startRun(), 1))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void tokenEdgesAndAbandonedSendStayCharged() {
        var p = new Policy(Id.GROQ, "tokens", "a", MODEL, 10, 10, 10, 10, 100, 150);
        var id = store.reserve(p, runs.startRun(), 100).id();
        assertThat(store.sending(p, id)).isTrue();
        assertThat(store.sending(p, id)).isFalse();
        assertThat(store(59).reserve(p, runs.startRun(), 1).denial()).isEqualTo(Reason.TPM);
        assertThat(DB.queryForObject("SELECT state FROM offer_ai_attempt WHERE id=?", String.class, id))
                .isEqualTo("UNKNOWN");
        assertThat(store(60).reserve(p, runs.startRun(), 51).denial()).isEqualTo(Reason.TPD);
        assertThat(store(60).reserve(p, runs.startRun(), 50).id()).isNotNull();
        assertThat(store(60).inspect(p).remainingTokensDaily()).isZero();
        assertThat(store(86400).inspect(p).remainingTokensDaily()).isEqualTo(100);
    }

    @Test
    void isolatedKeysAndAccountWidePooling() {
        for (var mode : OfferAiBudget.Pooling.values()) {
            String scope = "fixture-" + mode;
            var a = new Policy(Id.GROQ, scope, "a", mode, 1, 2, 2, 2, 100, 100);
            var b = new Policy(Id.GROQ, scope, "b", mode, 1, 2, 2, 2, 100, 100);
            assertThat(store.reserve(a, runs.startRun(), 1).id()).isNotNull();
            assertThat(store.inspect(b).daily()).isEqualTo(mode == ACCOUNT ? 1 : 0);
            assertThat(store.inspect(new Policy(Id.GEMINI, scope, "a", mode, 1, 2, 2, 2, 100, 100)).daily()).isZero();
            assertThat(store.inspect(new Policy(Id.GROQ, scope + "2", "a", mode, 1, 2, 2, 2, 100, 100)).daily()).isZero();
        }
    }

    @Test
    void realHttpBoundaryAndPersistentCooldown() throws Exception {
        var p = new Policy(Id.GROQ, "http", "m", MODEL, 3, 3, 3, 3, 20000, 20000);
        var calls = new AtomicInteger();
        var release = new CountDownLatch(1);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                switch (calls.incrementAndGet()) {
                    case 1 -> {
                        exchange.getResponseHeaders().set("Retry-After", "7200");
                        exchange.sendResponseHeaders(429, -1);
                    }
                    case 2 -> {
                        byte[] body = new ObjectMapper().writeValueAsBytes(java.util.Map.of(
                                "choices", List.of(java.util.Map.of("message", java.util.Map.of("content",
                                        "{\"score\":85,\"explanation\":\"ok\"}"))),
                                "usage", java.util.Map.of("total_tokens", 25)));
                        exchange.sendResponseHeaders(200, body.length);
                        exchange.getResponseBody().write(body);
                    }
                    default -> release.await(10, TimeUnit.SECONDS);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        URI uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        var offer = JobOfferRecord.builder().title("fixture").build();
        var config = new OfferAiConfiguration(store, Clock.fixed(NOW, ZoneOffset.UTC));
        try (var transport = config.offerAiTransport()) {
            java.util.function.IntFunction<OfferAiClient> restart = seconds -> new OfferAiClient(p, uri, "fixture",
                    transport, new ObjectMapper(), store(seconds), Clock.fixed(NOW.plusSeconds(seconds), ZoneOffset.UTC));
            var outer = new TransactionTemplate(new DataSourceTransactionManager(DB.getDataSource()));
            outer.executeWithoutResult(status -> assertThat(restart.apply(0).analyze(offer, runs.startRun()).skipped())
                    .isEqualTo(Reason.BUDGET_UNAVAILABLE));
            assertThat(calls.get()).isZero();
            assertThat(restart.apply(0).analyze(offer, runs.startRun()).failure()).isEqualTo(OfferAiClient.Failure.RATE_LIMITED);
            assertThat(restart.apply(7199).analyze(offer, runs.startRun()).skipped()).isEqualTo(Reason.COOLDOWN);
            assertThat(calls.get()).isOne();
            long held = store.inspect(p).reservedDaily();
            assertThat(held).isGreaterThan(256);
            var client = restart.apply(7200);
            assertThat(client.analyze(offer, runs.startManualRun()).score()).isEqualTo(85);
            assertThat(client.snapshot().usedDaily()).isEqualTo(25);
            assertThat(client.snapshot().reservedDaily()).isEqualTo(held);
            assertThat(client.analyze(offer, runs.startRun()).unknown()).isTrue();
            assertThat(client.snapshot().reservedDaily()).isEqualTo(2 * held);
            assertThat(restart.apply(7210).analyze(offer, runs.startRun()).skipped()).isEqualTo(Reason.RPD);
            assertThat(calls.get()).isEqualTo(3);
        } finally {
            release.countDown();
            server.stop(0);
        }
    }
}
