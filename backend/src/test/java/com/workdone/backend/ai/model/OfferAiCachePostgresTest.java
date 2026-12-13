package com.workdone.backend.ai.model;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.workdone.backend.ai.model.OfferAiBudget.Policy;
import com.workdone.backend.ai.model.OfferAiClient.Id;
import com.workdone.backend.ai.storage.AiAnalysisCacheStore.Key;
import com.workdone.backend.ai.storage.JdbcAiAnalysisCacheStore;
import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.joboffer.analysis.AiExecutionPolicy;
import com.workdone.backend.joboffer.analysis.OfferScoringResult.Reason;
import com.workdone.backend.joboffer.analysis.OfferScoringResult.Status;
import com.workdone.backend.joboffer.analysis.OfferScoringService;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.env.MockEnvironment;

import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static com.workdone.backend.ai.storage.AiAnalysisCacheStore.State.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Tag("ai-postgres")
class OfferAiCachePostgresTest {
    private static final String NAME = "cache_" + UUID.randomUUID().toString().replace("-", "");
    private static final JdbcTemplate ADMIN = db("postgres");
    private static final JdbcTemplate DB = db(NAME);
    private static final Clock CLOCK = Clock.systemUTC();
    private static final JobOfferRecord OFFER = JobOfferRecord.builder().id("fixture").title("Java 21")
            .rawDescription("<p>Spring Boot 3.2</p>").sourcePlatform("first").fingerprint("fixture").build();
    private final Policy policy = new Policy(Id.GROQ, UUID.randomUUID().toString(), "model",
            OfferAiBudget.Pooling.ACCOUNT, 8, 80, 60, 20, 100000, 100000);
    private final AtomicInteger calls = new AtomicInteger();
    private final CountDownLatch received = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private volatile int status = 200;
    private volatile boolean block;
    private HttpServer server;
    private URI base;
    private CloseableHttpClient transport;
    private AiExecutionPolicy runs;

    private static JdbcTemplate db(String database) {
        return new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:postgresql://127.0.0.1:55439/" + database, "postgres", "fixture"));
    }

    @BeforeAll
    static void migrateFromV19() {
        ADMIN.execute("CREATE DATABASE " + NAME);
        Flyway.configure().dataSource(DB.getDataSource()).target("19").load().migrate();
        DB.update("INSERT INTO ai_analysis_cache VALUES ('fixture', 99, 'legacy', 'model', now())");
        DB.update("INSERT INTO offer_ai_account VALUES ('GROQ', 'legacy', 'ACCOUNT')");
        DB.update("""
                INSERT INTO offer_ai_attempt(id,provider,account_scope,model,manual,reserved_at,state,reserved_tokens)
                VALUES (gen_random_uuid(),'GROQ','legacy','model',false,now(),'RESERVED',42)
                """);
        String before = history();
        assertThat(Flyway.configure().dataSource(DB.getDataSource()).target("20").load().migrate().migrationsExecuted).isOne();
        assertThat(history()).isEqualTo(before);
        Flyway.configure().dataSource(DB.getDataSource()).load().migrate();
        assertThat(DB.queryForObject("SELECT count(*) FROM offer_ai_cache", Integer.class)).isZero();
    }

    private static String history() {
        return DB.queryForObject("""
                SELECT jsonb_build_array((SELECT jsonb_agg(c) FROM ai_analysis_cache c),
                  (SELECT jsonb_agg(a) FROM offer_ai_attempt a),
                  (SELECT jsonb_agg(p) FROM offer_ai_account p),
                  (SELECT jsonb_agg(h ORDER BY installed_rank) FROM flyway_schema_history h WHERE version <> '20'))::text
                """, String.class);
    }

    @AfterAll
    static void dropDatabase() {
        ADMIN.execute("DROP DATABASE " + NAME);
    }

    private JdbcAiAnalysisCacheStore cache() {
        var jdbc = new JdbcTemplate(DB.getDataSource());
        return new JdbcAiAnalysisCacheStore(jdbc, new DataSourceTransactionManager(jdbc.getDataSource()), "2", "4");
    }

    private OfferAiBudget budget() {
        var jdbc = new JdbcTemplate(DB.getDataSource());
        return new OfferAiBudget(jdbc, new DataSourceTransactionManager(jdbc.getDataSource()), CLOCK);
    }

    private OfferAiClient client() {
        return new OfferAiClient(policy, base, "synthetic-key", transport, new ObjectMapper(), budget(), CLOCK, cache(), OfferAiFixtures.direct(CLOCK.instant()));
    }

    @BeforeEach
    void start() throws Exception {
        var env = new MockEnvironment();
        env.setActiveProfiles("offer-ai-experiment");
        runs = new AiExecutionPolicy(new OfferAiProperties(List.of(), "1", null, null, null, null), env);
        transport = new OfferAiConfiguration(budget(), CLOCK, cache(), OfferAiFixtures.LOOPBACK).offerAiTransport();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                calls.incrementAndGet();
                received.countDown();
                if (block) release.await(8, TimeUnit.SECONDS);
                byte[] body = """
                        {"choices":[{"message":{"content":"{\\"score\\":73,\\"explanation\\":\\"synthetic\\"}"}}],
                         "usage":{"total_tokens":17}}
                        """.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                if (exchange.getRequestURI().getPath().endsWith(":generateContent")) {
                    body = """
                            {"candidates":[{"content":{"parts":[{"text":"{\\"score\\":81,\\"explanation\\":\\"synthetic\\"}"}]}}]}
                            """.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                }
                if (status == 0) return; // lost response after reading the POST
                if (status == 200) {
                    exchange.sendResponseHeaders(status, body.length);
                    exchange.getResponseBody().write(body);
                } else if (status == 201) {
                    exchange.sendResponseHeaders(status, 1);
                    exchange.getResponseBody().write('{');
                } else exchange.sendResponseHeaders(status, -1);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        base = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }

    @AfterEach
    void stop() throws Exception {
        release.countDown();
        server.stop(0);
        transport.close();
    }

    @Test
    void diagnosticsDoNotContactProviderAndOnlyProcessCountersAndQuarantineRestart() {
        String prefix = "workdone.ai.offer-analysis.";
        String groq = prefix + "groq.";
        var application = new ApplicationContextRunner()
                .withBean("fixtureEndpoints", OfferAiEndpoints.class, () -> OfferAiFixtures.LOOPBACK,
                        bean -> bean.setPrimary(true))
                .withUserConfiguration(AiConfig.class, OfferAiConfiguration.class, AiExecutionPolicy.class, OfferAiDiagnostics.class)
                .withBean(Clock.class, () -> CLOCK)
                .withBean(JdbcTemplate.class, () -> DB)
                .withBean(OfferAiBudget.class, this::budget)
                .withBean(JdbcAiAnalysisCacheStore.class, this::cache)
                .withPropertyValues("spring.profiles.active=offer-ai-experiment", prefix + "max-attempts=1",
                        groq + "enabled=true", groq + "no-cost-confirmed=true", groq + "base-url=" + base,
                        groq + "paid-overages-blocked=true",
                        groq + "no-cost-verified-at=" + CLOCK.instant().truncatedTo(java.time.temporal.ChronoUnit.SECONDS),
                        groq + "no-cost-valid-until=" + CLOCK.instant().plusSeconds(3600).truncatedTo(java.time.temporal.ChronoUnit.SECONDS),
                        groq + "no-cost-binding=GROQ|" + policy.account() + "|model|" + base + "|direct-v1",
                        groq + "model=model", groq + "confirmed-model=model", groq + "api-key=synthetic-key",
                        groq + "account-scope=" + policy.account(), groq + "pooling=ACCOUNT",
                        groq + "rpm=8", groq + "rpd=80", groq + "automatic-daily=60", groq + "manual-daily=20",
                        groq + "tpm=100000", groq + "tpd=100000");
        application.run(context -> {
            var diagnostics = context.getBean(OfferAiDiagnostics.class);
            assertThat(diagnostics.status().providers().getFirst().unavailableReasons()).isEmpty();
            assertThat(diagnostics.budgets().pools().getFirst().usage().daily()).isZero();
            assertThat(diagnostics.cache().process().get(Id.GROQ).hitRate()).isNull();
            diagnostics.attempts(null, null, null, null, null, null, null, 10);
            diagnostics.unresolved(null, 10);
            assertThat(calls.get()).isZero();
            var scorer = context.getBean(OfferScoringService.class);
            assertThat(scorer.score(OFFER, runs.startRun()).status()).isEqualTo(Status.AI);
            assertThat(diagnostics.cache().process().get(Id.GROQ).saved()).isOne();
            status = 401;
            assertThat(scorer.score(OFFER.withTitle("Other"), runs.startRun()).reason()).isEqualTo(Reason.AUTHENTICATION_FAILED);
            assertThat(diagnostics.status().providers().getFirst().quarantined()).isTrue();
            assertThat(calls.get()).isEqualTo(2);
        });
        application.run(context -> {
            var diagnostics = context.getBean(OfferAiDiagnostics.class);
            assertThat(diagnostics.status().providers().getFirst().quarantined()).isFalse();
            assertThat(diagnostics.cache().process().get(Id.GROQ).saved()).isZero();
            assertThat(diagnostics.budgets().pools().getFirst().usage().daily()).isEqualTo(2);
            assertThat(diagnostics.status().providers().getFirst().accessBlock().scope()).isEqualTo(OfferAiBudget.Pooling.ACCOUNT);
            assertThat(context.getBean(OfferScoringService.class).score(OFFER, runs.startRun()).reason())
                    .isEqualTo(Reason.AUTHENTICATION_FAILED);
            assertThat(diagnostics.cache().process().get(Id.GROQ).hitRate()).isNull();
        });
        application.withPropertyValues(prefix + "max-attempts=0").run(context -> {
            var diagnostics = context.getBean(OfferAiDiagnostics.class);
            assertThat(diagnostics.status().providers().getFirst().unavailableReasons()).containsExactly("NO_RUN_BUDGET", "AUTHENTICATION_FAILED");
            assertThat(diagnostics.budgets().pools().getFirst().usage().daily()).isEqualTo(2);
        });
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void http402BlocksWarmCacheAndNewRequestsAfterRestart() {
        assertThat(client().analyze(OFFER, runs.startRun()).score()).isEqualTo(73);
        status = 402;
        assertThat(client().analyze(OFFER.withTitle("another"), runs.startRun()).failure())
                .isEqualTo(OfferAiClient.Failure.BILLING_BLOCKED);
        var restarted = client();
        assertThat(restarted.analyze(OFFER, runs.startRun()).skipped()).isEqualTo(Reason.BILLING_BLOCKED);
        assertThat(restarted.metrics().count(CACHE_HIT)).isZero();
        assertThat(restarted.snapshot().daily()).isEqualTo(2);
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void restartAndEquivalentSourceReuseOnlyVerifiedScoreEvenWhenRunIsSpent() {
        var run = runs.startRun();
        var first = client();
        assertThat(new OfferScoringService(List.of(first)).score(OFFER, run).status()).isEqualTo(Status.AI);
        assertThat(first.metrics().saved.sum()).isOne();
        var restarted = client();
        var scorer = new OfferScoringService(List.of(restarted));
        var equivalent = OFFER.withId("other").withSourcePlatform("second").withFingerprint("different")
                .withRawDescription(" Spring\u00a0  Boot 3.2 ");
        assertThat(scorer.score(equivalent, run).status()).isEqualTo(Status.CACHE);
        var manual = runs.startManualRun();
        assertThat(scorer.score(equivalent, manual).score()).isEqualTo(73);
        assertThat(manual.attempts()).isZero();
        assertThat(calls.get()).isOne();
        assertThat(restarted.snapshot().daily()).isOne();
        assertThat(restarted.snapshot().usedDaily()).isEqualTo(17);
        assertThat(restarted.metrics().avoidedHttp()).isEqualTo(2);
        assertThat(DB.queryForObject("""
                SELECT to_jsonb(c)::text FROM offer_ai_cache c JOIN offer_ai_attempt a ON a.id=c.attempt_id
                WHERE a.account_scope=?
                """, String.class, policy.account())).doesNotContain("Spring", "synthetic", "Java", "127.0.0.1");
        assertThat(scorer.score(OFFER.withTitle("Java 22"), manual).status()).isEqualTo(Status.AI);
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void independentInstancesDoNotWaitForHttpOrSpendAnotherReservation() throws Exception {
        block = true;
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = pool.submit(() -> client().analyze(OFFER, runs.startRun()));
            try {
                assertThat(received.await(3, TimeUnit.SECONDS)).isTrue();
                var second = client();
                var run = runs.startRun();
                assertThat(second.analyze(OFFER, run).skipped()).isEqualTo(Reason.CACHE_IN_FLIGHT);
                assertThat(second.metrics().count(CACHE_IN_FLIGHT)).isOne();
                assertThat(run.attempts()).isZero();
                assertThat(second.snapshot().daily()).isOne();
            } finally {
                release.countDown();
            }
            assertThat(first.get().score()).isEqualTo(73);
            assertThat(calls.get()).isOne();
        }
    }

    private static void expire(String digest) {
        assertThat(DB.update("UPDATE offer_ai_cache SET valid_until=now(), delete_after=now() WHERE cache_key=?",
                digest)).isOne();
    }

    private Key key() {
        return OfferAiContract.CURRENT.key(policy, base, "listing", "body");
    }

    @Test
    void expiredPreparationCanBeReclaimedAndStaleOwnerCannotSend() {
        var key = key();
        var old = cache().acquire(key).lease();
        var budget = budget();
        var attempt = budget.reserve(policy, runs.startRun(), 50).id();
        expire(key.digest());
        var replacement = cache().acquire(key);
        assertThat(replacement.state()).isEqualTo(CACHE_MISS);
        assertThat(budget.sending(policy, attempt, () -> cache().dispatch(old, attempt))).isFalse();
        cache().release(old);
        assertThat(cache().acquire(key).state()).isEqualTo(CACHE_IN_FLIGHT);
        assertThat(DB.queryForObject("SELECT sent_at IS NULL FROM offer_ai_attempt WHERE id=?",
                Boolean.class, attempt)).isTrue();
    }

    @Test
    void rollbackBetweenLinkAndSendingLeavesNoDispatchAndUnsentUnknownIsRecoverable() {
        var key = key();
        var lease = cache().acquire(key).lease();
        var budget = budget();
        var attempt = budget.reserve(policy, runs.startRun(), 50).id();
        assertThatThrownBy(() -> budget.sending(policy, attempt, () -> {
            assertThat(cache().dispatch(lease, attempt)).isTrue();
            throw new IllegalStateException("simulated failure");
        })).isInstanceOf(IllegalStateException.class);
        // A pre-upgrade process could commit the link separately, then crash before sending.
        assertThat(cache().dispatch(lease, attempt)).isTrue();
        DB.update("UPDATE offer_ai_attempt SET reserved_at=now()-interval '1 minute' WHERE id=?", attempt);
        budget.reserve(policy, runs.startRun(), 1);
        assertThat(DB.queryForObject("SELECT state FROM offer_ai_attempt WHERE id=? AND sent_at IS NULL",
                String.class, attempt)).isEqualTo("UNKNOWN");
        expire(key.digest());
        assertThat(cache().pendingDispatch(OfferAiContract.CURRENT.task(), key.inputHash())).isEmpty();
        assertThat(cache().acquire(key).state()).isEqualTo(CACHE_MISS);
    }

    @ParameterizedTest
    @CsvSource({"SENDING,SUCCESS", "SENDING,ERROR", "UNKNOWN,SUCCESS", "UNKNOWN,ERROR"})
    void sentLeaseSurvivesExpiryReleaseAndPurgeUntilDefinitiveSettlement(String pending, String outcome) {
        var key = key();
        var old = cache().acquire(key).lease();
        var budget = budget();
        var attempt = budget.reserve(policy, runs.startRun(), 50).id();
        assertThat(budget.sending(policy, attempt, () -> cache().dispatch(old, attempt))).isTrue();
        if (pending.equals("UNKNOWN")) {
            budget.finish(policy, attempt, new OfferAiClient.Result(null, OfferAiClient.Failure.TRANSIENT,
                    null, null, true, null));
        }
        assertThat(cache().pendingDispatch("unrelated-task", key.inputHash())).isEmpty();
        assertThat(cache().pendingDispatch(OfferAiContract.CURRENT.task(), key.inputHash())).contains(CACHE_IN_FLIGHT);
        assertThat(cache().acquire(key).state()).isEqualTo(CACHE_IN_FLIGHT);
        expire(key.digest());
        cache().release(old);
        cache().purgeExpired();
        assertThat(cache().pendingDispatch(OfferAiContract.CURRENT.task(), key.inputHash())).contains(CACHE_UNRESOLVED);
        assertThat(cache().acquire(key).state()).isEqualTo(CACHE_UNRESOLVED);
        assertThat(budget.inspect(policy).reservedDaily()).isEqualTo(50);

        var late = outcome.equals("SUCCESS")
                ? new OfferAiClient.Result(86.0, null, 17, null, false, null)
                : new OfferAiClient.Result(null, OfferAiClient.Failure.RATE_LIMITED, 17, null, false, null);
        budget.finish(policy, attempt, late);
        assertThat(cache().pendingDispatch(OfferAiContract.CURRENT.task(), key.inputHash())).isEmpty();
        assertThat(cache().acquire(key).state()).isEqualTo(CACHE_MISS);
        assertThat(cache().complete(old, 86)).isFalse();
        cache().release(old);
        assertThat(cache().acquire(key).state()).isEqualTo(CACHE_IN_FLIGHT);
        assertThat(budget.inspect(policy).usedDaily()).isEqualTo(17);
    }

    private OfferAiClient gemini() {
        var other = new Policy(Id.GEMINI, policy.account(), "fixture-gemini", OfferAiBudget.Pooling.ACCOUNT,
                8, 80, 60, 20, 100000, 100000);
        return new OfferAiClient(other, base, "synthetic-key", transport, new ObjectMapper(), budget(), CLOCK,
                cache(), OfferAiFixtures.direct(CLOCK.instant()));
    }

    private String ledger() {
        return DB.queryForObject("""
                SELECT jsonb_build_array((SELECT jsonb_agg(a ORDER BY id) FROM offer_ai_attempt a),
                    (SELECT jsonb_agg(c ORDER BY cache_key) FROM offer_ai_cache c),
                    (SELECT jsonb_agg(p ORDER BY provider,account_scope) FROM offer_ai_account p))::text
                """, String.class);
    }

    @Test
    void expiredGroqApprovalCannotExposeWarmScoreOrBypassPendingDispatch() {
        var a = OFFER.withTitle("Pending at expiry");
        var b = OFFER.withTitle("Warm at expiry");
        assertThat(client().analyze(b, runs.startRun()).score()).isEqualTo(73);
        status = 0;
        assertThat(client().analyze(a, runs.startRun()).unknown()).isTrue();
        var expired = new OfferAiClient(policy, base, "synthetic-key", transport, new ObjectMapper(), budget(),
                CLOCK, cache(), OfferAiFixtures.direct(CLOCK.instant().minusSeconds(86400)));
        var service = new OfferScoringService(List.of(expired, gemini()));
        var before = ledger();
        var run = runs.startRun();
        status = 200;
        assertThat(service.score(a, run).reason()).isEqualTo(Reason.CACHE_IN_FLIGHT);
        assertThat(ledger()).isEqualTo(before);
        assertThat(run.attempts()).isZero();
        assertThat(calls.get()).isEqualTo(2);
        var result = service.score(b, run);
        assertThat(result.provider()).isEqualTo(Id.GEMINI);
        assertThat(result.score()).isEqualTo(81);
        assertThat(expired.metrics().count(CACHE_HIT)).isZero();
        assertThat(calls.get()).isEqualTo(3);
    }

    @ParameterizedTest
    @ValueSource(ints = {402, 404})
    void unresolvedGroqDispatchStopsFallbackDespiteQuarantineAndRestart(int rejection) {
        var a = OFFER.withTitle("Pending analysis " + rejection);
        var groq = client();
        var service = new OfferScoringService(List.of(groq, gemini()));
        status = 0;
        assertThat(service.score(a, runs.startRun()).reason()).isEqualTo(Reason.TRANSIENT);
        var attempt = DB.queryForObject("""
                SELECT id FROM offer_ai_attempt WHERE account_scope=? AND state='UNKNOWN' AND sent_at IS NOT NULL
                """, UUID.class, policy.account());
        String digest = DB.queryForObject("SELECT cache_key FROM offer_ai_cache WHERE attempt_id=?", String.class, attempt);
        expire(digest);
        DB.update("""
                UPDATE offer_ai_attempt SET sent_at=now()-interval '3 minutes', cooldown_until=now()-interval '1 minute'
                WHERE id=?
                """, attempt);
        status = rejection;
        assertThat(service.score(OFFER.withTitle("Rejection B"), runs.startRun()).reason())
                .isEqualTo(rejection == 402 ? Reason.BILLING_BLOCKED : Reason.PERMANENT);
        assertThat(service.quarantined(Id.GROQ)).isTrue();

        status = 200;
        var before = ledger();
        var run = runs.startManualRun();
        var reordered = new OfferScoringService(List.of(gemini(), client()));
        var withoutGroq = new OfferScoringService(List.of(gemini()));
        for (var scorer : List.of(service, reordered, withoutGroq, new OfferScoringService(List.of(client(), gemini())))) {
            assertThat(scorer.score(a.withId("equivalent"), run).reason()).isEqualTo(Reason.CACHE_UNRESOLVED);
        }
        assertThat(ledger()).isEqualTo(before);
        assertThat(run.attempts()).isZero();
        assertThat(calls.get()).isEqualTo(2);
        assertThat(service.score(OFFER.withTitle("Other C"), runs.startRun()).provider()).isEqualTo(Id.GEMINI);
        assertThat(calls.get()).isEqualTo(3);

        if (rejection == 402) {
            budget().finish(policy, attempt, new OfferAiClient.Result(73.0, null, 17, null, false, null));
            assertThat(budget().block(policy).reason()).isEqualTo(Reason.BILLING_BLOCKED);
        } else {
            var manager = new DataSourceTransactionManager(DB.getDataSource());
            var releaseService = new OfferAiRelease(DB, CLOCK);
            var decision = new OfferAiRelease.Decision(true, attempt, digest, "Reviewed synthetic attempt");
            var tx = new org.springframework.transaction.support.TransactionTemplate(manager);
            Boolean released = tx.execute(ignored -> releaseService.release(attempt, decision));
            assertThat(released).isTrue();
            assertThat(DB.queryForObject("SELECT count(*) FROM offer_ai_release WHERE attempt_id=?",
                    Integer.class, attempt)).isOne();
        }
        assertThat(withoutGroq.score(a, run).provider()).isEqualTo(Id.GEMINI);
        assertThat(run.attempts()).isOne();
        assertThat(calls.get()).isEqualTo(4);
    }

    @Test
    void lostHttpResponseBlocksSamePostAcrossRestartEvenAfterBudgetAndRetentionWindows() {
        status = 0;
        assertThat(client().analyze(OFFER, runs.startRun()).unknown()).isTrue();
        var attempt = DB.queryForObject("""
                SELECT id FROM offer_ai_attempt WHERE account_scope=? AND state='UNKNOWN' AND sent_at IS NOT NULL
                """, UUID.class, policy.account());
        String digest = DB.queryForObject("SELECT cache_key FROM offer_ai_cache WHERE attempt_id=?", String.class, attempt);
        expire(digest);
        DB.update("""
                UPDATE offer_ai_attempt SET reserved_at=now()-interval '2 days', sent_at=now()-interval '2 days',
                    cooldown_until=now()-interval '1 day' WHERE id=?
                """, attempt);
        cache().purgeExpired();
        status = 200;
        var restarted = client();
        assertThat(restarted.snapshot().daily()).isZero();
        var run = runs.startRun();
        var scorer = new OfferScoringService(List.of(restarted));
        assertThat(scorer.score(OFFER.withId("other"), run).reason()).isEqualTo(Reason.CACHE_UNRESOLVED);
        assertThat(restarted.metrics().count(CACHE_UNRESOLVED)).isOne();
        assertThat(client().analyze(OFFER, runs.startManualRun()).skipped()).isEqualTo(Reason.CACHE_UNRESOLVED);
        assertThat(run.attempts()).isZero();
        assertThat(calls.get()).isOne();
        assertThat(DB.queryForObject("SELECT count(*) FROM offer_ai_attempt WHERE account_scope=?",
                Integer.class, policy.account())).isOne();

        budget().finish(policy, attempt, new OfferAiClient.Result(86.0, null, 17, null, false, null));
        cache().purgeExpired();
        assertThat(DB.queryForObject("SELECT count(*) FROM offer_ai_cache WHERE attempt_id=?",
                Integer.class, attempt)).isZero();
        assertThat(client().analyze(OFFER, run).score()).isEqualTo(73);
        assertThat(calls.get()).isEqualTo(2);
        assertThat(run.attempts()).isOne();
    }

    @Test
    void normalizationUpgradeCannotReplaySameWireRequestOrReuseOldScore() {
        var v1 = new OfferAiContract("listing-clarity", "prompt-v2", "listing-nfkc-v1", "score-explanation-v1");
        var legacy = v1.key(policy, base, "listing", "body");
        var old = new Key(legacy.legacyDigest(), legacy.inputHash(), legacy.endpointHash(), "listing-nfkc-v1",
                legacy.previousDigest(), legacy.legacyDigest(), legacy.provider(), legacy.account(), legacy.model());
        assertThat(old.digest()).isNotEqualTo(key().digest());
        var lease = cache().acquire(old).lease();
        var attempt = budget().reserve(policy, runs.startRun(), 50).id();
        assertThat(budget().sending(policy, attempt, () -> cache().dispatch(lease, attempt))).isTrue();
        budget().finish(policy, attempt, new OfferAiClient.Result(null, OfferAiClient.Failure.TRANSIENT,
                null, null, true, null));
        expire(old.digest());
        assertThat(cache().acquire(key()).state()).isEqualTo(CACHE_UNRESOLVED);
        var changed = OfferAiContract.CURRENT.key(policy, base, "listing", "new schema and options");
        assertThat(cache().acquire(changed).state()).isEqualTo(CACHE_UNRESOLVED);
        budget().finish(policy, attempt, new OfferAiClient.Result(86.0, null, 17, null, false, null));
        assertThat(cache().acquire(key()).state()).isEqualTo(CACHE_MISS);

        var stored = v1.key(policy, base, "other", "other body");
        var otherLease = cache().acquire(stored).lease();
        var other = budget().reserve(policy, runs.startRun(), 50).id();
        assertThat(budget().sending(policy, other, () -> cache().dispatch(otherLease, other))).isTrue();
        budget().finish(policy, other, new OfferAiClient.Result(86.0, null, 17, null, false, null));
        assertThat(cache().complete(otherLease, 86)).isTrue();
        assertThat(cache().acquire(stored).state()).isEqualTo(CACHE_HIT);
        var upgraded = OfferAiContract.CURRENT.key(policy, base, "other", "other body");
        assertThat(cache().acquire(upgraded).state()).isEqualTo(CACHE_MISS);
    }

    @Test
    void expiryRefreshAndBoundedRetentionLeaveAccountingAndLegacyRowsAlone() {
        var client = client();
        client.analyze(OFFER, runs.startRun());
        String key = DB.queryForObject("""
                SELECT cache_key FROM offer_ai_cache JOIN offer_ai_attempt ON id=attempt_id
                WHERE account_scope=? AND delete_after-valid_until=interval '2 hours'
                """, String.class, policy.account());
        DB.update("UPDATE offer_ai_cache SET valid_until=now() WHERE cache_key=?", key);
        cache().purgeExpired();
        assertThat(client.analyze(OFFER, runs.startRun()).score()).isEqualTo(73);
        assertThat(client.metrics().count(CACHE_EXPIRED)).isOne();
        assertThat(calls.get()).isEqualTo(2);
        DB.update("UPDATE offer_ai_cache SET valid_until=now(),delete_after=now() WHERE cache_key=?", key);
        cache().purgeExpired();
        assertThat(DB.queryForObject("SELECT count(*) FROM offer_ai_cache WHERE cache_key=?", Integer.class, key)).isZero();
        assertThat(client.snapshot().daily()).isEqualTo(2);
        assertThat(DB.queryForObject("SELECT reasoning FROM ai_analysis_cache", String.class)).isEqualTo("legacy");
    }

    @ParameterizedTest
    @ValueSource(ints = {201, 429, 503})
    void invalidOrFailedHttpNeverProducesHit(int code) {
        status = code;
        assertThat(client().analyze(OFFER, runs.startRun()).failure()).isNotNull();
        assertThat(client().analyze(OFFER, runs.startRun()).skipped()).isEqualTo(Reason.COOLDOWN);
        assertThat(calls.get()).isOne();
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "bad", "5"})
    void invalidTtlCannotTriggerAnUncachedRequest(String ttl) {
        var invalid = new JdbcAiAnalysisCacheStore(DB, new DataSourceTransactionManager(DB.getDataSource()), ttl, "4");
        var client = new OfferAiClient(policy, base, "synthetic-key", transport, new ObjectMapper(),
                budget(), CLOCK, invalid, OfferAiFixtures.direct(CLOCK.instant()));
        assertThat(client.analyze(OFFER, runs.startRun()).skipped()).isEqualTo(Reason.CACHE_ERROR);
        assertThat(client.snapshot().daily()).isZero();
        assertThat(calls.get()).isZero();
    }

    @Test
    void unavailableTableFailsClosed() {
        DB.execute("ALTER TABLE offer_ai_cache RENAME TO unavailable");
        try {
            var client = client();
            assertThat(client.analyze(OFFER, runs.startRun()).skipped()).isEqualTo(Reason.CACHE_ERROR);
            assertThat(client.metrics().cacheErrors.sum()).isOne();
            assertThat(client.snapshot().daily()).isZero();
            assertThat(calls.get()).isZero();
        } finally {
            DB.execute("ALTER TABLE unavailable RENAME TO offer_ai_cache");
        }
    }
}
