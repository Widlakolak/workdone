package com.workdone.backend.ai.model;

import com.workdone.backend.ai.model.OfferAiBudget.Policy;
import com.workdone.backend.ai.model.OfferAiClient.Id;
import com.workdone.backend.ai.storage.AiAnalysisCacheStore.Key;
import com.workdone.backend.ai.storage.AiAnalysisCacheStore.Lease;
import com.workdone.backend.ai.storage.JdbcAiAnalysisCacheStore;
import com.workdone.backend.joboffer.analysis.AiExecutionPolicy;
import com.workdone.backend.joboffer.analysis.OfferScoringResult.Reason;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static com.workdone.backend.ai.model.OfferAiBudget.Pooling.ACCOUNT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@Tag("ai-postgres")
@SpringBootTest(properties = {
        "workdone.security.owner-token=" + OfferAiAdminPostgresTest.TOKEN,
        "workdone.ai.offer-analysis.max-attempts=0",
        "workdone.ai.offer-analysis.groq.enabled=true",
        "workdone.ai.offer-analysis.groq.no-cost-confirmed=true",
        "workdone.ai.offer-analysis.groq.api-key=synthetic-secret",
        "workdone.ai.offer-analysis.groq.base-url=https://api.groq.com/openai/v1",
        "workdone.ai.offer-analysis.groq.account-scope=private-scope",
        "workdone.ai.offer-analysis.groq.pooling=ACCOUNT",
        "workdone.ai.offer-analysis.groq.model=model",
        "workdone.ai.offer-analysis.groq.confirmed-model=model",
        "workdone.ai.offer-analysis.groq.rpm=8", "workdone.ai.offer-analysis.groq.rpd=80",
        "workdone.ai.offer-analysis.groq.automatic-daily=60", "workdone.ai.offer-analysis.groq.manual-daily=20",
        "workdone.ai.offer-analysis.groq.tpm=1000", "workdone.ai.offer-analysis.groq.tpd=10000",
        "workdone.ai.offer-analysis.openai.model=synthetic-secret",
        "workdone.ai.offer-analysis.gemini.model=https://private-path"
})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext
class OfferAiAdminPostgresTest {
    static final String TOKEN = "synthetic-owner-for-ai-admin-tests";
    private static final String HEADER = "X-WorkDone-Owner-Token";
    private static final String BASE = "/api/admin/ai/";
    private static final String DATABASE = "admin_" + UUID.randomUUID().toString().replace("-", "");
    private static final String URL = "jdbc:postgresql://127.0.0.1:55439/";
    private static final JdbcTemplate ADMIN = new JdbcTemplate(new DriverManagerDataSource(URL + "postgres", "postgres", "fixture"));
    private static final Policy POLICY = new Policy(Id.GROQ, "private-scope", "model", ACCOUNT, 8, 80, 60, 20, 1000, 10000);
    private static final Key KEY = new Key("a".repeat(64), "b".repeat(64), "c".repeat(64), "fixture",
            "a".repeat(64), "a".repeat(64), "GROQ", POLICY.account(), POLICY.model());

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired OfferAiBudget budget;
    @Autowired OfferAiRelease releases;
    @Autowired PlatformTransactionManager transactions;
    private JdbcAiAnalysisCacheStore cache;
    private AiExecutionPolicy runs;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        ADMIN.execute("CREATE DATABASE " + DATABASE);
        var source = new DriverManagerDataSource(URL + DATABASE, "postgres", "fixture");
        var jdbc = new JdbcTemplate(source);
        Flyway.configure().dataSource(source).target("20").load().migrate();
        jdbc.update("INSERT INTO offer_ai_account VALUES ('GROQ','fixture','ACCOUNT')");
        jdbc.update("""
                INSERT INTO offer_ai_attempt(id,provider,account_scope,model,manual,reserved_at,state,reserved_tokens,sent_at)
                VALUES (gen_random_uuid(),'GROQ','fixture','m',false,now(),'UNKNOWN',100,now())
                """);
        jdbc.update("""
                INSERT INTO offer_ai_cache
                SELECT repeat('a',64),repeat('b',64),repeat('c',64),'fixture',id,gen_random_uuid(),null,now(),now()
                FROM offer_ai_attempt
                """);
        String before = snapshot(jdbc);
        var flyway = Flyway.configure().dataSource(source).load();
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(11);
        assertThat(snapshot(jdbc)).isEqualTo(before);
        assertThat(flyway.migrate().migrationsExecuted).isZero();
        registry.add("spring.datasource.url", () -> URL + DATABASE);
        registry.add("spring.datasource.username", () -> "postgres");
        registry.add("spring.datasource.password", () -> "fixture");
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
    }

    private static String snapshot(JdbcTemplate jdbc) {
        return jdbc.queryForObject("""
                SELECT jsonb_build_array((SELECT jsonb_agg(a ORDER BY id) FROM offer_ai_attempt a),
                  (SELECT jsonb_agg(c ORDER BY cache_key) FROM offer_ai_cache c),
                  (SELECT jsonb_agg(p ORDER BY provider,account_scope) FROM offer_ai_account p),
                  (SELECT jsonb_agg(h ORDER BY installed_rank) FROM flyway_schema_history h WHERE installed_rank <= 20))::text
                """, String.class);
    }

    @AfterAll
    static void cleanup() {
        ADMIN.execute("DROP DATABASE " + DATABASE + " WITH (FORCE)");
    }

    @BeforeEach
    void reset() {
        db.execute("TRUNCATE offer_ai_release,offer_ai_cache,offer_ai_attempt,offer_ai_account");
        cache = new JdbcAiAnalysisCacheStore(db, transactions, "2", "4");
        var env = new MockEnvironment();
        env.setActiveProfiles("offer-ai-experiment");
        runs = new AiExecutionPolicy(new OfferAiProperties(List.of(), "3", null, null, null, null), env);
    }

    @Test
    void workDoneStatusRequiresOwnerAndReadsTheSameAiDiagnosticsWithoutWrites() throws Exception {
        String path = "/api/admin/test/status";
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(get(path).header(HEADER, "x".repeat(TOKEN.length()))).andExpect(status().isUnauthorized());
        String before = snapshot(db);
        mvc.perform(get(path).header(HEADER, TOKEN))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.lastScan").doesNotExist())
                .andExpect(jsonPath("$.lastGlobalDigest").doesNotExist())
                .andExpect(jsonPath("$.outbox.dispatcherEnabled").value(false))
                .andExpect(jsonPath("$.outbox.counts.SENT").value(0))
                .andExpect(jsonPath("$.ai.status.apiAvailability").value("UNVERIFIED"))
                .andExpect(jsonPath("$.ai.budgets.pools[0].limits.rpd").value(80))
                .andExpect(jsonPath("$.ai.cache.postgres.currentResults").value(0))
                .andExpect(result -> assertThat(result.getResponse().getContentAsString())
                        .doesNotContain("synthetic-secret", "private-scope", "private-path", TOKEN));
        assertThat(snapshot(db)).isEqualTo(before);
    }

    @Test
    void openApiDistinguishesProcessCountersBudgetAndProfileStatus() throws Exception {
        mvc.perform(get("/v3/api-docs").header(HEADER, TOKEN)).andExpect(status().isOk())
                .andExpect(jsonPath("$.components.schemas.AiStatus.properties.experimentActive").exists())
                .andExpect(jsonPath("$.components.schemas.CacheCounters.properties.hitRate").exists())
                .andExpect(jsonPath("$.components.schemas.Snapshot.properties.reservedDaily").exists())
                .andExpect(jsonPath("$.components.schemas.WorkDoneStatus.properties.lastScan").exists())
                .andExpect(jsonPath("$.components.schemas.NotificationReport.properties.counts").exists())
                .andExpect(jsonPath("$.components.schemas.AiReleaseDecision.properties.expectedCacheKey").exists())
                .andExpect(jsonPath("$.paths['/api/admin/ai/unresolved/{attemptId}/release'].post.requestBody.required").value(true));
    }

    @Test
    void everyRouteRequiresOwnerAndDisablesCaching() throws Exception {
        for (String token : List.of("", "x".repeat(TOKEN.length()))) {
            for (String path : List.of("status", "cache", "budgets", "attempts", "unresolved", "release")) {
                var request = path.equals("release") ? post(BASE + "unresolved/" + UUID.randomUUID() + "/release")
                        : get(BASE + path);
                if (!token.isEmpty()) request.header(HEADER, token);
                mvc.perform(request).andExpect(status().isUnauthorized()).andExpect(header().string("Cache-Control", "no-store"));
            }
        }
    }

    private ResultActions read(String path) throws Exception {
        return mvc.perform(get(BASE + path).header(HEADER, TOKEN)).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(result -> assertThat(result.getResponse().getContentAsString())
                        .doesNotContain("synthetic-secret", "127.0.0.1", "private-path", TOKEN, "private-scope",
                                "Authorization", "Bearer", "candidate", "reason-private"));
    }

    @Test
    void inactiveExperimentReadsAllViewsWithoutCreatingAccountsOrRecovering() throws Exception {
        String before = snapshot(db);
        read("status").andExpect(jsonPath("$.experimentActive").value(false))
                .andExpect(jsonPath("$.maxAttempts").value(0))
                .andExpect(jsonPath("$.apiAvailability").value("UNVERIFIED"))
                .andExpect(jsonPath("$.providers.length()").value(4))
                .andExpect(jsonPath("$.providers[3].provider").value("OPENROUTER"))
                .andExpect(jsonPath("$.providers[3].noCostValid").value(false))
                .andExpect(jsonPath("$.providers[0].approvedModel").value("model"))
                .andExpect(jsonPath("$.providers[0].noCostValid").value(false))
                .andExpect(jsonPath("$.providers[0].limitsAvailable").value(true))
                .andExpect(jsonPath("$.providers[0].configurationComplete").value(true))
                .andExpect(jsonPath("$.providers[0].position").value(1))
                .andExpect(jsonPath("$.providers[0].enabled").value(true))
                .andExpect(jsonPath("$.providers[0].noCostConfirmed").value(true));
        read("budgets").andExpect(jsonPath("$.pools[0].usage.remainingDaily").value(80));
        read("cache").andExpect(jsonPath("$.process").isEmpty());
        read("attempts").andExpect(jsonPath("$.items").isEmpty());
        read("unresolved").andExpect(jsonPath("$.items").isEmpty());
        assertThat(snapshot(db)).isEqualTo(before);
        assertThat(budget.inspect(POLICY).daily()).isZero();
        assertThat(snapshot(db)).isEqualTo(before);
        var pending = dispatch();
        expire(pending);
        before = snapshot(db);
        read("unresolved").andExpect(jsonPath("$.items[0].releasable").value(true));
        read("budgets").andExpect(jsonPath("$.pools[0].usage.statesDaily.SENDING").value(1));
        read("status");
        read("cache").andExpect(jsonPath("$.postgres.unresolvedLocks").value(1));
        read("attempts");
        assertThat(snapshot(db)).isEqualTo(before);
    }

    @Test
    void exposesAccountBlockWithoutReturningRawSettings() throws Exception {
        var pending = dispatch();
        budget.finish(POLICY, pending.id(), OfferAiClient.Result.failed(OfferAiClient.Failure.BILLING_BLOCKED));
        read("status").andExpect(jsonPath("$.providers[0].accessBlock.scope").value("ACCOUNT"))
                .andExpect(jsonPath("$.providers[0].accessBlock.reason").value("BILLING_BLOCKED"))
                .andExpect(jsonPath("$.providers[0].accessBlock.blockedAt").isNotEmpty());
        read("attempts?provider=GROQ").andExpect(jsonPath("$.items[0].failure").value("BILLING_BLOCKED"));
        read("attempts?provider=OPENROUTER").andExpect(jsonPath("$.items").isEmpty());
    }

    @Test
    void sharedAccountHistoryHasStableCursorAndHalfOpenFilters() throws Exception {
        var other = new Policy(Id.GROQ, POLICY.account(), "older", ACCOUNT, 8, 80, 60, 20, 1000, 10000);
        var first = budget.reserve(other, runs.startManualRun(), 100).id();
        assertThat(budget.sending(other, first, () -> true)).isTrue();
        budget.finish(other, first, new OfferAiClient.Result(70.0, null, 27, null, false, null));
        var second = budget.reserve(POLICY, runs.startRun(), 150).id();
        var time = Instant.now().minusSeconds(10).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        db.update("UPDATE offer_ai_attempt SET reserved_at=?", Timestamp.from(time));
        read("budgets").andExpect(jsonPath("$.pools.length()").value(1))
                .andExpect(jsonPath("$.pools[0].pooling").value("ACCOUNT"))
                .andExpect(jsonPath("$.pools[0].usage.daily").value(2))
                .andExpect(jsonPath("$.pools[0].usage.remainingTokensMinute").value(823))
                .andExpect(jsonPath("$.pools[0].usage.usedDaily").value(27))
                .andExpect(jsonPath("$.pools[0].usage.reservedDaily").value(150))
                .andExpect(jsonPath("$.pools[0].usage.manual").value(1));
        var ids = List.of(first.toString(), second.toString()).stream().sorted().toList();
        read("attempts?limit=1").andExpect(jsonPath("$.nextBefore").value(ids.getLast()))
                .andExpect(jsonPath("$.items[0].attemptId").value(ids.getLast()));
        read("attempts?limit=1&before=" + ids.getLast()).andExpect(jsonPath("$.items[0].attemptId").value(ids.getFirst()))
                .andExpect(jsonPath("$.nextBefore").isEmpty());
        read("attempts?provider=GROQ&model=older&state=SUCCESS&scanType=MANUAL&from=" + time + "&to=" + time.plusSeconds(1))
                .andExpect(jsonPath("$.items.length()").value(1)).andExpect(jsonPath("$.items[0].actualTokens").value(27));
        for (String query : List.of("to=" + time, "from=" + time.plusSeconds(1), "provider=OPENAI",
                "state=UNKNOWN", "model=missing", "model=older&scanType=AUTOMATIC")) {
            read("attempts?" + query).andExpect(jsonPath("$.items").isEmpty());
        }
        for (String query : List.of("limit=101", "limit=0", "state=INVALID", "from=" + time + "&to=" + time)) {
            mvc.perform(get(BASE + "attempts?" + query).header(HEADER, TOKEN)).andExpect(status().isBadRequest())
                    .andExpect(header().string("Cache-Control", "no-store"));
        }
    }

    private record Pending(UUID id, Lease lease) {}

    private Pending dispatch() {
        var lease = cache.acquire(KEY).lease();
        var id = budget.reserve(POLICY, runs.startRun(), 100).id();
        assertThat(budget.sending(POLICY, id, () -> cache.dispatch(lease, id))).isTrue();
        return new Pending(id, lease);
    }

    private void expire(Pending pending) {
        db.update("UPDATE offer_ai_attempt SET sent_at=now()-interval '3 minutes' WHERE id=?", pending.id());
        db.update("UPDATE offer_ai_cache SET valid_until=now()-interval '1 minute',delete_after=now() WHERE attempt_id=?", pending.id());
    }

    private static String body(UUID id) {
        return """
                {"confirmed":true,"expectedAttemptId":"%s","expectedCacheKey":"%s","reason":"reason-private"}
                """.formatted(id, KEY.digest());
    }

    private ResultActions release(UUID id, String json) throws Exception {
        return mvc.perform(post(BASE + "unresolved/" + id + "/release").header(HEADER, TOKEN)
                .contentType("application/json").content(json)).andExpect(header().string("Cache-Control", "no-store"));
    }

    private static OfferAiClient.Result success() {
        return new OfferAiClient.Result(90.0, null, 12, null, false, null);
    }

    @Test
    void checksConfirmationIdentityLeaseRecoveryAndCurrentSettlement() throws Exception {
        var pending = dispatch();
        var id = pending.id();
        var body = body(id);
        read("cache").andExpect(jsonPath("$.postgres.activeLeases").value(1));
        read("unresolved").andExpect(jsonPath("$.items[0].releasable").value(false));
        for (String invalid : List.of("{}", body.replace("true", "false"), body.replace("true", "1"),
                body.replace("\"reason-private\"", "123"), body.replace("reason-private", " "), body.replace("reason-private", "a".repeat(501)),
                body.replace("true", "false,\"confirmed\":true"))) {
            release(id, invalid).andExpect(status().isBadRequest());
        }
        release(id, body).andExpect(status().isConflict());
        db.update("UPDATE offer_ai_cache SET valid_until=now()");
        release(id, body).andExpect(status().isConflict());
        expire(pending);
        release(id, body(UUID.randomUUID())).andExpect(status().isConflict());
        release(id, body.replace(KEY.digest(), "e".repeat(64))).andExpect(status().isConflict());
        budget.finish(POLICY, id, success());
        release(id, body).andExpect(status().isConflict());
        assertThat(db.queryForObject("SELECT count(*) FROM offer_ai_release", Integer.class)).isZero();
        assertThat(budget.inspect(POLICY).usedDaily()).isEqualTo(12);
    }

    @Test
    void unknownReleasePreservesChargeCooldownAndHistory() throws Exception {
        var pending = dispatch();
        var id = pending.id();
        budget.finish(POLICY, id, new OfferAiClient.Result(null, OfferAiClient.Failure.TRANSIENT,
                null, Instant.now().plusSeconds(120), true, null));
        release(id, body(id)).andExpect(status().isConflict());
        expire(pending);
        cache.purgeExpired();
        var before = budget.inspect(POLICY);
        read("status").andExpect(jsonPath("$.providers[0].cooldownUntil").isNotEmpty());
        read("budgets").andExpect(jsonPath("$.pools[0].automaticDenial").value("COOLDOWN"));
        release(id, body(id)).andExpect(status().isNoContent());
        release(id, body(id)).andExpect(status().isConflict());
        assertThat(budget.inspect(POLICY)).isEqualTo(before);
        assertThat(budget.reserve(POLICY, runs.startRun(), 1).denial()).isEqualTo(Reason.COOLDOWN);
        read("attempts").andExpect(jsonPath("$.items[0].state").value("UNKNOWN"))
                .andExpect(jsonPath("$.items[0].failure").value("TRANSIENT"))
                .andExpect(jsonPath("$.items[0].releasedAt").isNotEmpty());
        read("unresolved").andExpect(jsonPath("$.items[0].cacheKey").isEmpty())
                .andExpect(jsonPath("$.items[0].releasable").value(false));
        assertThat(db.queryForObject("SELECT reason FROM offer_ai_release WHERE attempt_id=?", String.class, id))
                .isEqualTo("reason-private");
    }

    @Test
    void lateSettlementCannotPublishIntoNewLeaseOrRepeatRelease() throws Exception {
        var pending = dispatch();
        expire(pending);
        release(pending.id(), body(pending.id())).andExpect(status().isNoContent());
        assertThat(budget.inspect(POLICY).statesDaily().UNKNOWN()).isOne();
        var next = dispatch();
        release(pending.id(), body(pending.id())).andExpect(status().isConflict());
        budget.finish(POLICY, pending.id(), success());
        assertThat(cache.complete(pending.lease(), 90)).isFalse();
        cache.release(pending.lease());
        assertThat(budget.inspect(POLICY).daily()).isEqualTo(2);
        assertThat(budget.inspect(POLICY).reservedDaily()).isEqualTo(100);
        budget.finish(POLICY, next.id(), success());
        assertThat(cache.complete(next.lease(), 42)).isTrue();
        read("cache").andExpect(jsonPath("$.postgres.currentResults").value(1));
        db.update("UPDATE offer_ai_cache SET valid_until=now()");
        read("cache").andExpect(jsonPath("$.postgres.expiredResults").value(1));
        assertThat(db.queryForObject("SELECT count(*) FROM offer_ai_release", Integer.class)).isOne();
    }

    @Test
    void concurrentReleaseSettlementAndRetentionSerialize() throws Exception {
        var pending = dispatch();
        expire(pending);
        var decision = new OfferAiRelease.Decision(true, pending.id(), KEY.digest(), "reviewed");
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(4)) {
            var release = pool.submit(() -> { start.await(); return releases.release(pending.id(), decision); });
            var retry = pool.submit(() -> { start.await(); return releases.release(pending.id(), decision); });
            var settle = pool.submit(() -> { start.await(); budget.finish(POLICY, pending.id(), success()); return true; });
            var purge = pool.submit(() -> { start.await(); cache.purgeExpired(); return true; });
            start.countDown();
            int decisions = (release.get(6, TimeUnit.SECONDS) ? 1 : 0) + (retry.get(6, TimeUnit.SECONDS) ? 1 : 0);
            settle.get(6, TimeUnit.SECONDS);
            purge.get(6, TimeUnit.SECONDS);
            assertThat(decisions).isBetween(0, 1);
            assertThat(db.queryForObject("SELECT count(*) FROM offer_ai_release", Integer.class)).isEqualTo(decisions);
            assertThat(budget.inspect(POLICY).statesDaily().SUCCESS()).isOne();
            assertThat(budget.inspect(POLICY).usedDaily()).isEqualTo(12);
            assertThat(cache.acquire(KEY).lease()).isNotNull();
        }
    }
}
