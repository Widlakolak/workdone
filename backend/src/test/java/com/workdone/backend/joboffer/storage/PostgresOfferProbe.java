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
import com.workdone.backend.configuration.ConfigurationJson;
import com.workdone.backend.configuration.ConfigurationStore;
import com.workdone.backend.configuration.JdbcConfigurationStore;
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
import com.workdone.backend.profile.storage.CandidateJson;
import com.workdone.backend.profile.storage.CandidateStore;
import com.workdone.backend.profile.storage.JdbcCandidateStore;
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
import java.util.function.Predicate;
import java.util.stream.IntStream;

import static com.workdone.backend.joboffer.storage.OfferStore.Completion.*;
import static com.workdone.backend.joboffer.storage.OfferStore.ObservationState.*;

public final class PostgresOfferProbe {
    private static final String BATCH_URL = "https://jobs.test/batch/";
    private static final int DEFERRED = 5;

    private final OfferStore store;
    private final JdbcTemplate jdbc;
    private final OfferEmbeddingService embeddings;
    private final DynamicConfigService config;

    private final CandidateProfileService candidate;

    private PostgresOfferProbe(OfferStore store, JdbcTemplate jdbc, ConfigurationStore settings, CandidateStore candidates) {
        this.candidate = new CandidateProfileService(candidates, null, new LocalHashEmbeddingModel(), null);
        this.store = store;
        this.jdbc = jdbc;
        this.config = new DynamicConfigService(new WorkDoneProperties(null, null, null, null, null, null), settings);
        config.init();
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
            context.register(Transactions.class, JdbcOfferStore.class, JdbcConfigurationStore.class, ConfigurationJson.class, JdbcCandidateStore.class, CandidateJson.class);
            context.refresh();
            var probe = new PostgresOfferProbe(context.getBean(OfferStore.class), context.getBean(JdbcTemplate.class), context.getBean(ConfigurationStore.class), context.getBean(CandidateStore.class));
            if (args.length == 1 && args[0].equals("wait-for-profile")) {
                probe.waitForProfile();
                return;
            }
            if (args.length == 1 && args[0].equals("resume-notification-batch")) {
                probe.resumeNotificationBatch();
                return;
            }
            probe.activeIngestion();
            probe.identitiesAndRevisions();
            probe.claimsAndDecisions();
            probe.providerMetadataAndPolling();
            probe.notificationGuards();
            probe.prepareNotificationBatch();
            System.out.println("03B PostgreSQL Java probe passed (ingestion, identities, claims, notification guards, first batch).");
        }
    }

    @EnableTransactionManagement
    static class Transactions {}

    private void waitForProfile() {
        var discord = new RecordingDiscord();
        var before = jdbc.queryForObject("SELECT count(*) FROM offer_lifecycle WHERE processing_state='PENDING' AND attempts=0", Long.class);
        var offer = offer("waiting-for-approval", "feed", "waiting-for-approval", "synthetic");
        var cycle = orchestrator(List.of(offer), discord);
        cycle.runIngestion();
        check(cycle.lastReport().waitingForCandidateApproval() && cycle.lastReport().created() == 1
                && cycle.lastReport().processed() == 0 && discord.sent.isEmpty(), "Unapproved profile blocked observation or processed offers");
        check(jdbc.queryForObject("SELECT count(*) FROM offer_lifecycle WHERE processing_state='PENDING' AND attempts=0", Long.class) == before + 1,
                "Waiting for candidate approval consumed a queue attempt");
        check("true".equals(state(offer.sourceUrl(), "notifications_allowed")), "Observation lost initial eligibility");
        check(store.decide(offer.sourceUrl(), OfferStore.Decision.APPLIED), "Could not decide while waiting");
        System.out.println("Candidate approval gate retained unclaimed offers and their retry budget.");
    }

    private void activeIngestion() {
        var discord = new RecordingDiscord();
        var recovery = orchestrator(List.of(), discord);
        recovery.runIngestion();
        check(recovery.lastReport().completed() && recovery.lastReport().resumed() >= 1 && discord.sent.isEmpty(),
                "Legacy queue must resume without providers or alerts");
        var fresh = offer("new", "feed", "new", "fresh content");
        var filtered = offer("filtered", "feed", "filtered", "filter this fixture");
        var cycle = orchestrator(List.of(fresh, filtered, fresh), discord);
        cycle.runIngestion();
        var report = cycle.lastReport();
        check(report.completed() && report.created() == 2 && report.duplicates() == 1 && report.processed() == 1
                && report.mustHaveFiltered() == 1 && report.aiAttempts() == 0, "Incorrect pipeline metrics");
        check(discord.sent.equals(List.of(fresh.sourceUrl())), "Only the fresh eligible offer may notify");
        check("FILTERED".equals(state(filtered.sourceUrl(), "processing_state")), "Filtering must be durable");
        check("false".equals(state(filtered.sourceUrl(), "notifications_allowed")), "Filtered offer kept notification eligibility");
        check("UNKNOWN".equals(state(fresh.sourceUrl(), "notification_state")), "Send does not prove delivery");
        orchestrator(List.of(fresh.withRawDescription("substantive edit")), discord).runIngestion();
        check(discord.sent.size() == 1, "A revision must not notify");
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
        claims.forEach(claim -> check(store.finish(claim, result(90)).stored(), "Concurrent fixture completion failed"));
        check("APPLIED".equals(state(raw.sourceUrl(), "user_decision")), "Revision or completion reset APPLIED");
    }

    private void providerMetadataAndPolling() throws Exception {
        var raw = offer("source-metadata", "fixture", "source-metadata", "synthetic");
        var first = store.observe(raw);
        var claim = store.claimPending().stream().filter(item -> item.offerId().equals(first.offerId())).findFirst().orElseThrow();
        var metadata = com.workdone.backend.common.model.SourceMetadata.reported("Europe", "REMOTE",
                List.of("part_time"), "Senior", List.of("Data"));
        var revised = raw.withSourceMetadata(metadata);
        check(store.observe(revised).state() == UNCHANGED, "Metadata-only observation interrupted a live claim");
        check(store.finish(claim, result(90)).stored(), "Metadata-only observation invalidated claim");
        store.decide(raw.sourceUrl(), OfferStore.Decision.APPLIED);
        var next = store.observe(revised);
        check(next.state() == UPDATED && next.offerId().equals(first.offerId()), "Metadata did not create an immutable revision");
        check(store.observe(revised).state() == UNCHANGED, "Repeated metadata appended a duplicate revision");
        check("PROCESSED".equals(state(raw.sourceUrl(), "processing_state"))
                && "APPLIED".equals(state(raw.sourceUrl(), "user_decision")), "Metadata-only revision reset offer state");
        check(count("SELECT count(*) FROM offer_content_revision WHERE id=? AND source_metadata->>'candidateLocation'='Europe'",
                next.revisionId()) == 1, "Source metadata did not persist");
        check(store.requeue(next.offerId(), next.revisionId()), "Cannot prepare metadata round-trip fixture");
        var reopened = store.claimPending().stream().filter(item -> item.offerId().equals(first.offerId())).findFirst().orElseThrow();
        check(metadata.equals(reopened.offer().sourceMetadata()), "Source metadata was lost when reading a queued offer");
        check(store.finish(reopened, result(90)).stored(), "Metadata fixture was not completed");

        var firstStore = new com.workdone.backend.common.util.ProviderPollStore(jdbc);
        var freshStore = new com.workdone.backend.common.util.ProviderPollStore(jdbc);
        var interval = java.time.Duration.ofHours(1);
        var reservations = parallel(() -> firstStore.reserve("JOBICY", interval), () -> freshStore.reserve("JOBICY", interval));
        check(reservations.stream().filter(Boolean::booleanValue).count() == 1, "Two callers reserved the same poll window");
        check(!freshStore.reserve("JOBICY", interval), "Fresh poll store bypassed database cooldown");
    }

    private void claimsAndDecisions() throws Exception {
        var raw = offer("leased", "feed", "leased", "A");
        var created = store.observe(raw);
        var claimed = parallel(store::claimPending, store::claimPending);
        check(claimed.stream().mapToInt(List::size).sum() == 1, "Two workers claimed the same revision");
        var old = claimed.stream().flatMap(List::stream).findFirst().orElseThrow();
        var revision = store.observe(raw.withRawDescription("B"));
        check(store.finish(old, result(99)) == STALE, "Superseded claim wrote stale scores");
        var first = store.claimPending().getFirst();
        check(first.revisionId() == revision.revisionId() && store.fail(first), "Processing failure was not stored");
        check(store.claimPending().isEmpty(), "Retry must respect the delay");
        expire(created.offerId());
        var expired = store.claimPending().getFirst();
        check(expired.attempt() == 2, "Retry counter was not durable");
        expire(created.offerId());
        var last = store.claimPending().getFirst();
        check(last.attempt() == 3 && !last.token().equals(expired.token()) && store.finish(expired, result(99)) == STALE,
                "Expired claim overwrote its successor");
        expire(created.offerId());
        check(store.claimPending().isEmpty() && "FAILED".equals(state(raw.sourceUrl(), "processing_state")), "Retry cap was ignored");
        check(store.requeue(created.offerId(), revision.revisionId()), "Explicit requeue failed");
        var high = store.claimPending().getFirst();
        check(store.finish(high, result(95)).stored(), "High score was not written");
        check(store.requeue(created.offerId(), revision.revisionId()), "Processed work could not be requeued");
        var low = store.claimPending().getFirst();
        var concurrent = parallel(() -> store.finish(low, result(30)).stored(),
                () -> store.decide(raw.sourceUrl(), OfferStore.Decision.REJECTED));
        check(concurrent.stream().allMatch(Boolean::booleanValue), "Concurrent explicit decision and completion failed");
        check("REJECTED".equals(state(raw.sourceUrl(), "user_decision")) && "30".equals(state(raw.sourceUrl(), "priority_score")),
                "Lower score or protected decision was not persisted");
        check(!store.reserveNotification(created.offerId(), revision.revisionId()) && store.notificationCandidates(null).stream()
                .noneMatch(candidate -> candidate.offer().id().equals(created.offerId().toString())), "Rejected offer selected for notification");
    }

    private void notificationGuards() {
        var digest = new OfferStore.ProcessingResult(90.0, 90.0, MatchingBand.DIGEST, false);

        var revised = offer("guard/revised", "guard", "revised", "original");
        store.observe(revised);
        var change = store.observe(revised.withRawDescription("changed before first claim"));
        check(store.finish(onlyClaim(), digest) == STORED, "New revision qualified for a notification");
        assertSuppressed(change);

        var requeued = store.observe(offer("guard/requeued", "guard", "requeued", "original"));
        check(!store.reserveNotification(requeued.offerId(), requeued.revisionId()), "Pending offer authorized a send");
        var initial = onlyClaim();
        check(!store.reserveNotification(requeued.offerId(), requeued.revisionId()), "Claimed offer authorized a send");
        check(store.finish(initial, digest) == NOTIFICATION_ELIGIBLE, "Initial digest did not qualify");
        check(store.requeue(requeued.offerId(), requeued.revisionId()), "Eligible unsent offer could not be requeued");
        var reassessment = onlyClaim();
        check(reassessment.attempt() == 1 && store.finish(reassessment, digest) == STORED,
                "Explicit reassessment restored notification eligibility");
        assertSuppressed(requeued);

        var failed = store.observe(offer("guard/failed", "guard", "failed", "original"));
        check(store.fail(onlyClaim()), "First failure was not stored");
        expire(failed.offerId());
        var retry = onlyClaim();
        check(retry.attempt() == 2 && store.finish(retry, digest) == STORED, "Retry qualified for a notification");
        assertSuppressed(failed);

        var interrupted = store.observe(offer("guard/interrupted", "guard", "interrupted", "original"));
        var stale = onlyClaim();
        expire(interrupted.offerId());
        check(store.finish(stale, digest) == STALE, "Expired first claim qualified for a notification");
        var recovered = onlyClaim();
        check(recovered.attempt() == 2 && store.finish(stale, digest) == STALE,
                "Superseded first claim qualified for a notification");
        check(store.finish(recovered, digest) == STORED, "Recovered claim qualified for a notification");
        assertSuppressed(interrupted);
    }

    private void assertSuppressed(OfferStore.Observation observation) {
        check(!store.reserveNotification(observation.offerId(), observation.revisionId()), "Suppressed offer authorized a send");
        check(store.notificationCandidates(null).stream().noneMatch(candidate -> candidate.revisionId() == observation.revisionId()),
                "Suppressed offer appeared in the pending selector");
        check(store.notificationCandidates(MatchingBand.DIGEST).stream()
                .noneMatch(candidate -> candidate.revisionId() == observation.revisionId()),
                "Suppressed offer appeared in the digest selector");
    }

    private OfferStore.Claim onlyClaim() {
        var claims = store.claimPending();
        check(claims.size() == 1, "Expected one available claim for the fixture");
        return claims.getFirst();
    }

    private void prepareNotificationBatch() {
        var discord = new RecordingDiscord();
        var batch = batchOffers();
        var cycle = orchestrator(batch, discord);
        cycle.runIngestion();
        check(cycle.lastReport().created() == batch.size() && cycle.lastReport().processed() == OfferStore.BATCH_SIZE,
                "Expected all observations to persist but only one batch to process");
        check(count("SELECT count(*) FROM job_offers WHERE source_url LIKE ?", BATCH_URL + "%") == batch.size(),
                "Observations beyond the batch limit were not persisted");
        check(discord.sent.size() == OfferStore.BATCH_SIZE, "Expected one first notification per processed offer");
        check(pendingFirstNotifications() == DEFERRED, "The deferred offers lost their initial eligibility");
        check(store.decide(deferredUrl(3), OfferStore.Decision.APPLIED) && store.decide(deferredUrl(4), OfferStore.Decision.REJECTED),
                "Could not set a decision before the first claim");
    }

    private void resumeNotificationBatch() {
        check(pendingFirstNotifications() == DEFERRED - 2, "Deferred eligibility did not survive restart or a decision");
        var discord = new RecordingDiscord();
        var cycle = orchestrator(List.of(), discord);
        cycle.runIngestion();
        check(cycle.lastReport().returnedOffers() == 0 && cycle.lastReport().processed() == DEFERRED,
                "Deferred offers did not process without provider observations after restart");
        check(discord.sent.equals(List.of(deferredUrl(0))), "Only the undecided deferred instant offer should notify");
        check("APPLIED".equals(state(deferredUrl(3), "user_decision")) && "REJECTED".equals(state(deferredUrl(4), "user_decision")),
                "Delayed processing overwrote a user decision");
        var notifications = new OfferNotifications(store, discord);
        notifications.digest();
        notifications.pending();
        var expected = List.of(deferredUrl(0), deferredUrl(1), deferredUrl(2));
        check(discord.sent.equals(expected), "Digest and pending selectors did not send the eligible deferred offers");

        var repeated = orchestrator(batchOffers(), discord);
        repeated.runIngestion();
        notifications.digest();
        notifications.pending();
        check(repeated.lastReport().duplicates() == batchOffers().size() && repeated.lastReport().processed() == 0
                && discord.sent.equals(expected), "Repeated observations or selectors duplicated a notification");
        check(count("""
                SELECT count(*) FROM offer_lifecycle WHERE actionable_url LIKE ? AND notification_attempted_at IS NOT NULL
                    AND notification_state = 'UNKNOWN' AND delivered_at IS NULL
                """, BATCH_URL + "%") == OfferStore.BATCH_SIZE + 3,
                "Expected one stored attempt per eligible offer without marking delivery confirmed");
        System.out.println("03B notification batch passed after restart (37 observations, 32 + 5 processed, 35 first attempts).");
    }

    private long pendingFirstNotifications() {
        return count("""
                SELECT count(*) FROM offer_lifecycle WHERE actionable_url LIKE ? AND processing_state = 'PENDING'
                    AND attempts = 0 AND notifications_allowed AND notification_attempted_at IS NULL
                """, BATCH_URL + "%");
    }

    private List<JobOfferRecord> batchOffers() {
        return IntStream.range(0, OfferStore.BATCH_SIZE + DEFERRED).mapToObj(index -> {
            String description = switch (index - OfferStore.BATCH_SIZE) {
                case 1 -> "digest fixture";
                case 2 -> "tracking fixture";
                default -> "instant fixture";
            };
            return offer("batch/" + index, "batch", Integer.toString(index), description);
        }).toList();
    }

    private String deferredUrl(int index) {
        return BATCH_URL + (OfferStore.BATCH_SIZE + index);
    }

    private static class RecordingDiscord extends DiscordNotifier {
        private final List<String> sent = new ArrayList<>();

        RecordingDiscord() {
            super(null, new OfferContentBuilder(), RestClient.builder());
        }

        @Override
        public void sendInstant(JobOfferRecord offer, BooleanSupplier permitSend) {
            if (permitSend.getAsBoolean()) sent.add(offer.sourceUrl());
        }

        @Override
        public boolean sendDigest(List<JobOfferRecord> offers, Predicate<JobOfferRecord> permitSend) {
            var included = offers.stream().filter(permitSend).map(JobOfferRecord::sourceUrl).toList();
            sent.addAll(included);
            return !included.isEmpty();
        }
    }

    private OfferIngestionOrchestrator orchestrator(List<JobOfferRecord> offers, DiscordNotifier discord) {
        JobProvider provider = new JobProvider() {
            public String sourceName() { return "feed"; }
            public Scope scope() { return Scope.GLOBAL; }
            public List<JobOfferRecord> fetchOffers(SearchContext ignored, ProviderRunMetrics metrics) { return offers; }
        };
        var parameters = new JobSearchParametersProvider(config, new com.workdone.backend.joboffer.analysis.MustHaveGroupConfig());
        var processor = new OfferProcessor(null, null, null, new OfferAnalysisFacade(java.util.Optional.empty()), null, null) {
            @Override public JobOfferRecord prepare(JobOfferRecord offer, float[] candidate, float[] vector) {
                return "filter this fixture".equals(offer.rawDescription()) ? null : offer.withMatchingScore(97.0);
            }
            @Override public JobOfferRecord grade(JobOfferRecord offer) { return offer.withPriorityScore(96.0); }
            @Override public MatchingBand band(JobOfferRecord offer) {
                return switch (offer.rawDescription()) {
                    case "digest fixture" -> MatchingBand.DIGEST;
                    case "tracking fixture" -> MatchingBand.TRACKING;
                    case null, default -> MatchingBand.INSTANT;
                };
            }
        };
        var ai = new AiExecutionPolicy(new OfferAiProperties(List.of(), "0", null, null, null), new StandardEnvironment());
        return new OfferIngestionOrchestrator(offers.isEmpty() ? List.of() : List.of(provider),
                new OfferEnricher(new OfferFingerprintFactory()), store, processor, candidate,
                new OfferNotifications(store, discord), embeddings, parameters, config, ai, new ProviderErrorMetrics());
    }

    private JobOfferRecord offer(String path, String platform, String externalId, String description) {
        return JobOfferRecord.builder().sourceUrl("https://jobs.test/" + path).externalId(externalId).sourcePlatform(platform)
                .title("Same title").companyName("Same company").location("Remote").fingerprint("same-hint")
                .rawDescription(description).techStack(List.of("java", "postgres")).build();
    }

    private OfferStore.ProcessingResult result(double score) {
        return new OfferStore.ProcessingResult(score, score, MatchingBand.ARCHIVED, false);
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
