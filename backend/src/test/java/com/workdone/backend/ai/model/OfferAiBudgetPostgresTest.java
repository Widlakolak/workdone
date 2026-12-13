package com.workdone.backend.ai.model;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.workdone.backend.ai.model.OfferAiBudget.Policy;
import com.workdone.backend.ai.model.OfferAiClient.Id;
import com.workdone.backend.ai.storage.JdbcAiAnalysisCacheStore;
import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.joboffer.analysis.AiExecutionPolicy;
import com.workdone.backend.joboffer.analysis.OfferScoringResult.Reason;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.http.message.BasicClassicHttpResponse;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static com.workdone.backend.ai.model.OfferAiBudget.Pooling.ACCOUNT;
import static com.workdone.backend.ai.model.OfferAiBudget.Pooling.MODEL;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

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
        runs = new AiExecutionPolicy(new OfferAiProperties(List.of(), "10", null, null, null, null), env);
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
                  (SELECT jsonb_agg(h ORDER BY installed_rank) FROM flyway_schema_history h WHERE version NOT IN ('19','20','21')))::text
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

    private static JdbcAiAnalysisCacheStore cache() {
        return new JdbcAiAnalysisCacheStore(DB, new DataSourceTransactionManager(DB.getDataSource()), "168", "336");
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
        assertThat(store.sending(p, id, () -> true)).isTrue();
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
        assertThat(store.sending(p, id, () -> true)).isTrue();
        assertThat(store.sending(p, id, () -> true)).isFalse();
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

    private static Policy single(String account) {
        return new Policy(Id.GROQ, account, "m", MODEL, 1, 1, 1, 1, 20000, 20000);
    }

    @Test
    void routerSharesLimitAcrossModelsAndRestarts() {
        var first = new Policy(Id.OPENROUTER, "shared", "test/one:free", ACCOUNT, 2, 1, 1, 1, 200, 200);
        var second = new Policy(Id.OPENROUTER, "shared", "test/two:free", ACCOUNT, 2, 1, 1, 1, 200, 200);
        assertThat(store.reserve(first, runs.startRun(), 100).id()).isNotNull();
        assertThat(store(61).reserve(second, runs.startManualRun(), 1).denial()).isEqualTo(Reason.RPD);
        assertThat(store(61).inspect(second).reservedDaily()).isEqualTo(100);
    }

    @Test
    void onlyLaterVerificationUnblocksAccountWithoutResettingCooldownOrUsage() {
        var first = new Policy(Id.OPENROUTER, "blocked", "test/one:free", ACCOUNT, 5, 5, 5, 5, 500, 500);
        var other = new Policy(Id.OPENROUTER, "blocked", "test/two:free", ACCOUNT, 5, 5, 5, 5, 500, 500, NOW);
        var id = store.reserve(first, runs.startRun(), 100).id();
        var outstanding = store.reserve(other, runs.startRun(), 50).id();
        assertThat(store.sending(first, id, () -> true)).isTrue();
        store.finish(first, id, new OfferAiClient.Result(null, OfferAiClient.Failure.BILLING_BLOCKED,
                null, NOW.plusSeconds(3600), false, null));
        assertThat(store(1).sending(other, outstanding, () -> true)).isFalse();
        assertThat(store(86401).reserve(other, runs.startRun(), 1).denial()).isEqualTo(Reason.BILLING_BLOCKED);
        var verified = new Policy(Id.OPENROUTER, "blocked", "test/two:free", ACCOUNT,
                5, 5, 5, 5, 500, 500, NOW.plusSeconds(2));
        assertThat(store(5).reserve(verified, runs.startRun(), 1).denial()).isEqualTo(Reason.COOLDOWN);
        assertThat(store(3600).reserve(verified, runs.startRun(), 1).id()).isNotNull();
        assertThat(store(3600).inspect(verified).reservedDaily()).isEqualTo(151);
        assertThat(store(3600).block(other).reason()).isEqualTo(Reason.BILLING_BLOCKED);
        assertThat(state(id)).isEqualTo("ERROR");
    }

    @Test
    void retiredModelDoesNotLockOtherModelsOfAccount() {
        var first = new Policy(Id.GROQ, "retired", "one", ACCOUNT, 5, 5, 5, 5, 500, 500);
        var other = new Policy(Id.GROQ, "retired", "two", ACCOUNT, 5, 5, 5, 5, 500, 500);
        var id = store.reserve(first, runs.startRun(), 100).id();
        assertThat(store.sending(first, id, () -> true)).isTrue();
        store.finish(first, id, OfferAiClient.Result.failed(OfferAiClient.Failure.MODEL_UNAVAILABLE));
        assertThat(store(1).block(first).scope()).isEqualTo(MODEL);
        assertThat(store(1).reserve(other, runs.startRun(), 1).id()).isNotNull();
    }

    private static String state(UUID id) {
        return DB.queryForObject("SELECT state FROM offer_ai_attempt WHERE id=?", String.class, id);
    }

    @Test
    void dispatchAtSecond29GetsItsOwnRecoveryWindow() {
        var p = single("dispatch");
        var id = store.reserve(p, runs.startRun(), 100).id();
        assertThat(store(29).sending(p, id, () -> true)).isTrue();
        assertThat(store(58).reserve(p, runs.startRun(), 1).denial()).isEqualTo(Reason.RPM);
        assertThat(state(id)).isEqualTo("SENDING");
        assertThat(store(59).reserve(p, runs.startRun(), 1).denial()).isEqualTo(Reason.RPM);
        assertThat(state(id)).isEqualTo("UNKNOWN");
        assertThat(store(59).inspect(p).reservedDaily()).isEqualTo(100);
    }

    @Test
    void unsentReservationCannotBeSettledAfterRecovery() {
        var p = single("unsent");
        var id = store.reserve(p, runs.startRun(), 100).id();
        assertThat(store(30).reserve(p, runs.startRun(), 1).denial()).isEqualTo(Reason.RPM);
        assertThat(store(30).sending(p, id, () -> true)).isFalse();
        store(31).finish(p, id, new OfferAiClient.Result(80.0, null, 5, null, false, null));
        assertThat(state(id)).isEqualTo("UNKNOWN");
        assertThat(store(31).inspect(p).reservedDaily()).isEqualTo(100);
    }

    @Test
    void concurrentRecoveryAndRepeatedSettlementKeepOneChargeAndLongestCooldown() throws Exception {
        var p = single("recovery");
        var id = store.reserve(p, runs.startRun(), 100).id();
        assertThat(store.sending(p, id, () -> true)).isTrue();
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(8)) {
            var attempts = IntStream.range(0, 8).mapToObj(i -> pool.submit(() -> {
                start.await();
                return store(30).reserve(p, runs.startManualRun(), 1);
            })).toList();
            start.countDown();
            for (var attempt : attempts) assertThat(attempt.get().denial()).isEqualTo(Reason.RPM);
        }
        assertThat(state(id)).isEqualTo("UNKNOWN");
        var pending = new OfferAiClient.Result(null, OfferAiClient.Failure.TRANSIENT, null,
                NOW.plusSeconds(9000), true, null);
        var success = new OfferAiClient.Result(80.0, null, 35, NOW.plusSeconds(60), false, null);
        store(31).finish(p, id, pending);
        store(32).finish(p, id, success);
        store(33).finish(p, id, success);
        store(34).finish(p, id, pending);
        store(35).finish(p, id, new OfferAiClient.Result(90.0, null, 1, null, false, null));
        assertThat(state(id)).isEqualTo("SUCCESS");
        var snapshot = store(36).inspect(p);
        assertThat(snapshot.cooldownUntil()).isEqualTo(NOW.plusSeconds(9000));
        assertThat(snapshot.daily()).isOne();
        assertThat(snapshot.usedDaily()).isEqualTo(35);
        assertThat(snapshot.reservedDaily()).isZero();
    }

    @Test
    void late429AfterRecoveryPersistsResetAcrossRestart() throws Exception {
        var p = single("late429");
        var observed = new CompletableFuture<String>();
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenReturn(NOW);
        var liveStore = new OfferAiBudget(DB, new DataSourceTransactionManager(DB.getDataSource()), clock);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                when(clock.instant()).thenReturn(NOW.plusSeconds(30));
                liveStore.reserve(p, runs.startRun(), 1);
                when(clock.instant()).thenReturn(NOW.plusSeconds(31));
                observed.complete(DB.queryForObject(
                        "SELECT state FROM offer_ai_attempt WHERE account_scope=?", String.class, p.account()));
                exchange.getResponseHeaders().set("Retry-After", "3600");
                exchange.getResponseHeaders().set("x-ratelimit-reset-requests", "2h");
                exchange.sendResponseHeaders(429, -1);
            }
        });
        server.start();
        try (var transport = new OfferAiConfiguration(liveStore, clock, cache(), OfferAiFixtures.LOOPBACK).offerAiTransport()) {
            var client = new OfferAiClient(p, URI.create("http://127.0.0.1:" + server.getAddress().getPort()),
                    "fixture-credential", transport, new ObjectMapper(), liveStore, clock, cache(), OfferAiFixtures.direct(NOW));
            var result = client.analyze(JobOfferRecord.builder().title("fixture").build(), runs.startRun());
            assertThat(observed.get(1, TimeUnit.SECONDS)).isEqualTo("UNKNOWN");
            assertThat(result.failure()).isEqualTo(OfferAiClient.Failure.RATE_LIMITED);
            assertThat(store(7230).reserve(p, runs.startRun(), 1).denial()).isEqualTo(Reason.COOLDOWN);
            assertThat(store(7231).reserve(p, runs.startRun(), 1).denial()).isEqualTo(Reason.RPD);
            assertThat(store(7231).inspect(p).reservedDaily()).isPositive();
            assertThat(DB.queryForObject("SELECT state FROM offer_ai_attempt WHERE account_scope=?",
                    String.class, p.account())).isEqualTo("ERROR");
        } finally {
            server.stop(0);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void retryAfterSurvives503BodyTimeoutOrTruncation(boolean timeout) throws Exception {
        var p = single("broken-body-" + timeout);
        var release = new CountDownLatch(1);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                exchange.getResponseHeaders().set("Retry-After", "14400");
                exchange.sendResponseHeaders(503, 128);
                exchange.getResponseBody().write(1);
                exchange.getResponseBody().flush();
                if (timeout) release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        try (var transport = new OfferAiConfiguration(store, clock, cache(), OfferAiFixtures.LOOPBACK).offerAiTransport()) {
            var client = new OfferAiClient(p, URI.create("http://127.0.0.1:" + server.getAddress().getPort()),
                    "fixture-credential", transport, new ObjectMapper(), store, clock, cache(), OfferAiFixtures.direct(NOW));
            var result = client.analyze(JobOfferRecord.builder().title("fixture").build(), runs.startRun());
            assertThat(result.unknown()).isTrue();
            assertThat(result.cooldownUntil()).isEqualTo(NOW.plusSeconds(14400));
            assertThat(store(14399).reserve(p, runs.startRun(), 1).denial()).isEqualTo(Reason.COOLDOWN);
            assertThat(store(14400).inspect(p).cooldownUntil()).isNull();
            assertThat(store(14400).inspect(p).reservedDaily()).isPositive();
        } finally {
            release.countDown();
            server.stop(0);
        }
    }

    @Test
    void cancellationPersistsHeadersBeforeLateBodySettlesUsage() throws Exception {
        var p = single("cancel");
        var reading = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var transport = mock(CloseableHttpClient.class);
        var response = new BasicClassicHttpResponse(200);
        response.addHeader("x-ratelimit-remaining-tokens", "0");
        response.addHeader("x-ratelimit-reset-tokens", "1h");
        var entity = mock(HttpEntity.class);
        response.setEntity(entity);
        when(transport.executeOpen(any(), any(), any())).thenReturn(response);
        when(entity.getContent()).thenAnswer(call -> {
            reading.countDown();
            if (!release.await(10, TimeUnit.SECONDS)) throw new IOException("Fixture timed out");
            return new ByteArrayInputStream(new ObjectMapper().writeValueAsBytes(Map.of(
                    "choices", List.of(Map.of("message", Map.of("content", "{\"score\":85,\"explanation\":\"ok\"}"))),
                    "usage", Map.of("total_tokens", 27))));
        });
        var client = new OfferAiClient(p, URI.create("http://127.0.0.1"), "fixture-credential", transport,
                new ObjectMapper(), store, Clock.fixed(NOW, ZoneOffset.UTC), cache(), OfferAiFixtures.direct(NOW));
        var task = new FutureTask<>(() -> client.analyze(JobOfferRecord.builder().title("fixture").build(),
                runs.startRun()));
        var caller = Thread.ofVirtual().start(task);
        try {
            assertThat(reading.await(4, TimeUnit.SECONDS)).isTrue();
            caller.interrupt();
            assertThat(task.get(3, TimeUnit.SECONDS).failure()).isEqualTo(OfferAiClient.Failure.INTERRUPTED);
            var pending = store(1).inspect(p);
            assertThat(pending.cooldownUntil()).isEqualTo(NOW.plusSeconds(3600));
            assertThat(pending.reservedDaily()).isPositive();
            assertThat(pending.usedDaily()).isZero();
        } finally {
            release.countDown();
        }
        await().atMost(5, TimeUnit.SECONDS).untilAsserted(() -> {
            var settled = store(2).inspect(p);
            assertThat(settled.usedDaily()).isEqualTo(27);
            assertThat(settled.reservedDaily()).isZero();
            assertThat(settled.daily()).isOne();
            assertThat(settled.cooldownUntil()).isEqualTo(NOW.plusSeconds(3600));
        });
        var late = client.analyze(JobOfferRecord.builder().title("fixture").build(), runs.startRun());
        assertThat(late.skipped()).isEqualTo(Reason.CACHE_IN_FLIGHT);
        assertThat(client.metrics().saved.sum()).isZero();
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
        var config = new OfferAiConfiguration(store, Clock.fixed(NOW, ZoneOffset.UTC), cache(), OfferAiFixtures.LOOPBACK);
        try (var transport = config.offerAiTransport()) {
            java.util.function.IntFunction<OfferAiClient> restart = seconds -> new OfferAiClient(p, uri, "fixture-credential",
                    transport, new ObjectMapper(), store(seconds), Clock.fixed(NOW.plusSeconds(seconds), ZoneOffset.UTC), cache(), OfferAiFixtures.direct(NOW));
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
            var cachedRun = runs.startRun();
            assertThat(restart.apply(7201).analyze(offer, cachedRun).cached()).isTrue();
            assertThat(cachedRun.attempts()).isZero();
            assertThat(client.analyze(offer.withTitle("another"), runs.startRun()).unknown()).isTrue();
            assertThat(restart.apply(7210).analyze(offer.withTitle("another"), runs.startRun()).skipped())
                    .isEqualTo(Reason.CACHE_IN_FLIGHT);
            assertThat(client.snapshot().reservedDaily()).isEqualTo(2 * held);
            assertThat(restart.apply(7210).analyze(offer.withTitle("changed"), runs.startRun()).skipped()).isEqualTo(Reason.RPD);
            assertThat(calls.get()).isEqualTo(3);
        } finally {
            release.countDown();
            server.stop(0);
        }
    }
}
