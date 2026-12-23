package com.workdone.backend.joboffer.orchestration;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.util.ProviderErrorMetrics;
import com.workdone.backend.common.util.ProviderErrorType;
import com.workdone.backend.common.util.ProviderPollStore;
import com.workdone.backend.common.util.ProviderRunMetrics.Row;
import com.workdone.backend.configuration.ConfigurationStore;
import com.workdone.backend.configuration.SettingsSnapshot.MatchingMode;
import com.workdone.backend.joboffer.analysis.AiExecutionPolicy;
import com.workdone.backend.joboffer.analysis.DynamicConfigService;
import com.workdone.backend.joboffer.analysis.MatchingBand;
import com.workdone.backend.joboffer.analysis.OfferEmbeddingService;
import com.workdone.backend.joboffer.ingestion.JobProvider;
import com.workdone.backend.joboffer.ingestion.JobSearchParametersProvider;
import com.workdone.backend.joboffer.ingestion.SearchContext;
import com.workdone.backend.joboffer.ingestion.SearchPlanner;
import com.workdone.backend.joboffer.matching.AssessmentBatch;
import com.workdone.backend.joboffer.matching.StructuredMatching;
import com.workdone.backend.joboffer.notification.OfferNotifications;
import com.workdone.backend.joboffer.storage.OfferStore;
import com.workdone.backend.joboffer.storage.OfferStore.Claim;
import com.workdone.backend.joboffer.storage.OfferStore.Completion;
import com.workdone.backend.joboffer.storage.OfferStore.ProcessingResult;
import com.workdone.backend.profile.service.CandidateProfileService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.workdone.backend.common.util.ProviderRunMetrics.Counter.*;

@Slf4j
@Component
@RequiredArgsConstructor
public class OfferIngestionOrchestrator {
    private final List<JobProvider> providers;
    private final OfferEnricher enricher;
    private final OfferStore store;
    private final OfferProcessor processor;
    private final CandidateProfileService candidateProfile;
    private final OfferNotifications notifications;
    private final OfferEmbeddingService embeddings;
    private final JobSearchParametersProvider searchParameters;
    private final DynamicConfigService config;
    private final AiExecutionPolicy aiPolicy;
    private final ProviderErrorMetrics providerErrors;
    private StructuredMatching structured;
    private ProviderPollStore pollStore;

    @Autowired(required = false)
    void initializeProviderPollStore(ProviderPollStore store) {
        pollStore = store;
    }

    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile IngestionMetrics.Report lastReport;
    private volatile DigestReport lastGlobalDigest;

    @Autowired
    void initializeStructuredMatching(StructuredMatching matching) {
        structured = matching;
    }

    public IngestionMetrics.Report lastReport() {
        return lastReport;
    }

    @Scheduled(cron = "${workdone.scheduling.ingestion-cron}", zone = "${workdone.scheduling.zone-id}")
    public void runIngestion() {
        runIngestion(false);
    }

    public void runManualIngestion() {
        runIngestion(true);
    }

    private void runIngestion(boolean manual) {
        if (!running.compareAndSet(false, true)) return;
        var metrics = new IngestionMetrics(manual);
        boolean completed = false;
        try {
            var active = structured == null ? null : config.active();
            if (active != null) {
                metrics.configurationRevision = active.revision().revision();
                metrics.matchingMode = active.revision().configuration().settings().effectiveMatchingMode();
            }
            if (metrics.matchingMode == MatchingMode.STRUCTURED_V1) runStructured(active, metrics);
            else runLegacy(active, metrics, manual);
            completed = !Thread.currentThread().isInterrupted();
        } catch (RuntimeException e) {
            logFailure("Ingestion cycle failed", "cycle", e);
        } finally {
            try {
                lastReport = metrics.report(completed);
                log.info("Ingestion completed={} {}", completed, lastReport.totals());
                lastReport.providers().forEach((provider, results) ->
                        log.info("Provider {} {} sources={}", provider, results.total(), results.sources()));
            } finally {
                running.set(false);
            }
        }
    }

    private void runLegacy(ConfigurationStore.Active active, IngestionMetrics metrics, boolean manual) {
        var budget = manual ? aiPolicy.startManualRun() : aiPolicy.startRun();
        try (var settings = active == null ? config.pinLegacySettings()
                : config.pinLegacySettings(active.revision().configuration().settings().legacy())) {
            var candidate = candidateProfile.approvedRepresentation().orElse(null);
            metrics.candidateProfileVersion = candidate == null ? null : candidate.version();
            metrics.waitingForCandidateApproval = candidate == null;
            var observations = collect(searchParameters.getContexts(), metrics);
            if (candidate != null && !Thread.currentThread().isInterrupted())
                process(observations, metrics, budget, candidate.vector());
        } finally {
            metrics.aiAttempts = budget.attempts();
        }
    }

    private void runStructured(ConfigurationStore.Active active, IngestionMetrics metrics) {
        metrics.waitingForStructuredConfiguration = true;
        var plan = structured.pin(active);
        metrics.configuredProfiles = plan.enabledProfiles();
        metrics.waitingForStructuredConfiguration = !plan.usable();
        metrics.candidateProfileVersion = plan.candidateVersion();
        metrics.waitingForCandidateApproval = plan.candidateVersion() == null;
        if (!plan.usable() || Thread.currentThread().isInterrupted()) return;
        var observations = collect(plan.searches(), metrics);
        if (plan.context() == null || Thread.currentThread().isInterrupted()) return;
        var prepared = new ArrayList<StructuredWork>();
        for (var claim : store.claimPending()) {
            if (Thread.currentThread().isInterrupted()) return;
            var row = observations.get(claim.revisionId());
            if (row == null || claim.attempt() > 1) {
                if (row == null) row = recoveredFrom(claim.offer(), metrics);
                metrics.resumed++;
                row.increment(RESUMED);
            }
            try {
                prepared.add(new StructuredWork(claim, row, structured.evaluate(claim.offer(), plan.context())));
            } catch (RuntimeException e) {
                metrics.assessmentWriteFailures++;
                fail(claim, metrics, row, "structured-evaluate", e);
            }
        }
        var run = structured.semanticRun();
        var enriched = new HashMap<Long, AssessmentBatch>();
        prepared.stream().sorted(Comparator.comparingDouble(StructuredWork::priority).reversed()).forEachOrdered(work -> {
            var claim = work.claim();
            var batch = structured.enrich(claim, work.batch(), plan.context(), run);
            enriched.put(claim.revisionId(), batch);
        });
        for (var work : prepared) {
            if (Thread.currentThread().isInterrupted()) return;
            var claim = work.claim();
            var batch = enriched.get(claim.revisionId());
            try {
                metrics.evaluated(batch);
                var completion = store.finishStructured(claim, batch);
                if (!completion.stored()) {
                    metrics.staleEvaluations++;
                    continue;
                }
                metrics.processed++;
                work.row().increment(PROCESSED);
                var primary = batch.primary();
                if (primary != null && primary.band() != null) {
                    metrics.matched(primary.band(), work.row());
                    if (primary.band() == MatchingBand.INSTANT) metrics.instantFound++;
                }
            } catch (RuntimeException e) {
                metrics.assessmentWriteFailures++;
                fail(claim, metrics, work.row(), "structured-finish", e);
            }
        }
    }

    private record StructuredWork(Claim claim, Row row, AssessmentBatch batch) {
        double priority() {
            var primary = batch.primary();
            return primary == null || primary.priorityScore() == null ? -1 : primary.priorityScore();
        }
    }

    public enum DigestState { WAITING_FOR_PROFILE, DISABLED, NO_CANDIDATES, RESERVATION_CHECKED, FAILED }

    public record DigestReport(Instant finishedAt, DigestState state, Integer selectedOffers) {}

    public DigestReport lastGlobalDigest() {
        return lastGlobalDigest;
    }

    @Scheduled(cron = "${workdone.scheduling.digest-cron}", zone = "${workdone.scheduling.zone-id}")
    public void sendDailyDigest() {
        try {
            if (!candidateProfile.hasApprovedProfile()) {
                lastGlobalDigest = new DigestReport(Instant.now(), DigestState.WAITING_FOR_PROFILE, null);
                return;
            }
            var selection = notifications.digest();
            var state = switch (selection) {
                case null -> DigestState.DISABLED;
                case 0 -> DigestState.NO_CANDIDATES;
                default -> DigestState.RESERVATION_CHECKED;
            };
            lastGlobalDigest = new DigestReport(Instant.now(), state, selection);
        } catch (RuntimeException e) {
            lastGlobalDigest = new DigestReport(Instant.now(), DigestState.FAILED, null);
            log.warn("Digest cycle failed ({})", e.getClass().getSimpleName());
        }
    }

    private Map<Long, Row> collect(List<SearchContext> contexts, IngestionMetrics metrics) {
        var observations = new HashMap<Long, Row>();
        for (var request : SearchPlanner.plan(providers, contexts, metrics.providers, pollStore)) {
            fetch(request, observations, metrics);
        }
        return observations;
    }

    private void fetch(SearchPlanner.Request request,
                       Map<Long, Row> observations, IngestionMetrics metrics) {
        if (Thread.currentThread().isInterrupted()) return;
        var provider = request.provider();
        String name = provider.sourceName();
        Row summary = metrics.providers.row(name, null);
        JobProvider.Discovery discovery;
        try {
            discovery = provider instanceof JobProvider.AvailabilityReporting source
                    ? java.util.Objects.requireNonNull(source.discover(request, metrics.providers))
                    : new JobProvider.Discovery(provider.fetchPlanned(request, metrics.providers), List.of());
        } catch (RuntimeException e) {
            summary.error(ProviderErrorType.OTHER);
            providerErrors.increment(name, ProviderErrorType.OTHER);
            log.warn("Provider {} failed outside HTTP ({})", name, e.getClass().getSimpleName());
            return;
        }
        for (var listing : discovery.unavailable()) {
            if (Thread.currentThread().isInterrupted()) return;
            Row row = metrics.providers.row(name, listing.source());
            try {
                if (store.markProviderUnavailable(listing.sourceUrl(), listing.namespace())) {
                    metrics.changed++;
                    row.increment(CHANGED);
                }
            } catch (RuntimeException e) {
                recordFailure(metrics, row, "mark-unavailable", e);
            }
        }
        var offers = discovery.offers();
        metrics.returnedOffers += offers.size();
        for (JobOfferRecord offer : offers) {
            if (Thread.currentThread().isInterrupted()) return;
            Row row = metrics.providers.observationRow(name, provider.sourceOf(offer));
            try {
                var raw = offer.withIngestionProvider(name);
                if (raw.sourcePlatform() == null) raw = raw.withSourcePlatform(name);
                var result = store.observe(enricher.withSimilarityHint(raw));
                switch (result.state()) {
                    case CREATED -> {
                        metrics.created++;
                        row.increment(CREATED);
                        observations.put(result.revisionId(), row);
                    }
                    case UPDATED -> {
                        metrics.changed++;
                        row.increment(CHANGED);
                        observations.put(result.revisionId(), row);
                    }
                    case UNCHANGED -> {
                        metrics.duplicates++;
                        row.increment(DUPLICATES);
                    }
                    case CONFLICT -> {
                        metrics.identityConflicts++;
                        row.increment(IDENTITY_CONFLICTS);
                    }
                    case INVALID -> {
                        metrics.invalidObservations++;
                        row.increment(INVALID_OBSERVATIONS);
                    }
                }
            } catch (RuntimeException e) {
                recordFailure(metrics, row, "observe", e);
            }
        }
    }

    private void process(Map<Long, Row> observations, IngestionMetrics metrics, AiExecutionPolicy.RunBudget budget,
                         float[] candidateVector) {
        List<Claim> claims = store.claimPending();
        if (claims.isEmpty()) return;
        var prepared = new ArrayList<Prepared>();
        for (Claim claim : claims) {
            if (Thread.currentThread().isInterrupted()) return;
            Row observation = observations.get(claim.revisionId());
            Row row = observation == null ? recoveredFrom(claim.offer(), metrics) : observation;
            if (observation == null || claim.attempt() > 1) {
                metrics.resumed++;
                row.increment(RESUMED);
            }
            try {
                var offer = enricher.cleanAndEnrich(claim.offer());
                var scored = processor.prepare(offer, candidateVector, embeddings.embedOffer(offer));
                if (scored != null) {
                    prepared.add(new Prepared(claim, scored, row));
                } else if (store.finish(claim, ProcessingResult.rejected()).stored()) {
                    metrics.mustHaveFiltered++;
                    row.increment(MUST_HAVE_FILTERED);
                }
            } catch (RuntimeException e) {
                fail(claim, metrics, row, "legacy-prepare", e);
            }
        }
        prepared.sort(Comparator.comparing((Prepared work) -> work.offer().matchingScore()).reversed());
        Prepared best = null;
        boolean initialInstant = false;
        for (Prepared work : prepared) {
            if (Thread.currentThread().isInterrupted()) return;
            JobOfferRecord graded;
            MatchingBand band;
            Completion completion;
            try {
                graded = processor.grade(work.offer());
                band = processor.band(graded);
                completion = store.finish(work.claim(), new ProcessingResult(graded.matchingScore(), graded.priorityScore(),
                        band, false));
                if (!completion.stored()) continue;
            } catch (RuntimeException e) {
                fail(work.claim(), metrics, work.row(), "legacy-finish", e);
                continue;
            }
            metrics.processed++;
            work.row().increment(PROCESSED);
            metrics.matched(band, work.row());
            boolean notificationEligible = completion == Completion.NOTIFICATION_ELIGIBLE;
            if (band == MatchingBand.INSTANT) {
                metrics.instantFound++;
                if (notificationEligible) {
                    initialInstant = true;
                }
            }
            if (notificationEligible && (band == MatchingBand.INSTANT || band == MatchingBand.DIGEST)
                    && (best == null || graded.priorityScore() > best.offer().priorityScore())) {
                best = new Prepared(work.claim(), graded, work.row());
            }
            try {
                metrics.analyzed(processor.analyze(work.offer(), budget));
            } catch (RuntimeException e) {
                metrics.analysisFailed("INTERNAL");
                log.warn("Optional offer analysis failed ({})", e.getClass().getSimpleName());
            }
        }
        if (best != null && !initialInstant && config.isBestOfferFallbackEnabled()) {
            metrics.legacyFallbacks++;
            try {
                notifications.legacyFallback(best.offer(), best.claim().revisionId());
            } catch (RuntimeException e) {
                log.warn("Offer fallback notification failed ({})", e.getClass().getSimpleName());
            }
        }
    }

    private Row recoveredFrom(JobOfferRecord offer, IngestionMetrics metrics) {
        if (offer.provenance() == JobOfferRecord.Provenance.MANUAL) return metrics.providers.row("MANUAL", null);
        String provider = offer.ingestionProvider();
        String source = offer.sourcePlatform();
        if (provider == null) return metrics.providers.row(source == null ? "RECOVERY" : source, null);
        return metrics.providers.row(provider, provider.equals(source) ? null : source);
    }

    private void fail(Claim claim, IngestionMetrics metrics, Row row, String stage, RuntimeException error) {
        if (error instanceof DataAccessException) recordFailure(metrics, row, stage, error);
        else logFailure("Offer processing failed", stage, error);
        try {
            store.fail(claim);
        } catch (RuntimeException e) {
            // A failed failure write leaves the lease available for recovery.
            recordFailure(metrics, row, "mark-failed", e);
        }
    }

    private void recordFailure(IngestionMetrics metrics, Row row, String stage, RuntimeException error) {
        metrics.writeFailures++;
        row.increment(WRITE_FAILURES);
        logFailure("Offer write failed", stage, error);
    }

    private void logFailure(String message, String stage, RuntimeException error) {
        var cause = NestedExceptionUtils.getMostSpecificCause(error);
        var origin = java.util.Arrays.stream(cause.getStackTrace())
                .filter(frame -> frame.getClassName().startsWith("com.workdone.backend."))
                .findFirst().map(frame -> frame.getClassName() + "." + frame.getMethodName()).orElse("-");
        var sqlState = cause instanceof SQLException sql ? sql.getSQLState() : null;
        // Exception messages and full stack traces can contain SQL values and source data.
        log.warn("{} ({}) stage={} cause={} origin={} sqlState={}", message, error.getClass().getSimpleName(),
                stage, cause.getClass().getSimpleName(), origin, sqlState);
    }

    private record Prepared(Claim claim, JobOfferRecord offer, Row row) {}
}
