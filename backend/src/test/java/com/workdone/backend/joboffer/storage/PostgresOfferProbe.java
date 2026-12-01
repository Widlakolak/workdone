package com.workdone.backend.joboffer.storage;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.workdone.backend.ai.embedding.LocalHashEmbeddingModel;
import com.workdone.backend.ai.model.OfferAiProperties;
import com.workdone.backend.ai.storage.JdbcEmbeddingCacheStore;
import com.workdone.backend.common.config.WorkDoneProperties;
import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.util.OfferContentBuilder;
import com.workdone.backend.common.util.ProviderErrorMetrics;
import com.workdone.backend.common.util.ProviderRunMetrics;
import com.workdone.backend.joboffer.analysis.*;
import com.workdone.backend.joboffer.ingestion.JobProvider;
import com.workdone.backend.joboffer.ingestion.JobSearchParametersProvider;
import com.workdone.backend.joboffer.ingestion.SearchContext;
import com.workdone.backend.joboffer.notification.DiscordNotifier;
import com.workdone.backend.joboffer.notification.OfferNotifications;
import com.workdone.backend.joboffer.orchestration.OfferEnricher;
import com.workdone.backend.joboffer.orchestration.OfferIngestionOrchestrator;
import com.workdone.backend.joboffer.orchestration.OfferProcessor;
import com.workdone.backend.profile.service.CandidateProfileService;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.web.client.RestClient;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;

import static com.workdone.backend.joboffer.storage.OfferStore.ObservationState.*;

public final class PostgresOfferProbe {
    private final OfferStore store;
    private final JdbcTemplate jdbc;
    private final OfferEmbeddingService embeddings;

    private PostgresOfferProbe(OfferStore store, JdbcTemplate jdbc) {
        this.store = store;
        this.jdbc = jdbc;
        embeddings = new OfferEmbeddingService(new LocalHashEmbeddingModel(), new OfferContentBuilder(),
                new JdbcEmbeddingCacheStore(jdbc));
    }

    public static void main(String[] args) throws Exception {
        var env = System.getenv();
        var datasource = new DriverManagerDataSource("jdbc:postgresql://" + env.get("DB_HOST") + ":"
                + env.get("DB_PORT") + "/" + env.get("DB_NAME"), env.get("DB_USERNAME"), env.get("DB_PASSWORD"));
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(DataSource.class, () -> datasource);
            context.registerBean(JdbcTemplate.class, () -> new JdbcTemplate(datasource));
            context.registerBean(ObjectMapper.class, () -> new ObjectMapper());
            context.registerBean(JdbcTransactionManager.class, () -> new JdbcTransactionManager(datasource));
            context.register(Transactions.class, JdbcOfferStore.class);
            context.refresh();
            var probe = new PostgresOfferProbe(context.getBean(OfferStore.class), context.getBean(JdbcTemplate.class));
            probe.activeIngestion();
            probe.identitiesAndRevisions();
            probe.claimsAndDecisions();
            probe.batchLimit();
            System.out.println("03B PostgreSQL Java probe passed (ingestion, identity/revisions, claims/decisions, batch limit).");
        }
    }

    @EnableTransactionManagement
    static class Transactions {}

    private void activeIngestion() {
        var sent = new ArrayList<String>();
        var discord = new DiscordNotifier(null, new OfferContentBuilder(), RestClient.builder()) {
            @Override
            public void sendInstant(JobOfferRecord offer, BooleanSupplier permitSend) {
                if (permitSend.getAsBoolean()) sent.add(offer.sourceUrl());
            }
        };
        var recovery = orchestrator(List.of(), discord);
        recovery.runIngestion();
        check(recovery.lastReport().completed() && recovery.lastReport().resumed() >= 1 && sent.isEmpty(),
                "Legacy queue must resume without providers or alerts");
        var fresh = offer("new", "feed", "new", "fresh content");
        var filtered = offer("filtered", "feed", "filtered", "filter this fixture");
        var cycle = orchestrator(List.of(fresh, filtered, fresh), discord);
        cycle.runIngestion();
        var report = cycle.lastReport();
        check(report.completed() && report.created() == 2 && report.duplicates() == 1 && report.processed() == 1
                && report.mustHaveFiltered() == 1 && report.aiAttempts() == 0, "Incorrect pipeline metrics");
        check(sent.equals(List.of(fresh.sourceUrl())), "Only the fresh eligible offer may notify");
        check("FILTERED".equals(state(filtered.sourceUrl(), "processing_state")), "Filtering must be durable");
        check("UNKNOWN".equals(state(fresh.sourceUrl(), "notification_state")), "Send does not prove delivery");
        orchestrator(List.of(fresh.withRawDescription("substantive edit")), discord).runIngestion();
        check(sent.size() == 1, "A revision must not notify");
    }

    private void identitiesAndRevisions() throws Exception {
        for (String legacy : List.of("sent", "archived", "ghost", "unknown")) {
            var edited = offer(legacy, "synthetic", null, "new observation").withSourceUrl("https://fixture.invalid/" + legacy);
            check(store.observe(edited).state() == UPDATED && "UNKNOWN".equals(state(edited.sourceUrl(), "processing_state")),
                    "Previously inactive historical offer became pending automatically");
        }
        check("LEGACY_SENT".equals(state("https://fixture.invalid/sent", "notification_state")), "Legacy delivery marker was lost");
        var raw = offer("first?job=1", "provider", "42", "alpha\r\njava")
                .withRawSalary(Map.of("salaryMin", "120", "salaryPeriod", "day"));
        var a = store.observe(raw);
        check(a.state() == CREATED, "Missing initial offer");
        var same = store.observe(raw.withRawDescription("alpha\njava").withRawSalary(Map.of("salaryPeriod", "day", "salaryMin", "120")));
        check(same.state() == UNCHANGED && same.revisionId() == a.revisionId(), "Hash must be deterministic");
        var withAlias = raw.withSourceUrl("HTTPS://JOBS.TEST/new-location?job=42&utm_source=fixture#details");
        var alias = store.observe(withAlias);
        check(alias.state() == UNCHANGED && alias.offerId().equals(a.offerId()), "Reliable ID did not resolve URL change");
        check(store.decide(raw.sourceUrl(), OfferStore.Decision.APPLIED), "Original alias lost");
        var b = store.observe(withAlias.withRawDescription("beta rust"));
        check(b.state() == UPDATED && b.offerId().equals(a.offerId()), "Material change did not create revision");
        var c = store.observe(withAlias);
        check(c.state() == UPDATED && c.revisionId() != a.revisionId() && c.revisionId() != b.revisionId(), "A/B/A history lost");
        check(count("SELECT count(*) FROM offer_content_revision WHERE offer_id = ?", a.offerId()) == 3, "Wrong revision count");
        check(count("SELECT count(DISTINCT content_hash) FROM offer_content_revision WHERE offer_id = ?", a.offerId()) == 2,
                "Restored content must regain the same hash");
        check(!Arrays.equals(embeddings.embedOffer(raw), embeddings.embedOffer(raw.withRawDescription("beta rust"))),
                "Changed embedding input reused stale cached vector");
        var distinct = store.observe(offer("first?job=2", "provider", "43", "same title"));
        check(distinct.state() == CREATED && !distinct.offerId().equals(a.offerId()), "Similarity hint became identity");
        check(store.observe(offer("other", "other-provider", "42", "same")).state() == CREATED, "Namespace leaked");
        check(store.observe(raw.withSourceUrl("https://jobs.test/first?job=2")).state() == CONFLICT, "Crossed identity was merged");
        check(store.observe(offer("first?job=2", "provider", "99", "other")).state() == CONFLICT, "Reliable IDs were merged");
        check(store.observe(offer("unused", "provider", null, "none").withSourceUrl("file:///fixture")).state() == INVALID,
                "Invalid URL accepted");
        var noId = offer("canonical?job=5", "rss", null, "no external ID");
        check(store.observe(noId).state() == CREATED && store.observe(noId.withSourceUrl("HTTPS://JOBS.TEST/canonical?job=5")).state() == UNCHANGED,
                "Canonical URL without external ID did not resolve");
        check(store.observe(offer("ambiguous", "provider", null, "irrelevant")
                .withSourceUrl("https://AMBIGUOUS.test/job")).state() == CONFLICT, "Historical canonical collision was merged");
        var concurrent = offer("concurrent", "provider", "concurrent", "initial");
        var inserts = parallel(() -> store.observe(concurrent), () -> store.observe(concurrent));
        check(inserts.get(0).offerId().equals(inserts.get(1).offerId())
                && inserts.stream().filter(value -> value.state() == CREATED).count() == 1, "Concurrent observation inserted twice");
        var edits = parallel(() -> store.observe(concurrent.withRawDescription("edit")), () -> store.observe(concurrent.withRawDescription("edit")));
        check(edits.stream().filter(value -> value.state() == UPDATED).count() == 1, "Concurrent revision appended twice");
        var claims = store.claimPending();
        var entry = claims.stream().filter(claim -> claim.offerId().equals(a.offerId())).findFirst().orElseThrow();
        check(entry.offer().rawSalary().equals(raw.rawSalary()) && entry.offer().publishedAt() == null, "Salary/date did not round-trip");
        check(entry.offer().sourceUrl().equals(withAlias.sourceUrl()), "Latest actionable URL not stored");
        claims.forEach(claim -> check(store.finish(claim, result(90)), "Concurrent fixture completion failed"));
        check("APPLIED".equals(state(raw.sourceUrl(), "user_decision")), "Revision or completion reset APPLIED");
    }

    private void claimsAndDecisions() throws Exception {
        var raw = offer("leased", "feed", "leased", "A");
        var created = store.observe(raw);
        var claimed = parallel(store::claimPending, store::claimPending);
        check(claimed.stream().mapToInt(List::size).sum() == 1, "Two workers claimed the same revision");
        var old = claimed.stream().flatMap(List::stream).findFirst().orElseThrow();
        var revision = store.observe(raw.withRawDescription("B"));
        check(!store.finish(old, result(99)), "Superseded claim wrote stale scores");
        var first = store.claimPending().getFirst();
        check(first.revisionId() == revision.revisionId() && store.fail(first), "Processing failure was not stored");
        check(store.claimPending().isEmpty(), "Retry must respect the delay");
        expire(created.offerId());
        var expired = store.claimPending().getFirst();
        check(expired.attempt() == 2, "Retry counter was not durable");
        expire(created.offerId());
        var last = store.claimPending().getFirst();
        check(last.attempt() == 3 && !last.token().equals(expired.token()) && !store.finish(expired, result(99)),
                "Expired claim overwrote its successor");
        expire(created.offerId());
        check(store.claimPending().isEmpty() && "FAILED".equals(state(raw.sourceUrl(), "processing_state")), "Retry cap was ignored");
        check(store.requeue(created.offerId(), revision.revisionId()), "Explicit requeue failed");
        var high = store.claimPending().getFirst();
        check(store.finish(high, result(95)), "High score was not written");
        check(store.requeue(created.offerId(), revision.revisionId()), "Processed work could not be requeued");
        var low = store.claimPending().getFirst();
        var concurrent = parallel(() -> store.finish(low, result(30)), () -> store.decide(raw.sourceUrl(), OfferStore.Decision.REJECTED));
        check(concurrent.stream().allMatch(Boolean::booleanValue), "Concurrent explicit decision and completion failed");
        check("REJECTED".equals(state(raw.sourceUrl(), "user_decision")) && "30".equals(state(raw.sourceUrl(), "priority_score")),
                "Lower score or protected decision was not persisted");
        check(!store.reserveNotification(created.offerId(), revision.revisionId()) && store.notificationCandidates(null).stream()
                .noneMatch(candidate -> candidate.offer().id().equals(created.offerId().toString())), "Rejected offer selected for notification");
    }

    private void batchLimit() {
        for (int i = 0; i <= OfferStore.BATCH_SIZE; i++) {
            store.observe(offer("batch/" + i, "batch", Integer.toString(i), "queued"));
        }
        var first = store.claimPending();
        check(first.size() == OfferStore.BATCH_SIZE && store.claimPending().size() == 1, "Claimed work exceeded the configured batch");
    }

    private OfferIngestionOrchestrator orchestrator(List<JobOfferRecord> offers, DiscordNotifier discord) {
        JobProvider provider = new JobProvider() {
            public String sourceName() { return "feed"; }
            public Scope scope() { return Scope.GLOBAL; }
            public List<JobOfferRecord> fetchOffers(SearchContext ignored, ProviderRunMetrics metrics) { return offers; }
        };
        var config = new DynamicConfigService(new WorkDoneProperties(null, null, null, null, null, null));
        config.init();
        var profile = new CandidateProfileService(null, null) {
            @Override public float[] getCandidateVector() { return null; }
        };
        var parameters = new JobSearchParametersProvider(null, null, null) {
            @Override public List<SearchContext> getContexts() { return List.of(); }
        };
        var processor = new OfferProcessor(null, null, null, new OfferAnalysisFacade(java.util.Optional.empty()), null, null) {
            @Override public JobOfferRecord prepare(JobOfferRecord offer, float[] candidate, float[] vector) {
                return "filter this fixture".equals(offer.rawDescription()) ? null : offer.withMatchingScore(97.0);
            }
            @Override public JobOfferRecord grade(JobOfferRecord offer) { return offer.withPriorityScore(96.0); }
            @Override public MatchingBand band(JobOfferRecord offer) { return MatchingBand.INSTANT; }
        };
        var ai = new AiExecutionPolicy(new OfferAiProperties(List.of(), "0", null, null, null), new StandardEnvironment());
        return new OfferIngestionOrchestrator(offers.isEmpty() ? List.of() : List.of(provider),
                new OfferEnricher(new OfferFingerprintFactory()), store, processor, profile,
                new OfferNotifications(store, discord), embeddings, parameters, config, ai, new ProviderErrorMetrics());
    }

    private JobOfferRecord offer(String path, String platform, String externalId, String description) {
        return JobOfferRecord.builder().sourceUrl("https://jobs.test/" + path).externalId(externalId).sourcePlatform(platform)
                .title("Same title").companyName("Same company").location("Remote").fingerprint("same-hint")
                .rawDescription(description).techStack(List.of("java", "postgres")).build();
    }

    private OfferStore.ProcessingResult result(double score) {
        return new OfferStore.ProcessingResult(score, score, MatchingBand.DIGEST, false, false);
    }

    private void expire(UUID id) {
        jdbc.update("UPDATE offer_lifecycle SET work_due_at = statement_timestamp() - INTERVAL '1 second' WHERE offer_id = ?", id);
    }

    private String state(String url, String column) {
        return jdbc.queryForObject("SELECT l." + column + "::text FROM offer_lifecycle l JOIN offer_url_alias a ON a.offer_id=l.offer_id WHERE a.source_url=?",
                String.class, url);
    }

    private long count(String sql, Object arg) { return jdbc.queryForObject(sql, Long.class, arg); }

    private static <T> List<T> parallel(Callable<T> first, Callable<T> second) throws Exception {
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var pending = executor.invokeAll(List.of(first, second));
            return List.of(pending.getFirst().get(), pending.getLast().get());
        }
    }

    private static void check(boolean passed, String message) {
        if (!passed) throw new AssertionError(message);
    }
}
