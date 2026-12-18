package com.workdone.backend.interaction.discord;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.workdone.backend.common.config.WorkDoneProperties;
import com.workdone.backend.configuration.SearchProfile;
import com.workdone.backend.joboffer.analysis.OfferFingerprintFactory;
import com.workdone.backend.joboffer.analysis.TechStackExtractor;
import com.workdone.backend.joboffer.eligibility.Eligibility;
import com.workdone.backend.joboffer.manual.ManualOfferJson;
import com.workdone.backend.joboffer.manual.ManualOfferRequest;
import com.workdone.backend.joboffer.matching.AssessmentBatch;
import com.workdone.backend.joboffer.matching.JustJoinLeadPreview;
import com.workdone.backend.joboffer.matching.Qualification;
import com.workdone.backend.joboffer.matching.StructuredMatching;
import com.workdone.backend.joboffer.notification.DiscordDestination;
import com.workdone.backend.joboffer.orchestration.OfferEnricher;
import com.workdone.backend.joboffer.storage.JdbcOfferStore;
import com.workdone.backend.joboffer.storage.ManualOfferImports;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static com.workdone.backend.joboffer.storage.OfferStore.Decision.APPLIED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@Tag("notification-postgres")
class DiscordOfferPostgresTest {
    @EnableTransactionManagement(proxyTargetClass = true)
    static class Transactions {}

    private static final String DATABASE = "discord_" + UUID.randomUUID().toString().replace("-", "");
    private static final JdbcTemplate ADMIN = new JdbcTemplate(source("postgres"));
    private static final JdbcTemplate DB = new JdbcTemplate(source(DATABASE));
    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();
    private static final String DESCRIPTION = "Rozwój aplikacji Java oraz przygotowanie testów integracyjnych.";
    private static final AtomicInteger IDS = new AtomicInteger(100);
    private static AnnotationConfigApplicationContext context;

    @BeforeAll
    static void start() {
        ADMIN.execute("CREATE DATABASE " + DATABASE);
        Flyway.configure().dataSource(DB.getDataSource()).load().migrate();
        context = new AnnotationConfigApplicationContext();
        context.registerBean(JdbcTemplate.class, () -> DB);
        context.registerBean(JdbcTransactionManager.class, () -> new JdbcTransactionManager(DB.getDataSource()));
        context.registerBean(ObjectMapper.class, () -> JSON);
        context.registerBean(WorkDoneProperties.class, () -> new WorkDoneProperties(null, null, null, null, null, null));
        context.registerBean(StructuredMatching.class, () -> {
            var matching = mock(StructuredMatching.class);
            var qualification = new Qualification.Result(null, null, null, null, null,
                    List.of(new Qualification.Finding("java", "EXPERIENCE_UNVERIFIED", Qualification.State.UNKNOWN,
                            50, List.of(), null, null)), true, false, 65);
            var profile = new AssessmentBatch.Assessment(SearchProfile.Key.JAVA_BACKEND, UUID.randomUUID(), 1, null,
                    Eligibility.Outcome.REVIEW_REQUIRED, List.of(), qualification, 73.0, null, null, null, null, List.of());
            when(matching.previewWithActiveProfile(any())).thenReturn(Optional.of(new AssessmentBatch(1, null, 1, null,
                    Instant.EPOCH, "fixture", "fixture", AssessmentBatch.Status.RECOMMENDATION, null, List.of(profile),
                    profile.profile(), List.of(), false)));
            return matching;
        });
        context.registerBean(JustJoinLeadPreview.class, () -> mock(JustJoinLeadPreview.class));
        context.register(Transactions.class, DiscordOfferActions.class, DiscordOfferWrites.class,
                ManualOfferImports.class, ManualOfferJson.class, JdbcOfferStore.class, DiscordDestination.class,
                OfferEnricher.class, OfferFingerprintFactory.class, TechStackExtractor.class);
        context.refresh();
    }

    @AfterAll
    static void cleanup() {
        if (context != null) context.close();
        ADMIN.execute("DROP DATABASE " + DATABASE);
    }

    @Test
    void importDeduplicatesAcrossCallbacksAndDoesNotInventFieldsOrQueueDelivery() {
        var actions = context.getBean(DiscordOfferActions.class);
        var form = form("https://jobs.test/import", DESCRIPTION);
        String interactionId = nextId();
        var receipt = actions.submit(interactionId, "offer|submit", form);
        assertThat(receipt.toString()).contains("Oferta zapisana", "Dopasowanie: 73%", "JAVA_BACKEND",
                "REVIEW_REQUIRED", "EXPERIENCE_UNVERIFIED", "applied|id:")
                .doesNotContain("applied|https:");
        assertThat(actions.submit(interactionId, "offer|submit", form)).isNull();
        assertThat(actions.submit(nextId(), "offer|submit", form).toString()).contains("Oferta już istnieje");
        assertThat(DB.queryForMap("""
                SELECT r.title,r.company,r.location,l.notifications_allowed
                FROM offer_lifecycle l JOIN offer_content_revision r ON r.id=l.current_revision_id
                WHERE l.actionable_url='https://jobs.test/import'
                """)).containsEntry("title", null).containsEntry("company", null).containsEntry("location", null)
                .containsEntry("notifications_allowed", false);
        assertThat(actions.read(DiscordOfferActions.PENDING).toString()).contains("offer|view:");
    }

    @Test
    void reusesDraftAndChecksItsVersionWhenCompleting() {
        var actions = context.getBean(DiscordOfferActions.class);
        var url = "https://jobs.test/draft";
        var first = actions.submit(nextId(), "offer|submit", form(url, ""));
        String edit = JSON.valueToTree(first).at("/components/0/components/0/custom_id").textValue();
        assertThat(first.toString()).contains("Szkic zapisany").doesNotContain("applied|");
        assertThat(actions.submit(nextId(), "offer|submit", form(url, "krótko")).toString()).contains("Szkic już istnieje");
        String complete = edit.replace("offer|edit:", "offer|complete:");
        assertThat(actions.submit(nextId(), complete, form(null, "Za krótko.")).toString()).contains("Szkic zapisany");
        assertThat(actions.submit(nextId(), complete, form(null, DESCRIPTION)).toString()).contains("DRAFT_VERSION_CONFLICT");
        assertThat(actions.submit(nextId(), complete.replaceFirst(":1$", ":2"), form(null, DESCRIPTION)).toString())
                .contains("Oferta zapisana", "reject|id:");
        assertThat(actions.submit(nextId(), "offer|submit", form("file:///example", DESCRIPTION)).toString())
                .contains("INVALID_SOURCE_URL");
    }

    @Test
    void confirmsLegacyAliasAndUuidOnlyWhenRevisionCanBeProven() {
        var actions = context.getBean(DiscordOfferActions.class);
        var imports = context.getBean(ManualOfferImports.class);
        String alias = "https://jobs.test/legacy";
        var old = imports.create(ManualOfferRequest.fromText(alias, DESCRIPTION).normalize());
        assertThat(actions.decide(nextId(), DiscordOfferButtons.parse("applied|" + alias), null, null).toString())
                .contains("Zapisano decyzję: Aplikowano");
        assertThat(actions.decide(nextId(), DiscordOfferButtons.parse("applied|id:" + old.offerId()), null, null).toString())
                .contains("już zapisana");
        assertThat(actions.decide(nextId(), DiscordOfferButtons.parse("reject|id:" + old.offerId()), null, null).toString())
                .contains("już inną decyzję");

        var revised = imports.revise(old.offerId(), old.offerRevision(),
                ManualOfferRequest.fromText(alias, DESCRIPTION + " Zmieniony zakres.").normalize());
        assertThat(actions.decide(nextId(), DiscordOfferButtons.parse("applied|" + alias), null, null).toString())
                .contains("nieaktualna");
        assertThat(actions.decide(nextId(), DiscordOfferButtons.parse("reject|id:" + old.offerId() + ":" + old.offerRevision()),
                null, null).toString()).contains("nieaktualna");
        assertThat(actions.decide(nextId(), DiscordOfferButtons.parse("applied|id:" + revised.offerId() + ":" + revised.offerRevision()),
                "988", "777").toString()).contains("Brak dostępu");
    }

    @Test
    void concurrentReplayAndOppositeClicksProduceOneDecision() throws Exception {
        var imports = context.getBean(ManualOfferImports.class);
        var writes = context.getBean(DiscordOfferWrites.class);
        var offers = context.getBean(JdbcOfferStore.class);
        var manual = imports.create(ManualOfferRequest.fromText("https://jobs.test/concurrent", DESCRIPTION).normalize());
        String interactionId = nextId();
        var start = new CountDownLatch(1);
        var attempts = new AtomicInteger();
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var tasks = java.util.stream.IntStream.range(0, 8).mapToObj(index -> workers.submit(() -> {
                start.await();
                return writes.once(interactionId, () -> {
                    attempts.incrementAndGet();
                    return offers.decideFromDiscord(manual.offerId(), null, manual.offerRevision(), APPLIED, null, null);
                });
            })).toList();
            start.countDown();
            for (var task : tasks) task.get(10, TimeUnit.SECONDS);
        }
        assertThat(attempts).hasValue(1);
        assertThat(offers.decideFromDiscord(manual.offerId(), null, manual.offerRevision(),
                com.workdone.backend.joboffer.storage.OfferStore.Decision.REJECTED, null, null))
                .isEqualTo(JdbcOfferStore.DiscordDecisionResult.ALREADY_DECIDED);
        assertThat(DB.queryForObject("SELECT user_decision FROM offer_lifecycle WHERE offer_id=?", String.class, manual.offerId()))
                .isEqualTo("APPLIED");
    }

    private static DriverManagerDataSource source(String db) {
        return new DriverManagerDataSource("jdbc:postgresql://127.0.0.1:55439/" + db, "postgres", "fixture");
    }

    private static JsonNode form(String url, String description) {
        var fields = JSON.createArrayNode();
        if (url != null) input(fields.addObject(), "url", url);
        input(fields.addObject(), "description", description);
        return fields;
    }

    private static void input(com.fasterxml.jackson.databind.node.ObjectNode row, String id, String value) {
        row.put("type", 18).putObject("component").put("type", 4).put("custom_id", id).put("value", value);
    }

    private static String nextId() {
        return Integer.toString(IDS.incrementAndGet());
    }
}
