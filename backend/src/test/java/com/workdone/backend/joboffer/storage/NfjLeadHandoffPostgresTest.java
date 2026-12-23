package com.workdone.backend.joboffer.storage;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.joboffer.analysis.MatchingBand;
import com.workdone.backend.joboffer.analysis.OfferFingerprintFactory;
import com.workdone.backend.joboffer.analysis.TechStackExtractor;
import com.workdone.backend.joboffer.manual.ManualOfferException;
import com.workdone.backend.joboffer.manual.ManualOfferJson;
import com.workdone.backend.joboffer.manual.ManualOfferRequest;
import com.workdone.backend.joboffer.matching.AssessmentBatch;
import com.workdone.backend.joboffer.orchestration.OfferEnricher;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Tag("gmail-postgres")
class NfjLeadHandoffPostgresTest {
    private static final String DATABASE = "nfj_handoff_" + UUID.randomUUID().toString().replace("-", "");
    private static final JdbcTemplate ADMIN = new JdbcTemplate(source("postgres"));
    private static final JdbcTemplate DB = new JdbcTemplate(source(DATABASE));
    private static final String DESCRIPTION = "Zadania obejmują obsługę klientów i konfigurację drukarek. Wymagamy pracy stacjonarnej w Łodzi.";
    private static AnnotationConfigApplicationContext context;
    private static boolean databaseCreated;

    @EnableTransactionManagement(proxyTargetClass = true)
    static class Transactions {}

    @BeforeAll
    static void migrate() {
        ADMIN.execute("CREATE DATABASE " + DATABASE);
        databaseCreated = true;
        Flyway.configure().dataSource(DB.getDataSource()).target("27").load().migrate();
        insertLead("before-migration");
        DB.update("INSERT INTO email_alert_message VALUES ('test', repeat('a',64), 2, 'PARSED', 1, 1, 0, 0, 0)");
        assertThat(Flyway.configure().dataSource(DB.getDataSource()).target("28").load().migrate().migrationsExecuted).isOne();
        var lead = DB.queryForMap("SELECT * FROM email_alert_lead");
        var message = DB.queryForMap("SELECT * FROM email_alert_message");
        assertThat(Flyway.configure().dataSource(DB.getDataSource()).load().migrate().migrationsExecuted).isEqualTo(5);
        assertThat(DB.queryForMap("SELECT * FROM email_alert_lead")).containsAllEntriesOf(lead)
                .containsEntry("first_observed_at", null).containsEntry("last_observed_at", null);
        assertThat(DB.queryForMap("SELECT * FROM email_alert_message")).containsAllEntriesOf(message);
        assertThat(DB.queryForObject("SELECT count(*) FROM email_alert_observation", Integer.class)).isZero();
        DB.update("INSERT INTO configuration_revision(revision,settings) VALUES (1,'{}')");
        DB.update("INSERT INTO active_configuration(revision) VALUES (1)");
        DB.update("INSERT INTO candidate_profile_version(version,facts) VALUES (1,'{}')");
        DB.update("INSERT INTO candidate_approved VALUES (1,1,1,repeat('a',64))");
        DB.update("INSERT INTO active_candidate_profile(version) VALUES (1)");
        context = openContext();
    }

    @AfterAll
    static void close() {
        if (context != null) context.close();
        if (databaseCreated) ADMIN.execute("DROP DATABASE " + DATABASE);
    }

    @Test
    void preservesGmailHistoryAndReplaysAfterRestartWithoutAnotherAssessmentOrNotification() {
        var leadBefore = DB.queryForMap("SELECT * FROM email_alert_lead WHERE external_id='before-migration'");
        var messageBefore = DB.queryForMap("SELECT * FROM email_alert_message");
        var created = handoff().submit("before-migration", request(DESCRIPTION));
        assertThat(DB.queryForObject("SELECT notifications_allowed FROM offer_lifecycle WHERE offer_id=?",
                Boolean.class, created.offerId())).isTrue();
        var claim = claim(created.offerId());
        assertThat(claim.offer().externalId()).isEqualTo("before-migration");
        assertThat(claim.offer().sourcePlatform()).isEqualTo("nofluffjobs");
        assertThat(claim.offer().sourceUrl()).isEqualTo(url("before-migration"));
        assertThat(claim.offer().rawDescription()).isEqualTo(DESCRIPTION);

        var config = DB.queryForMap("SELECT revision, activation_version FROM active_configuration WHERE singleton");
        var candidateActivation = DB.queryForObject("SELECT activation_version FROM active_candidate_profile", Long.class);
        var assessment = new AssessmentBatch((Integer) config.get("revision"), (Long) config.get("activation_version"), 1,
                candidateActivation, Instant.now(), "test", "test", AssessmentBatch.Status.NO_APPLICABLE_PROFILE,
                null, List.of(), null, List.of(), false);
        assertThat(offers().finishStructured(claim, assessment)).isEqualTo(OfferStore.Completion.STORED);

        try (var restarted = openContext()) {
            var replay = restarted.getBean(NfjLeadHandoff.class).submit("before-migration", request("<p>" + DESCRIPTION + "</p>"));
            assertThat(replay).isEqualTo(new NfjLeadHandoff.Result(created.offerId(), created.offerRevision(),
                    created.canonicalUrl(), NfjLeadHandoff.Outcome.CREATED, true));
            assertThat(restarted.getBean(JdbcOfferStore.class).claimPending()).noneMatch(next -> next.offerId().equals(created.offerId()));
        }
        assertThat(DB.queryForMap("SELECT * FROM email_alert_lead WHERE external_id='before-migration'")).isEqualTo(leadBefore);
        assertThat(DB.queryForMap("SELECT * FROM email_alert_message")).isEqualTo(messageBefore);
        assertThat(count("SELECT count(*) FROM offer_content_revision WHERE offer_id=?", created.offerId())).isOne();
        assertThat(count("SELECT count(*) FROM offer_assessment_batch WHERE offer_id=? AND offer_revision_id=? AND status='NO_APPLICABLE_PROFILE'",
                created.offerId(), created.offerRevision())).isOne();
        assertThat(count("SELECT count(*) FROM notification_item WHERE offer_id=?", created.offerId())).isZero();
        assertThat(DB.queryForObject("SELECT notifications_allowed FROM offer_lifecycle WHERE offer_id=?",
                Boolean.class, created.offerId())).isFalse();
    }

    @Test
    void concurrentRequestsGetOneReceiptAndRevision() throws Exception {
        insertLead("concurrent");
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(2)) {
            Callable<NfjLeadHandoff.Result> submit = () -> {
                ready.countDown();
                if (!start.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Timed out waiting to start");
                return handoff().submit("concurrent", request(DESCRIPTION));
            };
            var first = workers.submit(submit);
            var second = workers.submit(submit);
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            var results = List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
            assertThat(results).extracting(NfjLeadHandoff.Result::replayed).containsExactlyInAnyOrder(false, true);
            assertThat(results).extracting(NfjLeadHandoff.Result::offerId).containsOnly(results.getFirst().offerId());
            assertThat(results).extracting(NfjLeadHandoff.Result::offerRevision).containsOnly(results.getFirst().offerRevision());
            assertThat(count("SELECT count(*) FROM offer_content_revision WHERE offer_id=?", results.getFirst().offerId())).isOne();
            assertThat(count("SELECT count(*) FROM nfj_lead_handoff WHERE external_id='concurrent'")).isOne();
        }
    }

    @Test
    void rejectsConflictingUrlAndProviderOwners() {
        insertLead("conflict");
        offers().observe(providerOffer(url("conflict"), "another-source", "other"));
        offers().observe(providerOffer(url("different-url"), "nofluffjobs", "conflict"));
        assertError("conflict", request(DESCRIPTION), "OFFER_IDENTITY_OR_CONTENT_CONFLICT");
        assertThat(count("SELECT count(*) FROM nfj_lead_handoff WHERE external_id='conflict'")).isZero();
    }

    @Test
    void bindsCompatibleExistingRevisionAndRejectsChangedReplay() {
        insertLead("existing");
        var existing = offers().observe(providerOffer(url("existing"), "nofluffjobs", "existing"));
        assertError("existing", request(DESCRIPTION + " Inna treść."), "OFFER_IDENTITY_OR_CONTENT_CONFLICT");
        var result = handoff().submit("existing", request(DESCRIPTION));
        assertThat(result).isEqualTo(new NfjLeadHandoff.Result(existing.offerId(), existing.revisionId(), url("existing"),
                NfjLeadHandoff.Outcome.EXISTING, false));
        assertError("existing", request(DESCRIPTION + " Inna treść."), "LEAD_HANDOFF_CONTENT_CONFLICT");
        assertThat(count("SELECT count(*) FROM offer_content_revision WHERE offer_id=?", existing.offerId())).isOne();
    }

    @Test
    void rollsBackOfferIdentityRevisionAndLifecycleWhenReceiptFails() {
        insertLead("rollback");
        DB.execute("ALTER TABLE nfj_lead_handoff ADD CONSTRAINT fixture_failure CHECK (external_id <> 'rollback')");
        try {
            int offersBefore = count("SELECT count(*) FROM job_offers");
            int revisionsBefore = count("SELECT count(*) FROM offer_content_revision");
            int lifecyclesBefore = count("SELECT count(*) FROM offer_lifecycle");
            assertThatThrownBy(() -> handoff().submit("rollback", request(DESCRIPTION)))
                    .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("fixture_failure");
            assertThat(count("SELECT count(*) FROM job_offers")).isEqualTo(offersBefore);
            assertThat(count("SELECT count(*) FROM offer_content_revision")).isEqualTo(revisionsBefore);
            assertThat(count("SELECT count(*) FROM offer_lifecycle")).isEqualTo(lifecyclesBefore);
            assertThat(count("SELECT count(*) FROM offer_provider_identity WHERE external_id='rollback'")).isZero();
            assertThat(count("SELECT count(*) FROM offer_url_alias WHERE source_url=?", url("rollback"))).isZero();
            assertThat(count("SELECT count(*) FROM nfj_lead_handoff WHERE external_id='rollback'")).isZero();
        } finally {
            DB.execute("ALTER TABLE nfj_lead_handoff DROP CONSTRAINT fixture_failure");
        }
        assertThat(handoff().submit("rollback", request(DESCRIPTION)).observation()).isEqualTo(NfjLeadHandoff.Outcome.CREATED);
    }

    @Test
    void rejectsMissingLeadEmptyDescriptionShortDescriptionAndSourceOverride() {
        insertLead("invalid");
        assertError("absent", request(DESCRIPTION), "LEAD_NOT_FOUND");
        assertError("invalid", request("<p> </p>"), "INVALID_DESCRIPTION");
        assertError("invalid", request("Tylko nagłówek"), "INVALID_DESCRIPTION");
        assertError("invalid", request(DESCRIPTION).withSourceUrl(url("another")), "INVALID_SOURCE_OVERRIDE");
        assertThat(count("SELECT count(*) FROM offer_url_alias WHERE source_url=?", url("invalid"))).isZero();
    }

    @Test
    void ordinaryManualImportKeepsDraftAndDoesNotAllowNotificationsEvenWithInstantBand() {
        var manual = context.getBean(ManualOfferImports.class);
        var draft = manual.create(ManualOfferRequest.fromText(url("manual"), null).normalize());
        assertThat(draft.state()).isEqualTo(ManualOfferImports.State.DRAFT);
        var completed = manual.complete(draft.importId(), draft.draftVersion(), request(DESCRIPTION));
        assertThat(completed.state()).isEqualTo(ManualOfferImports.State.COMPLETED);
        var claim = claim(completed.offerId());
        assertThat(claim.offer().provenance()).isEqualTo(JobOfferRecord.Provenance.MANUAL);
        assertThat(offers().finish(claim, new OfferStore.ProcessingResult(99d, 99d, MatchingBand.INSTANT, false)))
                .isEqualTo(OfferStore.Completion.STORED);
        assertThat(count("SELECT count(*) FROM notification_item WHERE offer_id=?", completed.offerId())).isZero();
        assertThat(count("SELECT count(*) FROM nfj_lead_handoff WHERE offer_id=?", completed.offerId())).isZero();
    }

    private static AnnotationConfigApplicationContext openContext() {
        var result = new AnnotationConfigApplicationContext();
        result.registerBean(JdbcTemplate.class, () -> DB);
        result.registerBean(JdbcTransactionManager.class, () -> new JdbcTransactionManager(DB.getDataSource()));
        result.registerBean(JdbcOfferStore.class, () -> new JdbcOfferStore(DB, new ObjectMapper().findAndRegisterModules(), null));
        result.register(Transactions.class, NfjLeadHandoff.class, ManualOfferImports.class, ManualOfferJson.class,
                TechStackExtractor.class, OfferFingerprintFactory.class, OfferEnricher.class);
        result.refresh();
        return result;
    }

    private static DriverManagerDataSource source(String db) {
        String port = System.getenv().getOrDefault("WORKDONE_GMAIL_TEST_PORT", "55439");
        return new DriverManagerDataSource("jdbc:postgresql://127.0.0.1:" + Integer.parseInt(port) + "/" + db,
                "postgres", "fixture");
    }

    private static void insertLead(String id) {
        DB.update("""
                INSERT INTO email_alert_lead (provider_namespace, external_id, canonical_url, title, company, location)
                VALUES ('nofluffjobs', ?, ?, 'Wsparcie biura', 'Firma testowa', 'Łódź')
                """, id, url(id));
    }

    private static String url(String id) {
        return "https://nofluffjobs.com/pl/job/" + id;
    }

    private static ManualOfferRequest request(String description) {
        return ManualOfferRequest.fromText(null, description).normalize();
    }

    private static JobOfferRecord providerOffer(String url, String source, String id) {
        return JobOfferRecord.builder().sourceUrl(url).sourcePlatform(source).externalId(id).rawDescription(DESCRIPTION).build();
    }

    private static void assertError(String id, ManualOfferRequest request, String code) {
        assertThatThrownBy(() -> handoff().submit(id, request)).isInstanceOf(ManualOfferException.class).hasMessage(code);
    }

    private static NfjLeadHandoff handoff() { return context.getBean(NfjLeadHandoff.class); }

    private static JdbcOfferStore offers() { return context.getBean(JdbcOfferStore.class); }

    private static OfferStore.Claim claim(UUID offerId) {
        return offers().claimPending().stream().filter(claim -> claim.offerId().equals(offerId)).findFirst().orElseThrow();
    }

    private static int count(String sql, Object... args) { return DB.queryForObject(sql, Integer.class, args); }
}
