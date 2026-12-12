package com.workdone.backend.ai.model;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.workdone.backend.ai.model.OfferAiBudget.Policy;
import com.workdone.backend.ai.model.OfferAiClient.Id;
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
import org.junit.jupiter.params.provider.ValueSource;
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
        assertThat(Flyway.configure().dataSource(DB.getDataSource()).load().migrate().migrationsExecuted).isOne();
        assertThat(history()).isEqualTo(before);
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
        var jdbc = db(NAME);
        return new JdbcAiAnalysisCacheStore(jdbc, new DataSourceTransactionManager(jdbc.getDataSource()), "2", "4");
    }

    private OfferAiBudget budget() {
        var jdbc = db(NAME);
        return new OfferAiBudget(jdbc, new DataSourceTransactionManager(jdbc.getDataSource()), CLOCK);
    }

    private OfferAiClient client() {
        return new OfferAiClient(policy, base, "synthetic-key", transport, new ObjectMapper(), budget(), CLOCK, cache());
    }

    @BeforeEach
    void start() throws Exception {
        var env = new MockEnvironment();
        env.setActiveProfiles("offer-ai-experiment");
        runs = new AiExecutionPolicy(new OfferAiProperties(List.of(), "1", null, null, null), env);
        transport = new OfferAiConfiguration(budget(), CLOCK, cache()).offerAiTransport();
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

    @Test
    void abandonedLeasesRecoverAndOldOwnerCannotPublishOrDeleteReplacement() {
        var key = OfferAiContract.CURRENT.key(policy, base, "listing", "body");
        var old = cache().acquire(key).lease();
        var budget = budget();
        var attempt = budget.reserve(policy, runs.startRun(), 50).id();
        assertThat(cache().dispatch(old, attempt)).isTrue();
        assertThat(budget.sending(policy, attempt)).isTrue();
        assertThat(cache().acquire(key).state()).isEqualTo(CACHE_IN_FLIGHT);
        DB.update("UPDATE offer_ai_cache SET valid_until=now() WHERE cache_key=?", key.digest());
        var replacement = cache().acquire(key);
        assertThat(replacement.state()).isEqualTo(CACHE_MISS);
        budget.finish(policy, attempt, new OfferAiClient.Result(86.0, null, 17, null, false, null));
        assertThat(cache().complete(old, 86)).isFalse();
        cache().release(old);
        assertThat(cache().acquire(key).state()).isEqualTo(CACHE_IN_FLIGHT);
        assertThat(cache().dispatch(old, attempt)).isFalse();
        assertThat(budget.inspect(policy).usedDaily()).isEqualTo(17);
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
                budget(), CLOCK, invalid);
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
