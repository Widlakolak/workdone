package com.workdone.backend.joboffer.notification;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.workdone.backend.common.config.WorkDoneProperties;
import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.model.SourceMetadata;
import com.workdone.backend.common.util.OfferContentBuilder;
import com.workdone.backend.common.util.RestClientConfig;
import com.workdone.backend.joboffer.analysis.MatchingBand;
import com.workdone.backend.joboffer.storage.JdbcOfferStore;
import com.workdone.backend.joboffer.storage.OfferStore;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static com.workdone.backend.joboffer.analysis.MatchingBand.*;
import static com.workdone.backend.joboffer.notification.NotificationAdmin.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Tag("notification-postgres")
class NotificationPostgresTest {
    @EnableTransactionManagement(proxyTargetClass = true)
    static class Transactions {}

    private static final String DATABASE = "notifications_" + UUID.randomUUID().toString().replace("-", "");
    private static final JdbcTemplate ADMIN = new JdbcTemplate(source("postgres"));
    private static final JdbcTemplate DB = new JdbcTemplate(source(DATABASE));
    private static String history;
    private static final List<String> requests = new CopyOnWriteArrayList<>();
    private static final ConcurrentLinkedQueue<Integer> statuses = new ConcurrentLinkedQueue<>();
    private static HttpServer server;
    private AnnotationConfigApplicationContext context;
    private OfferStore offers;
    private NotificationOutbox queue;
    private DiscordDelivery delivery;
    private NotificationDispatcher dispatcher;
    private NotificationAdmin admin;
    private OfferNotifications notifications;

    private static DriverManagerDataSource source(String db) {
        return new DriverManagerDataSource("jdbc:postgresql://127.0.0.1:55439/" + db, "postgres", "fixture");
    }

    @BeforeAll
    static void migrate() throws Exception {
        ADMIN.execute("CREATE DATABASE " + DATABASE);
        Flyway.configure().dataSource(DB.getDataSource()).target("21").load().migrate();
        DB.execute(Files.readString(Path.of("../infra/test/current-offer-fixture.sql")));
        DB.update("""
                UPDATE offer_lifecycle SET user_decision='NONE',legacy_status=NULL,notifications_allowed=true,
                  processing_state='PROCESSED',attempts=1,work_due_at=NULL,notification_state='NOT_SENT',recommendation_band='DIGEST'
                WHERE actionable_url='https://fixture.invalid/pending'
                """);
        history = snapshot();
        assertThat(Flyway.configure().dataSource(DB.getDataSource()).load().migrate().migrationsExecuted).isOne();
        DB.update("INSERT INTO candidate_profile_version(version,facts) VALUES (1,'{}')");
        DB.update("INSERT INTO candidate_approved VALUES (1,1,1,repeat('a',64))");
        DB.update("INSERT INTO active_candidate_profile(version) VALUES (1)");

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/fixture", http -> {
            try (http) {
                assertThat(DB.queryForObject("SELECT count(*) FROM notification_outbox WHERE state='SENDING'", Integer.class)).isOne();
                requests.add(http.getRequestURI() + " " + new String(http.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                var status = statuses.remove();
                String body = status == 429 ? "{\"retry_after\": 12.5}" : "{\"id\":\"1234567\"}";
                var bytes = body.getBytes(StandardCharsets.UTF_8);
                http.sendResponseHeaders(status, bytes.length);
                http.getResponseBody().write(bytes);
            }
        });
        server.start();
    }

    private static String snapshot() {
        return DB.queryForObject("""
                SELECT jsonb_agg(to_jsonb(l)-'outbox_eligible' ORDER BY offer_id)::text
                FROM offer_lifecycle l WHERE actionable_url NOT LIKE 'https://jobs.test/%'
                """, String.class);
    }

    @AfterAll
    static void cleanup() {
        if (server != null) server.stop(0);
        ADMIN.execute("DROP DATABASE " + DATABASE);
    }

    @BeforeEach
    void start() {
        requests.clear();
        statuses.clear();
        DB.update("UPDATE notification_control SET cooldown_until=NULL");
        DB.update("UPDATE notification_outbox SET state='CANCELLED',lease_token=NULL,lease_until=NULL WHERE state IN ('CLAIMED','SENDING','QUEUED','RETRY_WAIT')");
        restart();
    }

    private void restart() {
        if (context != null) context.close();
        context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("fixture", Map.of(
                "workdone.discord.instant.enabled", "true", "workdone.discord.digest.enabled", "true",
                "workdone.discord.dispatcher-enabled", "true")));
        var webhook = new WorkDoneProperties.Webhook(true, "http://127.0.0.1:" + server.getAddress().getPort() + "/fixture");
        context.registerBean(WorkDoneProperties.class, () -> new WorkDoneProperties(null, null, null,
                new WorkDoneProperties.Discord(null, null, webhook, webhook), null, null));
        context.registerBean(JdbcTemplate.class, () -> DB);
        context.registerBean(JdbcTransactionManager.class, () -> new JdbcTransactionManager(DB.getDataSource()));
        context.registerBean(Clock.class, Clock::systemUTC);
        context.registerBean(ObjectMapper.class, () -> new ObjectMapper());
        context.register(Transactions.class, RestClientConfig.class, JdbcOfferStore.class, OfferContentBuilder.class,
                NotificationAdmin.class, NotificationOutbox.class, NotificationDispatcher.class,
                DiscordDelivery.class, OfferNotifications.class);
        context.refresh();
        offers = context.getBean(OfferStore.class);
        queue = context.getBean(NotificationOutbox.class);
        delivery = context.getBean(DiscordDelivery.class);
        dispatcher = context.getBean(NotificationDispatcher.class);
        admin = context.getBean(NotificationAdmin.class);
        notifications = context.getBean(OfferNotifications.class);
    }

    @AfterEach
    void close() {
        context.close();
    }

    @Test
    void migrationLeavesHistoryAndDecisionsUntouchedAndNeverDispatchesBacklog() {
        assertThat(snapshot()).isEqualTo(history);
        assertThatThrownBy(() -> DB.update("""
                UPDATE offer_lifecycle SET notification_state='UNKNOWN',notification_attempted_at=now()
                WHERE actionable_url='https://fixture.invalid/pending'
                """)).isInstanceOf(DataAccessException.class);
        notifications.pending();
        notifications.digest();
        assertThat(queue.claim()).isNull();
        assertThat(Flyway.configure().dataSource(DB.getDataSource()).load().migrate().migrationsExecuted).isZero();
    }

    @Test
    void failedInsertRollsBackProcessingAndRetryCreatesExactlyOneIntentAcrossRoutes() {
        var claim = observe("atomic");
        DB.execute("ALTER TABLE notification_item ADD CONSTRAINT fixture_failure CHECK(false) NOT VALID");
        try {
            assertThatThrownBy(() -> finish(claim, INSTANT, 99)).isInstanceOf(DataAccessException.class);
            assertThat(queue.claim()).isNull();
        } finally {
            DB.execute("ALTER TABLE notification_item DROP CONSTRAINT fixture_failure");
        }
        finish(claim, INSTANT, 99);
        assertThat(offers.finish(claim, result(INSTANT, 99))).isEqualTo(OfferStore.Completion.STALE);
        notifications.pending();
        notifications.legacyFallback(claim.offer(), claim.revisionId());
        restart();
        statuses.add(200);
        dispatcher.dispatch();
        dispatcher.dispatch();
        assertThat(requests).singleElement().asString().contains("wait=true", "applied|", "reject|");
        assertThat(state(id(claim))).isEqualTo("SENT");
        assertThat(DB.queryForObject("SELECT message_id FROM notification_outbox WHERE id=?", String.class, id(claim))).isEqualTo("1234567");
        assertThat(DB.queryForObject("SELECT notification_state FROM offer_lifecycle WHERE offer_id=?", String.class, claim.offerId()))
                .isEqualTo("DELIVERED");
    }

    @Test
    void concurrentClaimsAreExclusiveAndOnlyUnstartedLeasesCanBeReclaimed() throws Exception {
        var claim = observe("concurrent");
        finish(claim, DIGEST, 70);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var one = workers.submit(notifications::pending);
            var two = workers.submit(notifications::digest);
            one.get();
            two.get();
            var a = workers.submit(queue::claim);
            var b = workers.submit(queue::claim);
            var first = a.get();
            var second = b.get();
            assertThat(first == null ^ second == null).isTrue();
            var old = first == null ? second : first;
            expire(old);
            restart();
            var next = queue.claim();
            assertThat(next.id()).isEqualTo(old.id());
            assertThat(next.token()).isNotEqualTo(old.token());
            assertThat(queue.begin(old)).isNull();
            assertThat(queue.begin(next)).isNotNull();
            expire(next);
            restart();
            assertThat(queue.claim()).isNull();
            assertThat(state(old.id())).isEqualTo("UNKNOWN");
            queue.settle(next, new DiscordDelivery.Outcome(DiscordDelivery.State.SENT, null, "42", 0));
            assertThat(state(old.id())).isEqualTo("SENT");
            assertThat(requests).isEmpty();
        }
    }

    @Test
    void decisionRevisionAndPermissionChangesCancelBeforeHttp() {
        for (String change : List.of("decision", "revision", "permission", "candidate")) {
            var claim = observe(change);
            finish(claim, INSTANT, 90);
            var lease = queue.claim();
            switch (change) {
                case "candidate" -> DB.update("UPDATE active_candidate_profile SET activation_version=activation_version+1");
                case "decision" -> offers.decideById(claim.offerId(), OfferStore.Decision.REJECTED);
                case "revision" -> offers.observe(claim.offer().withRawDescription("changed description"));
                case "permission" -> DB.update("UPDATE offer_lifecycle SET notifications_allowed=false WHERE offer_id=?", claim.offerId());
            }
            assertThat(queue.begin(lease)).isNull();
            assertThat(state(lease.id())).isEqualTo("CANCELLED");
        }
        assertThat(requests).isEmpty();
    }

    @Test
    void expiredListingIsCancelledEvenIfRevisionAndDecisionAreUnchanged() {
        var listing = new SourceMetadata.ListingDetails(null, null, null, null, null, "2024-01-01T00:00:00Z");
        var metadata = new SourceMetadata(null, null, null, null, null, null, null, null, listing);
        var item = offers.observe(JobOfferRecord.builder().sourceUrl("https://jobs.test/expired").title("expired")
                .sourcePlatform("feed").sourceMetadata(metadata).rawDescription("synthetic").build());
        var claim = offers.claimPending().stream().filter(c -> c.offerId().equals(item.offerId())).findFirst().orElseThrow();
        finish(claim, INSTANT, 99);
        dispatcher.dispatch();
        assertThat(requests).isEmpty();
        assertThat(state(id(claim))).isEqualTo("CANCELLED");
    }

    @Test
    void defaultConfigurationDoesNotRegisterDispatcher() {
        try (var disabled = new AnnotationConfigApplicationContext(NotificationDispatcher.class)) {
            assertThat(disabled.getBeansOfType(NotificationDispatcher.class)).isEmpty();
        }
    }

    @Test
    void persistentRateLimitBlocksOtherMessagesAndExhaustsRetryBudget() {
        var first = observe("limited");
        finish(first, INSTANT, 91);
        statuses.addAll(List.of(429, 429, 429, 429));
        dispatcher.dispatch();
        long id = id(first);
        assertThat(state(id)).isEqualTo("RETRY_WAIT");
        assertThat(DB.queryForObject("SELECT cooldown_until>now()+interval '10 seconds' FROM notification_control", Boolean.class)).isTrue();
        var second = observe("other");
        finish(second, INSTANT, 91);
        restart();
        dispatcher.dispatch();
        assertThat(requests).hasSize(1);
        for (int i = 0; i < 3; i++) {
            DB.update("UPDATE notification_control SET cooldown_until=NULL");
            DB.update("UPDATE notification_outbox SET due_at=now()-interval '1 hour' WHERE id=?", id);
            dispatcher.dispatch();
        }
        assertThat(state(id)).isEqualTo("DEAD_LETTER");
        assertThat(state(id(second))).isEqualTo("QUEUED");
        assertThat(admin.recover(id, new Decision(Unresolved.DEAD_LETTER, 0, Action.RETRY, false, null), () -> "owner")
                .getStatusCode().value()).isEqualTo(204);
        assertThat(state(id)).isEqualTo("QUEUED");
        assertThat(queue.claim()).isNull();
    }

    @Test
    void rateLimitedDigestKeepsItsPositionBeforeLaterParts() {
        var first = observe("leader" + "a".repeat(1150));
        finish(first, DIGEST, 85);
        var second = observe("trailer" + "b".repeat(1150));
        finish(second, DIGEST, 80);
        notifications.digest();
        statuses.addAll(List.of(429, 200, 200));
        dispatcher.dispatch();
        DB.update("UPDATE notification_control SET cooldown_until=NULL");
        assertThat(queue.claim()).isNull();
        DB.update("UPDATE notification_outbox SET due_at=now() WHERE id=?", id(first));
        dispatcher.dispatch();
        dispatcher.dispatch();
        assertThat(requests).hasSize(3);
        assertThat(requests.getFirst()).contains("leader").isEqualTo(requests.get(1));
        assertThat(requests.getLast()).contains("trailer");
    }

    @Test
    void operatorCanConfirmAnUncertainFallbackOrCancelARejectedPendingMessage() {
        var fallback = observe("fallback");
        finish(fallback, DIGEST, 75);
        notifications.legacyFallback(fallback.offer(), fallback.revisionId());
        var pending = observe("tracking");
        finish(pending, TRACKING, 51);
        notifications.pending();
        statuses.addAll(List.of(500, 403));
        dispatcher.dispatch();
        dispatcher.dispatch();
        assertThat(requests.getFirst()).contains("awaryjna");
        assertThat(requests.getLast()).contains("tracking");
        var confirm = new Decision(Unresolved.UNKNOWN, 0, Action.CONFIRM_SENT, false, "12345");
        assertThat(admin.recover(id(fallback), confirm, () -> "owner").getStatusCode().value()).isEqualTo(204);
        var cancel = new Decision(Unresolved.DEAD_LETTER, 0, Action.CANCEL, false, null);
        assertThat(admin.recover(id(pending), cancel, () -> "owner").getStatusCode().value()).isEqualTo(204);
        assertThat(state(id(fallback))).isEqualTo("SENT");
        assertThat(admin.detail(id(fallback)).getBody().toString()).contains("12345", "CONFIRM_SENT")
                .doesNotContain("jobs.test", "http://");
        assertThat(state(id(pending))).isEqualTo("CANCELLED");
        assertThat(queue.claim()).isNull();
    }

    @Test
    void recoveryOfUnconfirmedBotRequestNeverSwitchesToConfiguredWebhook() {
        var item = observe("bot");
        finish(item, INSTANT, 92);
        long id = id(item);
        DB.update("UPDATE notification_outbox SET state='UNKNOWN',attempts=1,transport='BOT' WHERE id=?", id);
        var retry = new Decision(Unresolved.UNKNOWN, 0, Action.RETRY, true, null);
        assertThat(admin.recover(id, retry, () -> "owner").getStatusCode().value()).isEqualTo(204);
        dispatcher.dispatch();
        assertThat(requests).isEmpty();
        assertThat(state(id)).isEqualTo("UNKNOWN");
    }

    @Test
    void partialDigestOmitsChangedMemberAndUnknownNeedsExplicitAuditedRecovery() {
        var first = observe("first" + "a".repeat(780));
        finish(first, DIGEST, 82);
        var removed = observe("rejected");
        finish(removed, DIGEST, 81);
        var second = observe("second" + "b".repeat(1150));
        finish(second, DIGEST, 80);
        notifications.digest();
        offers.decideById(removed.offerId(), OfferStore.Decision.APPLIED);
        statuses.addAll(List.of(200, 502, 200));
        dispatcher.dispatch();
        dispatcher.dispatch();
        restart();
        dispatcher.dispatch();
        assertThat(requests).hasSize(2);
        assertThat(requests.getFirst()).contains("first").doesNotContain("rejected", "second");
        assertThat(requests.getLast()).contains("second").doesNotContain("first");
        assertThat(state(id(first))).isEqualTo("SENT");
        assertThat(DB.queryForObject("SELECT cancelled FROM notification_item WHERE offer_id=?", Boolean.class, removed.offerId())).isTrue();
        long id = id(second);
        assertThat(state(id)).isEqualTo("UNKNOWN");
        assertThat(admin.status(0).getBody().toString()).contains("UNKNOWN").doesNotContain("jobs.test", "http://");
        assertThat(admin.recover(id, new Decision(Unresolved.UNKNOWN, 0, Action.RETRY, false, null), () -> "owner")
                .getStatusCode().value()).isEqualTo(400);
        var retry = new Decision(Unresolved.UNKNOWN, 0, Action.RETRY, true, null);
        assertThat(admin.recover(id, retry, () -> "owner").getStatusCode().value()).isEqualTo(204);
        assertThat(admin.recover(id, retry, () -> "owner").getStatusCode().value()).isEqualTo(409);
        restart();
        dispatcher.dispatch();
        assertThat(requests).hasSize(3);
        assertThat(requests.getLast()).isEqualTo(requests.get(1));
        assertThat(state(id)).isEqualTo("SENT");
        assertThat(DB.queryForObject("SELECT actor FROM notification_recovery WHERE notification_id=?", String.class, id))
                .isEqualTo("owner");
        assertThatThrownBy(() -> DB.update("DELETE FROM notification_recovery WHERE notification_id=?", id))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void expiredLeaseCannotStartHttpAfterSendingWasCommitted() {
        var item = observe("stale sender");
        finish(item, INSTANT, 90);
        var lease = queue.claim();
        var message = queue.begin(lease);
        assertThat(message).isNotNull();
        expire(lease);

        var outcome = delivery.send(message, DiscordDelivery.deadline(), () -> queue.canSend(lease));

        assertThat(outcome.error()).isEqualTo("HTTP_NOT_STARTED");
        assertThat(requests).isEmpty();
    }

    @Test
    void wholeHttpDeadlineCancelsTricklingBodyAndPreservesRateLimitHeader() throws Exception {
        var streamClosed = new CountDownLatch(1);
        server.createContext("/slow-rate-limit", http -> {
            try (http) {
                http.getRequestBody().readAllBytes();
                http.getResponseHeaders().set("Retry-After", "30");
                http.sendResponseHeaders(429, 0);
                for (int i = 0; i < 80; i++) {
                    http.getResponseBody().write(' ');
                    http.getResponseBody().flush();
                    Thread.sleep(100);
                }
            } catch (IOException cancelled) {
                streamClosed.countDown();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        try {
            var item = observe("slow response");
            var channel = new WorkDoneProperties.Webhook(true,
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/slow-rate-limit");
            var properties = new WorkDoneProperties(null, null, null,
                    new WorkDoneProperties.Discord(null, null, channel, channel), null, null);
            var transport = new DiscordDelivery(properties, new OfferContentBuilder(), new ObjectMapper(),
                    context.getBean("jobProviderHttpClient", CloseableHttpClient.class));
            var message = transport.render(OfferStore.NotificationRoute.INSTANT, UUID.randomUUID(),
                    List.of(new OfferStore.NotificationCandidate(item.revisionId(), item.offer())));
            long start = System.nanoTime();
            var outcome = transport.send(message, start + Duration.ofSeconds(2).toNanos(), () -> true);

            assertThat(outcome.error()).isEqualTo("HTTP_429");
            assertThat(outcome.cooldownSeconds()).isEqualTo(30);
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
            assertThat(streamClosed.await(3, TimeUnit.SECONDS)).isTrue();
        } finally {
            server.removeContext("/slow-rate-limit");
        }
    }

    @Test
    void lateResponseCannotOverwriteRecoveredGenerationAndLate429StillSetsCooldown() {
        var item = observe("late");
        finish(item, INSTANT, 90);
        var original = queue.claim();
        assertThat(queue.begin(original)).isNotNull();
        expire(original);
        assertThat(queue.claim()).isNull();
        var retry = new Decision(Unresolved.UNKNOWN, 0, Action.RETRY, true, null);
        assertThat(admin.recover(original.id(), retry, () -> "owner").getStatusCode().value()).isEqualTo(204);
        var replacement = queue.claim();
        assertThat(queue.begin(replacement)).isNotNull();

        queue.settle(original, new DiscordDelivery.Outcome(DiscordDelivery.State.SENT, null, "42", 0));
        queue.settle(original, new DiscordDelivery.Outcome(DiscordDelivery.State.RETRY_WAIT, "HTTP_429", null, 30));

        assertThat(state(original.id())).isEqualTo("SENDING");
        assertThat(DB.queryForObject("SELECT message_id FROM notification_outbox WHERE id=?", String.class, original.id())).isNull();
        assertThat(DB.queryForObject("SELECT cooldown_until > now()+interval '20 seconds' FROM notification_control",
                Boolean.class)).isTrue();
        queue.settle(replacement, new DiscordDelivery.Outcome(DiscordDelivery.State.SENT, null, "43", 0));
        assertThat(DB.queryForObject("SELECT message_id FROM notification_outbox WHERE id=?", String.class, replacement.id()))
                .isEqualTo("43");
    }

    @Test
    void late429ForExpiredCurrentAttemptMakesItSafeToRetry() {
        var item = observe("late rate limit");
        finish(item, INSTANT, 90);
        var lease = queue.claim();
        assertThat(queue.begin(lease)).isNotNull();
        expire(lease);

        queue.settle(lease, new DiscordDelivery.Outcome(DiscordDelivery.State.RETRY_WAIT, "HTTP_429", null, 30));

        assertThat(state(lease.id())).isEqualTo("RETRY_WAIT");
        assertThat(queue.claim()).isNull();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void changedDigestCannotReuseUncertainSendAndKeepsOriginalMembershipForConfirmation(boolean removeMember) {
        var first = observe("first stable member");
        var second = observe("second stable member");
        finish(first, DIGEST, 83);
        finish(second, DIGEST, 82);
        notifications.digest();
        statuses.add(502);
        dispatcher.dispatch();
        long id = id(first);
        assertThat(state(id)).isEqualTo("UNKNOWN");
        assertThat(id(second)).isEqualTo(id);
        var nonce = DB.queryForObject("SELECT nonce FROM notification_outbox WHERE id=?", UUID.class, id);
        var fingerprint = DB.queryForObject("SELECT payload_sha256 FROM notification_outbox WHERE id=?", String.class, id);
        if (removeMember) offers.decideById(second.offerId(), OfferStore.Decision.REJECTED);
        else DB.update("UPDATE offer_lifecycle SET priority_score=79 WHERE offer_id=?", second.offerId());
        var retry = new Decision(Unresolved.UNKNOWN, 0, Action.RETRY, true, null);
        assertThat(admin.recover(id, retry, () -> "owner").getStatusCode().value()).isEqualTo(204);

        restart();
        dispatcher.dispatch();

        assertThat(requests).hasSize(1);
        assertThat(state(id)).isEqualTo("UNKNOWN");
        assertThat(DB.queryForObject("SELECT nonce FROM notification_outbox WHERE id=?", UUID.class, id)).isEqualTo(nonce);
        assertThat(DB.queryForObject("SELECT payload_sha256 FROM notification_outbox WHERE id=?", String.class, id))
                .isEqualTo(fingerprint);
        assertThat(DB.queryForObject("SELECT cancelled FROM notification_item WHERE offer_id=?", Boolean.class, second.offerId())).isFalse();
        var confirm = new Decision(Unresolved.UNKNOWN, 1, Action.CONFIRM_SENT, false, "12345");
        assertThat(admin.recover(id, confirm, () -> "owner").getStatusCode().value()).isEqualTo(204);
        assertThat(DB.queryForObject("SELECT notification_state FROM offer_lifecycle WHERE offer_id=?", String.class, second.offerId()))
                .isEqualTo("DELIVERED");
        assertThat(DB.queryForList("SELECT action FROM notification_recovery WHERE notification_id=? ORDER BY generation", String.class, id))
                .containsExactly("RETRY", "CONFIRM_SENT");
    }

    private OfferStore.Claim observe(String title) {
        var observation = offers.observe(JobOfferRecord.builder().sourceUrl("https://jobs.test/" + UUID.randomUUID())
                .sourcePlatform("feed").title(title).companyName("Example").rawDescription("synthetic").build());
        return offers.claimPending().stream().filter(c -> c.offerId().equals(observation.offerId())).findFirst().orElseThrow();
    }

    private void finish(OfferStore.Claim claim, MatchingBand band, double priority) {
        assertThat(offers.finish(claim, result(band, priority))).isEqualTo(OfferStore.Completion.NOTIFICATION_ELIGIBLE);
    }

    private OfferStore.ProcessingResult result(MatchingBand band, double priority) {
        return new OfferStore.ProcessingResult(90d, priority, band, false);
    }

    private void expire(NotificationOutbox.Lease lease) {
        DB.update("UPDATE notification_outbox SET lease_until=now()-interval '1 minute' WHERE id=?", lease.id());
    }

    private long id(OfferStore.Claim claim) {
        return DB.queryForObject("SELECT notification_id FROM notification_item WHERE offer_id=?", Long.class, claim.offerId());
    }

    private String state(long id) {
        return DB.queryForObject("SELECT state FROM notification_outbox WHERE id=?", String.class, id);
    }
}
