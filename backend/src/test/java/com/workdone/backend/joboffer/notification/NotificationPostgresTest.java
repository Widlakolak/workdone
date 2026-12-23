package com.workdone.backend.joboffer.notification;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.workdone.backend.common.config.WorkDoneProperties;
import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.model.SourceMetadata;
import com.workdone.backend.common.util.OfferContentBuilder;
import com.workdone.backend.common.util.RestClientConfig;
import com.workdone.backend.configuration.ConfigurationJson;
import com.workdone.backend.configuration.ConfigurationStore;
import com.workdone.backend.configuration.JdbcConfigurationStore;
import com.workdone.backend.configuration.LegacySettings;
import com.workdone.backend.configuration.NotificationSettings;
import com.workdone.backend.configuration.SearchProfile;
import com.workdone.backend.configuration.SettingsSnapshot;
import com.workdone.backend.joboffer.analysis.OfferFingerprintFactory;
import com.workdone.backend.joboffer.analysis.TechStackExtractor;
import com.workdone.backend.joboffer.eligibility.Eligibility;
import com.workdone.backend.joboffer.ingestion.rss.WwrMapper;
import com.workdone.backend.joboffer.manual.ManualOfferJson;
import com.workdone.backend.joboffer.manual.ManualOfferRequest;
import com.workdone.backend.joboffer.matching.AssessmentBatch;
import com.workdone.backend.joboffer.matching.NotificationRecommendation;
import com.workdone.backend.joboffer.matching.AssessmentController;
import com.workdone.backend.joboffer.matching.StructuredMatching;
import com.workdone.backend.joboffer.matching.semantic.SemanticService;
import com.workdone.backend.joboffer.storage.AssessmentHistory;
import com.workdone.backend.joboffer.storage.GmailNotifications;
import com.workdone.backend.profile.storage.CandidateStore;
import com.workdone.backend.profile.domain.CandidateDocuments.*;
import com.workdone.backend.joboffer.matching.MatchingVocabulary.Role;
import com.workdone.backend.joboffer.orchestration.OfferEnricher;
import com.workdone.backend.profile.service.CandidateProfileService;
import com.workdone.backend.joboffer.analysis.MatchingBand;
import com.workdone.backend.joboffer.storage.JdbcOfferStore;
import com.workdone.backend.joboffer.storage.NfjLeadHandoff;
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
import java.time.DayOfWeek;
import java.time.Instant;
import java.sql.Date;
import java.time.ZoneOffset;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static com.workdone.backend.configuration.SearchProfile.Key.*;
import static com.workdone.backend.joboffer.analysis.MatchingBand.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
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
    private ConfigurationStore configurations;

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
        assertThat(Flyway.configure().dataSource(DB.getDataSource()).target("22").load().migrate().migrationsExecuted).isOne();
        var historical = DB.queryForMap("""
                INSERT INTO notification_outbox(route,state,transport,attempts,last_error)
                VALUES ('INSTANT','UNKNOWN','BOT',1,'SEND_EXPIRED') RETURNING id,nonce
                """);
        assertThat(Flyway.configure().dataSource(DB.getDataSource()).load().migrate().migrationsExecuted).isEqualTo(11);
        assertThat(DB.queryForMap("""
                SELECT id,nonce FROM notification_outbox WHERE state='UNKNOWN' AND last_error='SEND_EXPIRED'
                AND delivery_target IS NULL AND transport='BOT' AND attempts=1
                """)).isEqualTo(historical);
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
        DB.update("DELETE FROM notification_instant_quota");
        DB.update("UPDATE notification_control SET cooldown_until=NULL");
        DB.update("UPDATE notification_outbox SET state='CANCELLED',lease_token=NULL,lease_until=NULL WHERE state IN ('CLAIMED','SENDING','QUEUED','RETRY_WAIT')");
        restart();
        configurations.bootstrap(() -> LegacySettings.from(context.getBean(WorkDoneProperties.class)));
        var active = configurations.active();
        if (active.revision().revision() != 1) configurations.activate(1, active.activationVersion());
    }

    private void restart() {
        restart("/fixture", true);
    }

    private void restart(String webhookPath, boolean globalEnabled) {
        if (context != null) context.close();
        context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("fixture", Map.of(
                "workdone.discord.instant.enabled", globalEnabled, "workdone.discord.digest.enabled", globalEnabled,
                "workdone.discord.dispatcher-enabled", "true", "workdone.gmail.enabled", "true",
                "workdone.gmail.leads-enabled", "true", "workdone.gmail.sources", "linkedin",
                "workdone.gmail.mailbox-key", "fixture")));
        var webhook = new WorkDoneProperties.Webhook(globalEnabled, "http://127.0.0.1:" + server.getAddress().getPort() + webhookPath);
        context.registerBean(WorkDoneProperties.class, () -> new WorkDoneProperties(null, null, null,
                new WorkDoneProperties.Discord(null, null, webhook, webhook), null, null));
        context.registerBean(JdbcTemplate.class, () -> DB);
        context.registerBean(JdbcTransactionManager.class, () -> new JdbcTransactionManager(DB.getDataSource()));
        context.registerBean(Clock.class, Clock::systemUTC);
        context.registerBean(ObjectMapper.class, () -> new ObjectMapper().findAndRegisterModules());
        context.registerBean(CandidateStore.class, () -> mock(CandidateStore.class));
        context.register(GmailNotifications.class, NotificationRecommendation.class, AssessmentHistory.class, Transactions.class, RestClientConfig.class, JdbcOfferStore.class, OfferContentBuilder.class,
                DiscordDestination.class, ConfigurationJson.class, JdbcConfigurationStore.class,
                NotificationAdmin.class, NotificationOutbox.class, NotificationDispatcher.class,
                DiscordDelivery.class, OfferNotifications.class, NotificationReporting.class,
                NfjLeadHandoff.class, ManualOfferJson.class, TechStackExtractor.class, OfferEnricher.class,
                OfferFingerprintFactory.class);
        context.refresh();
        offers = context.getBean(OfferStore.class);
        queue = context.getBean(NotificationOutbox.class);
        delivery = context.getBean(DiscordDelivery.class);
        dispatcher = context.getBean(NotificationDispatcher.class);
        admin = context.getBean(NotificationAdmin.class);
        notifications = context.getBean(OfferNotifications.class);
        configurations = context.getBean(ConfigurationStore.class);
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
    void reportCountsMessagesAndConfirmedOffersSeparatelyWithoutRecoveringOrSending() {
        var reporting = context.getBean(NotificationReporting.class);
        var before = reporting.snapshot();

        var a = observe("report-first-item");
        var b = observe("report-second-item");
        finish(a, DIGEST, 85);
        finish(b, DIGEST, 80);
        notifications.digest();
        assertThat(id(a)).isEqualTo(id(b));
        var digest = queue.claim();
        assertThat(queue.begin(digest)).isNotNull();
        queue.settle(digest, new DiscordDelivery.Outcome(DiscordDelivery.State.SENT, null, "8765432", 0));

        DB.update("""
                INSERT INTO notification_outbox(route,state,attempts) VALUES
                    ('PENDING','RETRY_WAIT',1),('PENDING','UNKNOWN',1),('PENDING','DEAD_LETTER',4)
                """);
        DB.update("""
                INSERT INTO notification_outbox(route,state,lease_token,lease_until)
                VALUES ('PENDING','CLAIMED',gen_random_uuid(),now()-interval '1 minute')
                """);
        DB.update("UPDATE notification_control SET cooldown_until=now()+interval '1 minute'");
        var report = reporting.snapshot();

        assertThat(report.confirmedOffers() - before.confirmedOffers()).isEqualTo(2);
        assertThat(report.lastConfirmedAt()).isNotNull();
        assertThat(report.cooldownUntil()).isAfter(Instant.now());
        for (var state : List.of(NotificationReporting.State.SENT, NotificationReporting.State.RETRY_WAIT,
                NotificationReporting.State.UNKNOWN, NotificationReporting.State.DEAD_LETTER)) {
            assertThat(report.counts().get(state) - before.counts().get(state)).isOne();
        }
        assertThat(report.counts().get(NotificationReporting.State.CLAIMED)).isOne();
        assertThat(reporting.snapshot()).isEqualTo(report);
        assertThat(DB.queryForObject("SELECT count(*) FROM notification_outbox WHERE state='CLAIMED'", Long.class)).isOne();
        assertThat(requests).isEmpty();
    }

    @Test
    void reviewUsesActiveVersionsWithoutChangingDeliveryOrRequeueing() throws Exception {
        activate(Map.of(), JAVA_BACKEND);
        var candidates = context.getBean(CandidateStore.class);
        long activation = DB.queryForObject("SELECT activation_version FROM active_candidate_profile", Long.class);
        when(candidates.active()).thenReturn(Optional.of(new CandidateStore.Pointer(1, activation)));
        when(candidates.version(1)).thenReturn(new CandidateStore.Version(1, 1, 1, Instant.EPOCH, List.of()));
        var matching = new StructuredMatching(configurations, candidates, Clock.systemUTC(), mock(SemanticService.class));
        var history = context.getBean(AssessmentHistory.class);
        var api = new AssessmentController(offers, matching, history, candidates);
        var item = observe("Java Backend Developer");
        finish(item, DIGEST, 80);
        var id = item.offerId();
        var before = DB.queryForMap("SELECT * FROM offer_lifecycle WHERE offer_id=?", id);
        assertThat(api.review(null, 10, false)).anyMatch(r -> id.equals(r.offerId()) && r.state().equals("MISSING"));
        assertThat(history.history(id, item.revisionId(), Long.MAX_VALUE, 5)).isEmpty();
        var result = api.reassess(id, item.revisionId());
        assertThat(api.review(null, 10, true)).anyMatch(r -> id.equals(r.offerId()) && r.state().equals("CURRENT")
                && result.savedId().equals(r.assessmentId()));
        assertThat(api.review(null, 10, false)).noneMatch(r -> id.equals(r.offerId()));
        assertThat(history.saveReview(id, item.revisionId(), result.assessment())).isEmpty();
        activate(Map.of(), JAVA_BACKEND);
        assertThat(api.review(null, 10, false)).anyMatch(r -> id.equals(r.offerId()) && r.state().equals("STALE"));
        assertThat(history.saveReview(id, item.revisionId(), result.assessment())).isEmpty();
        var next = matching.reassess(item.offer()).orElseThrow();
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = workers.submit(() -> history.saveReview(id, item.revisionId(), next));
            var b = workers.submit(() -> history.saveReview(id, item.revisionId(), next));
            assertThat(List.of(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS)))
                    .filteredOn(Optional::isPresent).hasSize(1);
        }
        assertThat(history.history(id, item.revisionId(), Long.MAX_VALUE, 5)).hasSize(2)
                .allMatch(ref -> "MANUAL".equals(ref.source()));
        assertThat(DB.queryForMap("SELECT * FROM offer_lifecycle WHERE offer_id=?", id)).isEqualTo(before);
        assertThat(DB.queryForObject("SELECT count(*) FROM notification_item WHERE offer_id=?", Integer.class, id)).isZero();
        offers.decideById(id, OfferStore.Decision.REJECTED);
        assertThat(api.review(null, 10, true)).noneMatch(r -> id.equals(r.offerId()));
    }

    @Test
    void sendsOnlyRecentIncompleteInterestOnceAcrossRestartAndRetry() {
        activate(Map.of(FULL_STACK, instant("111", 20), QA_TESTING, instant("222", 20)), JAVA_BACKEND, JAVA_BACKEND);
        DB.update("""
                INSERT INTO email_alert_lead(provider_namespace,external_id,canonical_url,title)
                SELECT 'linkedin', i::text,'https://www.linkedin.com/jobs/view/'||i, 'Java Backend Developer'
                FROM generate_series(8101,8103) i
                """);
        DB.update("""
                INSERT INTO email_alert_message(mailbox_key,message_id_sha256,parser_version,provider_namespace,
                    outcome,lead_count,inserted_count,duplicate_count,existing_offer_count,conflict_count,received_at)
                SELECT 'fixture',repeat(i::text,16),3,'linkedin','PARSED',1,1,0,0,0,
                    CASE i WHEN 8101 THEN now() WHEN 8102 THEN now()-interval '10 days' END
                FROM generate_series(8101,8103) i
                """);
        DB.update("""
                INSERT INTO email_alert_observation
                SELECT 'fixture',repeat(i::text,16),3,'linkedin',i::text FROM generate_series(8101,8103) i
                """);
        var gmail = context.getBean(GmailNotifications.class);
        gmail.enqueue();
        gmail.enqueue();
        assertThat(DB.queryForList("SELECT external_id FROM gmail_notification", String.class)).containsExactly("8101");
        var lease = queue.claim();
        var message = queue.begin(lease);
        assertThat(message.payload()).doesNotContainKey("components");
        assertThat(message.payload().toString()).contains("Gmail - do sprawdzenia", "JAVA_BACKEND", "brak firmy",
                "brak lokalizacji", "https://www.linkedin.com/jobs/view/8101", "allowed_mentions")
                .doesNotContain("pkt", "CV:", "8102", "8103");
        queue.settle(lease, DiscordDelivery.Outcome.failure(DiscordDelivery.State.RETRY_WAIT, "HTTP_429"));
        restart();
        DB.update("UPDATE notification_outbox SET due_at=now() WHERE id=?", lease.id());
        var retry = queue.claim();
        assertThat(queue.begin(retry).payload()).isEqualTo(message.payload());
        queue.settle(retry, new DiscordDelivery.Outcome(DiscordDelivery.State.SENT, null, "98765", 0));
        context.getBean(GmailNotifications.class).enqueue();
        assertThat(queue.claim()).isNull();

        // Pełna oferta pojawiła się już po rezerwacji leada.
        DB.update("UPDATE email_alert_message SET received_at=now() WHERE message_id_sha256=repeat('8102',16)");
        context.getBean(GmailNotifications.class).enqueue();
        var pending = queue.claim();
        assertThat(pending).isNotNull();
        offers.observe(JobOfferRecord.builder().sourceUrl("https://www.linkedin.com/jobs/view/8102")
                .externalId("8102").sourcePlatform("linkedin").title("Java Backend Developer")
                .rawDescription("Full description").companyName("Example").build());
        assertThat(queue.begin(pending)).isNull();
        assertThat(DB.queryForObject("SELECT state FROM notification_outbox WHERE id=?", String.class, pending.id()))
                .isEqualTo("CANCELLED");

        // Dwie rezerwacje już zużyły limit. Dwanaście nowszych pozycji QA nie może wyprzeć MAIN.
        DB.update("""
                INSERT INTO email_alert_lead(provider_namespace,external_id,canonical_url,title)
                SELECT 'linkedin', i::text,'https://www.linkedin.com/jobs/view/'||i,
                    CASE WHEN i<8203 THEN 'Java Backend Developer' ELSE 'QA Engineer' END
                FROM generate_series(8201,8214) i
                """);
        DB.update("""
                INSERT INTO email_alert_message(mailbox_key,message_id_sha256,parser_version,provider_namespace,
                    outcome,lead_count,inserted_count,duplicate_count,existing_offer_count,conflict_count,received_at)
                SELECT 'fixture',repeat(i::text,16),3,'linkedin','PARSED',1,1,0,0,0,
                    now()-(8215-i)*interval '1 minute' FROM generate_series(8201,8214) i
                """);
        DB.update("""
                INSERT INTO email_alert_observation
                SELECT 'fixture',repeat(i::text,16),3,'linkedin',i::text FROM generate_series(8201,8214) i
                """);
        // Ten sam URL i sprzeczne ID dostawcy nie potwierdzają wspólnej tożsamości.
        offers.observe(JobOfferRecord.builder().sourceUrl("https://www.linkedin.com/jobs/view/8202")
                .externalId("different").sourcePlatform("linkedin").title("Unrelated")
                .rawDescription("Full description").companyName("Example").build());
        var active = context.getBean(GmailNotifications.class);
        active.enqueue();
        active.enqueue();
        assertThat(DB.queryForList("SELECT external_id FROM gmail_notification ORDER BY notification_id", String.class))
                .containsExactly("8101", "8102", "8202", "8214", "8201", "8213", "8212", "8211", "8210", "8209");
        assertThat(DB.queryForObject("SELECT count(*) FROM offer_provider_identity WHERE external_id='8202'",
                Integer.class)).isZero();
        assertThat(queue.begin(queue.claim()).payload().get("content").toString())
                .contains("Gmail - do sprawdzenia", "8202").doesNotContain("Unrelated");
    }

    @Test
    void pinsCvBeforeDeliveryAndRetainsItAfterRestart() {
        var active = activate(Map.of(), JAVA_BACKEND);
        var candidates = context.getBean(CandidateStore.class);
        var revision = new Revision(UUID.randomUUID(), UUID.randomUUID(), "x", 1, Instant.EPOCH, Format.PDF,
                DocumentType.CV, ExtractionState.EXTRACTED, 3, "private.pdf");
        when(candidates.applicationDocuments()).thenReturn(List.of(new ApplicationDocument("private.pdf", revision,
                new ApplicationMetadata(TextLanguage.PL, List.of(Role.BACKEND_DEVELOPER)), null, List.of())));
        when(candidates.version(1)).thenReturn(mock(CandidateStore.Version.class));
        var claim = observe("Backend Developer");
        finishStructured(claim, active, INSTANT, JAVA_BACKEND);
        notifications.pending();
        assertThat(DB.queryForObject("SELECT recommendation::text FROM notification_item WHERE offer_id=?",
                String.class, claim.offerId())).contains(revision.id().toString(), "RECOMMENDED", "parserVersion")
                .doesNotContain("private.pdf");
        restart();
        var message = queue.begin(queue.claim());
        assertThat(message.payload().toString()).contains("CV: nr 1 PL").doesNotContain("private.pdf", revision.id().toString());
    }

    @Test
    void routesOnlyToThePrimaryProfileAndSupportsSharedChannelsAndTheGlobalDefault() {
        var active = activate(Map.of(JAVA_BACKEND, instant("111", 20), FULL_STACK, instant("222", 20),
                QA_TESTING, instant("111", 20), DATA_ANALYST, new NotificationSettings(false, null, null, null, null)),
                TECHNICAL_SUPPORT);
        when(context.getBean(CandidateStore.class).applicationDocuments()).thenAnswer(call -> {
            DB.execute("SELECT 1 / 0 AS private");
            return List.of();
        });
        var java = observe("java-profile");
        var fullStack = observe("full-stack-profile");
        var qa = observe("qa-profile");
        var inherited = observe("inherited-profile");
        var disabled = observe("disabled-profile");

        finishStructured(java, active, INSTANT, JAVA_BACKEND, FULL_STACK);
        finishStructured(fullStack, active, INSTANT, FULL_STACK, JAVA_BACKEND);
        finishStructured(qa, active, INSTANT, QA_TESTING);
        finishStructured(inherited, active, INSTANT, TECHNICAL_SUPPORT);
        finishStructured(disabled, active, INSTANT, DATA_ANALYST, FULL_STACK);
        notifications.pending();
        notifications.digest();

        assertThat(details(java)).containsEntry("profile_key", "JAVA_BACKEND").containsEntry("discord_channel_id", "111")
                .containsEntry("configuration_revision", active.revision().revision())
                .containsEntry("configuration_activation_version", active.activationVersion())
                .containsEntry("search_profile_revision", active.revision().configuration().profiles().get(JAVA_BACKEND));
        assertThat(details(fullStack)).containsEntry("profile_key", "FULL_STACK").containsEntry("discord_channel_id", "222");
        assertThat(details(qa)).containsEntry("profile_key", "QA_TESTING").containsEntry("discord_channel_id", "111");
        assertThat(details(inherited)).containsEntry("profile_key", "TECHNICAL_SUPPORT")
                .containsEntry("delivery_target", "GLOBAL_INSTANT").containsEntry("discord_channel_id", null);
        assertThat(DB.queryForObject("SELECT count(*) FROM notification_item WHERE offer_id IN (?,?,?,?,?)", Integer.class,
                java.offerId(), fullStack.offerId(), qa.offerId(), inherited.offerId(), disabled.offerId())).isEqualTo(4);

        var lease = queue.claim();
        var message = queue.begin(lease);
        assertThat(message.endpoint().address()).isEqualTo("111");
        assertThat(message.payload()).containsEntry("enforce_nonce", true);
        assertThat(message.payload().get("content").toString()).contains("Profil: JAVA_BACKEND", "CV: dobór niedostępny").doesNotContain("private");
        assertThat(requests).isEmpty();
    }

    @Test
    void decisionInDeliveryChannelRequiresTheMatchingSentOutboxMessage() {
        var active = activate(Map.of(JAVA_BACKEND, instant("111", 20)), null);
        var item = observe("decision channel");
        finishStructured(item, active, INSTANT, JAVA_BACKEND);
        var lease = queue.claim();
        assertThat(queue.begin(lease)).isNotNull();
        var store = context.getBean(JdbcOfferStore.class);
        var applied = OfferStore.Decision.APPLIED;
        assertThat(store.decideFromDiscord(item.offerId(), null, item.revisionId(), applied, "67890", "111"))
                .isEqualTo(JdbcOfferStore.DiscordDecisionResult.FORBIDDEN);

        queue.settle(lease, new DiscordDelivery.Outcome(DiscordDelivery.State.SENT, null, "67890", 0));
        assertThat(store.decideFromDiscord(item.offerId(), null, item.revisionId(), applied, "67890", "222"))
                .isEqualTo(JdbcOfferStore.DiscordDecisionResult.FORBIDDEN);
        assertThat(store.decideFromDiscord(item.offerId(), null, item.revisionId(), applied, "12345", "111"))
                .isEqualTo(JdbcOfferStore.DiscordDecisionResult.FORBIDDEN);
        assertThat(store.decideFromDiscord(item.offerId(), null, item.revisionId() + 1, applied, "67890", "111"))
                .isEqualTo(JdbcOfferStore.DiscordDecisionResult.STALE);
        assertThat(store.decideFromDiscord(item.offerId(), null, null, applied, "67890", "111"))
                .isEqualTo(JdbcOfferStore.DiscordDecisionResult.SAVED);
        restart();
        assertThat(context.getBean(JdbcOfferStore.class).decideFromDiscord(item.offerId(), null, item.revisionId(),
                applied, "67890", "111")).isEqualTo(JdbcOfferStore.DiscordDecisionResult.ALREADY_SAVED);
        assertThat(DB.queryForObject("""
                SELECT count(*) FROM discord_offer_decision d JOIN notification_item i USING(offer_id,revision_id,assessment_id)
                WHERE d.offer_id=? AND decision='APPLIED' AND decided_at IS NOT NULL
                """, Integer.class, item.offerId())).isOne();
        assertThat(requests).isEmpty();
    }

    @Test
    void explicitInstantIsIndependentOfGlobalFlagsAndSharesItsDailyQuotaWithPendingAfterRestart() {
        restart("/fixture", false);
        var active = activate(Map.of(JAVA_BACKEND, instant("111", 1), FULL_STACK, instant("222", 1)), TECHNICAL_SUPPORT);
        var first = observe("profile-quota-one");
        var overflow = observe("profile-quota-overflow");
        var independent = observe("profile-quota-other");
        var inherited = observe("profile-quota-inherited");
        finishStructured(first, active, INSTANT, JAVA_BACKEND);
        finishStructured(overflow, active, INSTANT, JAVA_BACKEND);
        finishStructured(independent, active, INSTANT, FULL_STACK);
        finishStructured(inherited, active, INSTANT, TECHNICAL_SUPPORT);
        restart("/fixture", false);
        notifications.pending();
        assertThat(details(first)).containsEntry("discord_channel_id", "111");
        assertThat(details(independent)).containsEntry("discord_channel_id", "222");
        assertThat(DB.queryForObject("SELECT count(*) FROM notification_item WHERE offer_id IN (?,?)", Integer.class,
                overflow.offerId(), inherited.offerId())).isZero();
        assertThat(requests).isEmpty();
    }

    @Test
    void profileDigestsRunIndependentlyAndCommitTheirCycleAndItemsOnlyOnceAcrossRestart() throws Exception {
        var active = activate(Map.of(JAVA_BACKEND, digest("111", "09:00", 1), FULL_STACK, digest("222", "18:00", 2)), null);
        var java = observe("profile-digest-first");
        var overflow = observe("profile-digest-overflow");
        var fullStack = observe("profile-digest-second");
        finishStructured(java, active, INSTANT, JAVA_BACKEND, FULL_STACK);
        finishStructured(overflow, active, DIGEST, JAVA_BACKEND);
        finishStructured(fullStack, active, DIGEST, FULL_STACK, JAVA_BACKEND);
        notifications.pending();
        notifications.digest();
        assertThat(queue.claim()).isNull();

        var morning = Instant.parse("2026-03-30T07:05:00Z");
        DB.execute("ALTER TABLE notification_item ADD CONSTRAINT fixture_cycle_failure CHECK(false) NOT VALID");
        try {
            schedule(morning);
            assertThat(DB.queryForObject("SELECT count(*) FROM notification_digest_cycle WHERE cycle_date='2026-03-30'",
                    Integer.class)).isZero();
        } finally {
            DB.execute("ALTER TABLE notification_item DROP CONSTRAINT fixture_cycle_failure");
        }
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = workers.submit(() -> schedule(morning));
            var b = workers.submit(() -> schedule(morning));
            a.get();
            b.get();
        }
        var javaId = id(java);
        assertThat(details(java)).containsEntry("delivery_target", "PROFILE_CHANNEL")
                .containsEntry("cycle_date", Date.valueOf("2026-03-30")).containsEntry("discord_channel_id", "111");
        assertThat(DB.queryForObject("SELECT count(*) FROM notification_item WHERE offer_id IN (?,?)", Integer.class,
                overflow.offerId(), fullStack.offerId())).isZero();
        var morningCycles = context.getBean(NotificationReporting.class).snapshot().latestProfileDigests();
        assertThat(morningCycles).filteredOn(cycle -> cycle.profile() == FULL_STACK).singleElement()
                .satisfies(cycle -> assertThat(cycle.outboxMessages()).isZero());
        restart();
        var evening = Instant.parse("2026-03-30T16:01:00Z");
        var eveningScheduler = schedule(evening);
        assertThat(id(java)).isEqualTo(javaId);
        assertThat(details(fullStack)).containsEntry("discord_channel_id", "222");
        assertThat(DB.queryForObject("SELECT count(*) FROM notification_item WHERE offer_id=?", Integer.class,
                overflow.offerId())).isZero();
        assertThat(admin.status(0).getBody().toString()).contains("profileDigestCycles", "JAVA_BACKEND", "FULL_STACK");
        var cycles = context.getBean(NotificationReporting.class).snapshot().latestProfileDigests();
        assertThat(cycles).filteredOn(cycle -> cycle.profile() == JAVA_BACKEND).singleElement().satisfies(cycle -> {
            assertThat(cycle.dueAt()).isEqualTo(Instant.parse("2026-03-30T07:00:00Z"));
            assertThat(cycle.outboxMessages()).isOne();
            assertThat(cycle.finishedAt()).isNull();
        });
        var processCycles = new NotificationReporting(DB, Optional.of(eveningScheduler), true)
                .snapshot().latestProfileDigests();
        assertThat(processCycles).filteredOn(cycle -> cycle.profile() == FULL_STACK).singleElement().satisfies(cycle -> {
            assertThat(cycle.outboxMessages()).isOne();
            assertThat(cycle.finishedAt()).isEqualTo(evening);
        });

        var firstPart = queue.claim();
        assertThat(firstPart.id()).isEqualTo(javaId);
        assertThat(queue.begin(firstPart)).isNotNull();
        queue.settle(firstPart, new DiscordDelivery.Outcome(DiscordDelivery.State.RETRY_WAIT, "CONNECT_FAILED", null, 0));
        DB.update("UPDATE notification_outbox SET due_at=now()+interval '1 hour' WHERE id=?", javaId);
        assertThat(queue.claim().id()).isEqualTo(id(fullStack));

        var updated = activate(Map.of(JAVA_BACKEND, digest("555", "09:01", 1)), null);
        var newOffer = observe("profile-digest-after-activation");
        finishStructured(newOffer, updated, DIGEST, JAVA_BACKEND);
        schedule(Instant.parse("2026-03-30T16:05:00Z"));
        assertThat(DB.queryForObject("SELECT count(*) FROM notification_item WHERE offer_id=?", Integer.class,
                newOffer.offerId())).isZero();
        restart();
        schedule(Instant.parse("2026-04-06T08:00:00Z"));
        assertThat(details(newOffer)).containsEntry("discord_channel_id", "555");
        assertThat(requests).isEmpty();
    }

    @Test
    void activationCancelsAnOldStructuredReservationAndOnlyNewOffersUseTheNewChannel() {
        var old = activate(Map.of(JAVA_BACKEND, instant("111", 20)), null);
        var first = observe("old-profile-channel");
        finishStructured(first, old, INSTANT, JAVA_BACKEND);
        var lease = queue.claim();
        var started = queue.begin(lease);
        assertThat(started.endpoint().address()).isEqualTo("111");
        queue.settle(lease, new DiscordDelivery.Outcome(DiscordDelivery.State.RETRY_WAIT, "HTTP_429", null, 0));

        var updated = activate(Map.of(JAVA_BACKEND, instant("555", 20)), null);
        var second = observe("new-profile-channel");
        finishStructured(second, updated, INSTANT, JAVA_BACKEND);
        DB.update("UPDATE notification_outbox SET due_at=now()-interval '1 hour' WHERE id=?", lease.id());
        restart();
        var retry = queue.claim();
        assertThat(retry.id()).isEqualTo(lease.id());
        assertThat(queue.begin(retry)).isNull();
        assertThat(state(lease.id())).isEqualTo("CANCELLED");
        assertThat(details(first)).containsEntry("discord_channel_id", "111");
        assertThat(queue.begin(queue.claim()).endpoint().address()).isEqualTo("555");
        assertThat(requests).isEmpty();
    }

    @Test
    void eligibleNfjHandoffQueuesOneInstantItemAndReplayKeepsIt() {
        var active = activate(Map.of(JAVA_BACKEND, instant("111", 20)), null);
        DB.update("""
                INSERT INTO email_alert_lead (provider_namespace, external_id, canonical_url, title)
                VALUES ('nofluffjobs', 'java-fixture', 'https://nofluffjobs.com/pl/job/java-fixture', 'Java Engineer')
                """);
        var handoff = context.getBean(NfjLeadHandoff.class);
        var request = ManualOfferRequest.fromText(null,
                "Build and maintain Java and Spring services. The role includes API design and integration testing.").normalize();
        var created = handoff.submit("java-fixture", request);
        assertThat(created.observation()).isEqualTo(NfjLeadHandoff.Outcome.CREATED);
        var claim = offers.claimPending().stream().filter(c -> c.offerId().equals(created.offerId())).findFirst().orElseThrow();
        assertThat(claim.revisionId()).isEqualTo(created.offerRevision());

        finishStructured(claim, active, INSTANT, JAVA_BACKEND);
        var queued = DB.queryForMap("""
                SELECT n.id, n.route, n.state, a.offer_revision_id
                FROM notification_item i
                JOIN notification_outbox n ON n.id=i.notification_id
                JOIN offer_assessment_batch a ON a.id=i.assessment_id
                WHERE i.offer_id=? AND i.revision_id=?
                """, created.offerId(), created.offerRevision());
        assertThat(queued).containsEntry("route", "INSTANT").containsEntry("state", "QUEUED")
                .containsEntry("offer_revision_id", created.offerRevision());

        var replay = handoff.submit("java-fixture", request);
        assertThat(replay).isEqualTo(new NfjLeadHandoff.Result(created.offerId(), created.offerRevision(),
                created.canonicalUrl(), created.observation(), true));
        assertThat(id(claim)).isEqualTo((Long) queued.get("id"));
        assertThat(state(id(claim))).isEqualTo("QUEUED");
        assertThat(requests).isEmpty();
    }

    @Test
    void globalWebhookChangeAfterAnAttemptCannotRedirectEvenASafeRetry() {
        var first = observe("old-global-webhook");
        finish(first, INSTANT, 99);
        var lease = queue.claim();
        assertThat(queue.begin(lease)).isNotNull();
        queue.settle(lease, new DiscordDelivery.Outcome(DiscordDelivery.State.RETRY_WAIT, "CONNECT_FAILED", null, 0));
        DB.update("UPDATE notification_outbox SET due_at=now()-interval '1 hour' WHERE id=?", lease.id());
        restart("/different-webhook", true);
        assertThat(queue.begin(queue.claim())).isNull();
        assertThat(state(lease.id())).isEqualTo("DEAD_LETTER");
        assertThat(admin.detail(lease.id()).getBody().toString()).contains("DESTINATION_CHANGED", "GLOBAL_INSTANT")
                .doesNotContain("different-webhook", "destination_sha256", "http://");
        assertThat(requests).isEmpty();
    }

    private ConfigurationStore.Active activate(Map<SearchProfile.Key, NotificationSettings> overrides, SearchProfile.Key inherited) {
        return activate(overrides, inherited, null);
    }

    private ConfigurationStore.Active activate(Map<SearchProfile.Key, NotificationSettings> overrides,
                                                SearchProfile.Key inherited, SearchProfile.Key main) {
        var previous = configurations.active();
        var draft = previous.revision().configuration();
        var profiles = new EnumMap<SearchProfile.Key, Integer>(SearchProfile.Key.class);
        profiles.putAll(draft.profiles());
        for (var profile : configurations.profiles()) {
            if (profile.key() != inherited && !overrides.containsKey(profile.key())) continue;
            var settings = profile.settings();
            var updated = configurations.createProfile(profile.key(), new SearchProfile.NewRevision(profile.revision(),
                    new SearchProfile.Settings(1, settings.displayName(), true,
                            profile.key() == main ? com.workdone.backend.configuration.Preferences.Priority.MAIN
                                    : settings.priority(), settings.roles(),
                            settings.criteria(), settings.preferences(), overrides.get(profile.key()))));
            profiles.put(profile.key(), updated.revision());
        }
        var settings = draft.settings();
        var next = configurations.create(new ConfigurationStore.Draft(new SettingsSnapshot(1, settings.legacy(),
                settings.globalPreferences(), settings.globalCriteria(), SettingsSnapshot.MatchingMode.STRUCTURED_V1), profiles));
        return configurations.activate(next.revision(), previous.activationVersion());
    }

    private static NotificationSettings instant(String channel, int limit) {
        return new NotificationSettings(true, channel, NotificationSettings.Mode.INSTANT, null, limit);
    }

    private static NotificationSettings digest(String channel, String time, int limit) {
        return new NotificationSettings(true, channel, NotificationSettings.Mode.DIGEST,
                new NotificationSettings.Schedule(List.of(DayOfWeek.MONDAY), time), limit);
    }

    private void finishStructured(OfferStore.Claim claim, ConfigurationStore.Active active, MatchingBand band,
                                  SearchProfile.Key primary, SearchProfile.Key... secondary) {
        var keys = new java.util.ArrayList<SearchProfile.Key>();
        keys.add(primary);
        keys.addAll(List.of(secondary));
        var assessments = keys.stream().map(key -> {
            var profile = configurations.profile(key, active.revision().configuration().profiles().get(key));
            return new AssessmentBatch.Assessment(key, profile.id(), profile.revision(), profile.settings().priority(),
                    Eligibility.Outcome.ELIGIBLE, List.of(), null, 95d, null, band == INSTANT ? 95d : 80d, band,
                    new AssessmentBatch.Restrictions(band == INSTANT, band == INSTANT, true, List.of()), List.of());
        }).toList();
        var batch = new AssessmentBatch(active.revision().revision(), active.activationVersion(), 1,
                DB.queryForObject("SELECT activation_version FROM active_candidate_profile", Long.class),
                Instant.parse("2026-03-30T06:00:00Z"), "fixture", "fixture", AssessmentBatch.Status.RECOMMENDATION,
                null, assessments, primary, List.of(), false);
        assertThat(offers.finishStructured(claim, batch)).isEqualTo(OfferStore.Completion.NOTIFICATION_ELIGIBLE);
    }

    private ProfileDigestScheduler schedule(Instant now) {
        var candidate = mock(CandidateProfileService.class);
        when(candidate.hasApprovedProfile()).thenReturn(true);
        var scheduler = new ProfileDigestScheduler(configurations, candidate, offers, notifications, Clock.fixed(now, ZoneOffset.UTC));
        scheduler.enqueueDue();
        return scheduler;
    }

    private Map<String, Object> details(OfferStore.Claim claim) {
        return DB.queryForMap("""
                SELECT p.profile_key,n.discord_channel_id,n.delivery_target,n.configuration_revision,
                    n.configuration_activation_version,n.search_profile_revision,n.cycle_date
                FROM notification_outbox n JOIN notification_item i ON i.notification_id=n.id
                LEFT JOIN search_profile p ON p.id=n.search_profile_id WHERE i.offer_id=?
                """, claim.offerId());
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
        assertThat(requests).singleElement().asString().contains("wait=true", claim.offer().sourceUrl()).doesNotContain("components");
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
            var transport = new DiscordDelivery(new DiscordDestination(properties), new OfferContentBuilder(), new ObjectMapper(),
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
    void retriesAnExactlyMatchingOldButtonPayloadAcrossUpgrade() {
        var item = observe("old button payload");
        finish(item, INSTANT, 90);
        var original = queue.claim();
        var members = offers.lockForDelivery(original.id(), original.route());
        var legacy = delivery.render(original.route(), original.nonce(), members, original.target(), original.profile(), true);
        assertThat(legacy.payload().toString()).contains("applied|https://jobs.test/");
        String legacyHash = delivery.fingerprint(legacy, members);
        assertThat(queue.begin(original)).isNotNull();
        DB.update("UPDATE notification_outbox SET payload_sha256=? WHERE id=?", legacyHash, original.id());
        expire(original);
        assertThat(queue.claim()).isNull();
        var retry = new Decision(Unresolved.UNKNOWN, 0, Action.RETRY, true, null);
        assertThat(admin.recover(original.id(), retry, () -> "owner").getStatusCode().value()).isEqualTo(204);

        var replacement = queue.claim();
        assertThat(replacement.nonce()).isEqualTo(original.nonce());
        assertThat(queue.begin(replacement)).isEqualTo(legacy);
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

    @Test
    void wwrNormalizationPreservesIdentityHistoryAndNotificationGuards() {
        var enricher = context.getBean(OfferEnricher.class);
        var legacy = enricher.withSimilarityHint(JobOfferRecord.builder().sourcePlatform("WeWorkRemotely")
                .sourceUrl("https://jobs.test/remote-jobs/example").externalId("wwr-18")
                .ingestionProvider("RSS_AGGREGATOR").title("Example: Engineer").techStack(List.of())
                .rawDescription("<b>Headquarters:</b> USA<br>Java")
                .sourceMetadata(SourceMetadata.reported(null, "REMOTE", null, null, null)).build());
        var first = offers.observe(legacy);
        var id = first.offerId();
        var initial = offers.claimPending().stream().filter(c -> id.equals(c.offerId())).findFirst().orElseThrow();
        finish(initial, INSTANT, 90);
        long notification = id(initial);
        var normalized = enricher.withSimilarityHint(WwrMapper.normalize(legacy, "backend"));
        assertThat(normalized.fingerprint()).isNotEqualTo(legacy.fingerprint());
        var changed = offers.observe(normalized);
        assertThat(changed.state()).isEqualTo(OfferStore.ObservationState.UPDATED);
        assertThat(changed.offerId()).isEqualTo(id);
        assertThat(offers.findRevision(id, first.revisionId()).orElseThrow().title()).isEqualTo(legacy.title());
        assertThat(offers.observe(normalized).state()).isEqualTo(OfferStore.ObservationState.UNCHANGED);
        var claim = offers.claimPending().stream().filter(c -> id.equals(c.offerId())).findFirst().orElseThrow();
        assertThat(claim.offer().externalId()).isEqualTo("wwr-18");
        assertThat(claim.offer().sourceUrl()).isEqualTo(legacy.sourceUrl());
        var metadata = normalized.withSourceMetadata(legacy.sourceMetadata());
        assertThat(offers.observe(metadata).revisionId()).isEqualTo(changed.revisionId());
        assertThat(offers.finish(claim, result(INSTANT, 90))).isEqualTo(OfferStore.Completion.STORED);
        assertThat(offers.decideById(id, OfferStore.Decision.APPLIED)).isTrue();
        var updated = offers.observe(metadata);
        assertThat(updated.state()).isEqualTo(OfferStore.ObservationState.UPDATED);
        assertThat(offers.observe(metadata.withExternalId("other")).state()).isEqualTo(OfferStore.ObservationState.CONFLICT);
        assertThat(DB.queryForMap("SELECT user_decision, processing_state, notifications_allowed FROM offer_lifecycle WHERE offer_id=?", id))
                .containsEntry("user_decision", "APPLIED").containsEntry("processing_state", "PROCESSED")
                .containsEntry("notifications_allowed", false);
        assertThat(DB.queryForList("SELECT notification_id FROM notification_item WHERE offer_id=?", Long.class, id))
                .containsExactly(notification);
        assertThat(DB.queryForObject("SELECT count(*) FROM offer_content_revision WHERE offer_id=?", Integer.class, id))
                .isEqualTo(3);
    }

    @Test
    void wwrWithoutGuidKeepsDecisionAndInvalidatesClaimOnMaterialChange() {
        var old = JobOfferRecord.builder().sourcePlatform("WeWorkRemotely").ingestionProvider("RSS_AGGREGATOR")
                .sourceUrl("https://jobs.test/remote-jobs/no-guid").title("Example: Backend Engineer")
                .sourceMetadata(SourceMetadata.reported(null, "REMOTE", null, null, null))
                .rawDescription("").techStack(List.of()).build();
        var first = offers.observe(old);
        var id = first.offerId();
        assertThat(offers.decideById(id, OfferStore.Decision.REJECTED)).isTrue();
        var claim = offers.claimPending().stream().filter(c -> id.equals(c.offerId())).findFirst().orElseThrow();
        var normalized = WwrMapper.normalize(old, "backend");
        var update = offers.observe(normalized);
        assertThat(update.offerId()).isEqualTo(id);
        assertThat(update.state()).isEqualTo(OfferStore.ObservationState.UPDATED);
        assertThat(offers.finish(claim, result(INSTANT, 90))).isEqualTo(OfferStore.Completion.STALE);
        assertThat(offers.observe(normalized).revisionId()).isEqualTo(update.revisionId());
        assertThat(DB.queryForMap("SELECT user_decision, notifications_allowed FROM offer_lifecycle WHERE offer_id=?", id))
                .containsEntry("user_decision", "REJECTED").containsEntry("notifications_allowed", false);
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
