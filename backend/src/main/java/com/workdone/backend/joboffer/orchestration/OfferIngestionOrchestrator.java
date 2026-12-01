package com.workdone.backend.joboffer.orchestration;

import com.workdone.backend.joboffer.analysis.*;
import com.workdone.backend.joboffer.analysis.OfferScoringResult.Status;
import com.workdone.backend.joboffer.ingestion.JobProvider;
import com.workdone.backend.joboffer.ingestion.JobSearchParametersProvider;
import com.workdone.backend.joboffer.ingestion.SearchContext;
import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.model.OfferStatus;
import com.workdone.backend.common.util.ProviderErrorMetrics;
import com.workdone.backend.common.util.ProviderErrorType;
import com.workdone.backend.common.util.ProviderRunMetrics.Counter;
import com.workdone.backend.common.util.ProviderRunMetrics.Row;
import com.workdone.backend.joboffer.notification.DiscordNotifier;
import com.workdone.backend.profile.service.CandidateProfileService;
import com.workdone.backend.joboffer.storage.OfferStore;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

@Slf4j
@Component
@RequiredArgsConstructor
public class OfferIngestionOrchestrator {

    private final List<JobProvider> providers;
    private final OfferEnricher offerEnricher;
    private final OfferStore store;
    private final OfferProcessor offerProcessor;
    private final CandidateProfileService candidateProfileService;
    private final DiscordNotifier notifier;
    private final OfferEmbeddingService embeddingService;
    private final JobSearchParametersProvider searchParametersProvider;
    private final DynamicConfigService dynamicConfigService;
    private final AiExecutionPolicy aiPolicy;
    private final OfferClassificationService classificationService;
    private final ProviderErrorMetrics providerErrorMetrics;

    private final AtomicBoolean isIngestionRunning = new AtomicBoolean(false);

    private volatile IngestionMetrics.Report lastReport;

    public IngestionMetrics.Report lastReport() {
        return lastReport;
    }

    @Scheduled(cron = "${workdone.scheduling.ingestion-cron}", zone = "${workdone.scheduling.zone-id}")
    public void runIngestion() {
        if (!isIngestionRunning.compareAndSet(false, true)) return;

        IngestionMetrics metrics = new IngestionMetrics();
        boolean completed = false;
        try {
            log.info("🚀 [INGESTION] Startujemy nowy run...");
            var budget = aiPolicy.startRun();

            float[] candidateVector = candidateProfileService.getCandidateVector();
            List<SearchContext> contexts = searchParametersProvider.getContexts();
            List<SourcedOffer> allNewOffers = new ArrayList<>();
            Set<String> fetchedRequests = new HashSet<>();
            Set<String> seenInRun = new HashSet<>();

            // KROK 1: Ingestia i Deduplikacja wstępna
            List<JobProvider> globalProviders = providers.stream()
                    .filter(p -> p.scope() == JobProvider.Scope.GLOBAL)
                    .toList();
            List<JobProvider> contextualProviders = providers.stream()
                    .filter(p -> p.scope() == JobProvider.Scope.CONTEXTUAL)
                    .toList();

            SearchContext fallbackContext = contexts.isEmpty() ? SearchContext.builder()
                    .keywords(List.of("java"))
                    .location(SearchContext.REMOTE_GLOBAL)
                    .remoteOnly(true)
                    .maxResults(100)
                    .build() : contexts.getFirst();

            for (JobProvider provider : globalProviders) {
                fetchAndCollect(provider, fallbackContext, fetchedRequests, seenInRun, allNewOffers, metrics);
            }

            for (SearchContext context : contexts) {
                for (JobProvider provider : contextualProviders) {
                    fetchAndCollect(provider, context, fetchedRequests, seenInRun, allNewOffers, metrics);
                }
            }

            if (Thread.currentThread().isInterrupted()) return;
            if (allNewOffers.isEmpty()) {
                completed = true;
                return;
            }

            List<SourcedOffer> staged = new ArrayList<>();
            var vectors = embeddingService.embedOffers(allNewOffers.stream().map(SourcedOffer::offer).toList());
            for (int i = 0; i < allNewOffers.size(); i++) {
                var candidate = allNewOffers.get(i);
                float[] vector = vectors.size() > i ? vectors.get(i) : null;
                var result = offerProcessor.preProcess(candidate.offer(), candidateVector, vector);
                if (result.processed()) {
                    staged.add(new SourcedOffer(result.offer(), candidate.row()));
                } else {
                    recordOutcome(metrics, candidate.row(), result.outcome());
                }
            }

            JobOfferRecord best = null;
            for (var candidate : staged.stream()
                    .sorted(Comparator.comparing((SourcedOffer candidate) -> candidate.offer().matchingScore()).reversed())
                    .toList()) {
                var result = offerProcessor.complete(candidate.offer(), budget);
                recordOutcome(metrics, candidate.row(), result.outcome());
                if (!result.processed()) continue;

                Status status = result.analysis().status();
                if (status == Status.AI) metrics.aiSuccesses++;
                if (status == Status.FAILED) metrics.aiFailures++;
                if (status == Status.SKIPPED) metrics.aiSkips++;
                if (status == Status.LOCAL_ONLY) metrics.localOnly++;
                if (result.band() == MatchingBand.INSTANT) metrics.instantFound++;

                var offer = result.offer();
                if (best == null || offer.priorityScore() > best.priorityScore()) best = offer;
            }
            metrics.aiAttempts = budget.attempts();

            sendBestOfferFallbackIfNeeded(metrics.instantFound, best);
            completed = true;

        } catch (RuntimeException e) {
            log.warn("Ingestion cycle failed ({})", e.getClass().getSimpleName());
        } finally {
            try {
                lastReport = metrics.report(completed);
                log.info("Ingestion completed={} {}", completed, lastReport.totals());
                lastReport.providers().forEach((provider, results) ->
                        log.info("Provider {} {} sources={}", provider, results.total(), results.sources()));
            } finally {
                isIngestionRunning.set(false);
            }
        }
    }

    @Scheduled(cron = "${workdone.scheduling.digest-cron}", zone = "${workdone.scheduling.zone-id}")
    public void sendDailyDigest() {
        try {
            deliverDailyDigest();
        } catch (RuntimeException e) {
            log.warn("Digest cycle failed ({})", e.getClass().getSimpleName());
        }
    }

    private void deliverDailyDigest() {
        log.info("📊 Przygotowuję Daily Digest...");

        // 1. Pobieramy oferty z pasma DIGEST (status ANALYZED)
        List<JobOfferRecord> digestBand = store.findByStatus(OfferStatus.ANALYZED).stream()
                .filter(offer -> classificationService.classify(offer.priorityScore()) == MatchingBand.DIGEST)
                .toList();

        // 2. Pobieramy Top 10 "najlepszych z reszty" (Status: NEW, posortowane po semantyce)
        List<JobOfferRecord> bestOfRest = store.findByStatus(OfferStatus.NEW).stream()
                .sorted(Comparator.comparing(JobOfferRecord::matchingScore, Comparator.nullsFirst(Comparator.naturalOrder())).reversed())
                .limit(10) // Limitujemy, żeby nie spamować
                .toList();

        // 3. Łączymy listy (najpierw pasmo DIGEST)
        List<JobOfferRecord> allDigestOffers = new ArrayList<>();
        allDigestOffers.addAll(digestBand);
        allDigestOffers.addAll(bestOfRest);

        if (!allDigestOffers.isEmpty()) {
            if (!notifier.sendDigest(allDigestOffers)) {
                log.debug("Discord digest skipped or not delivered.");
                return;
            }
            log.info("📊 Wysłano digest: {} (Digest: {}, New: {})",
                    allDigestOffers.size(), digestBand.size(), bestOfRest.size());

            markAsSent(allDigestOffers);
        } else {
            log.info("📊 Brak nowych ofert do wysłania w digest.");
        }
    }

    private void markAsSent(List<JobOfferRecord> offers) {
        for (JobOfferRecord offer : offers) {
            store.updateStatusBySourceUrl(offer.sourceUrl(), OfferStatus.SENT);
        }
    }

    private void sendBestOfferFallbackIfNeeded(int instantOffersSent, JobOfferRecord bestOfferThisRun) {
        if (!dynamicConfigService.isBestOfferFallbackEnabled() || instantOffersSent > 0 || bestOfferThisRun == null) {
            return;
        }
        notifier.sendInstant(bestOfferThisRun);
        log.info("Best-offer fallback selected.");
    }

    private void fetchAndCollect(JobProvider provider, SearchContext context, Set<String> fetchedRequests,
            Set<String> seenInRun, List<SourcedOffer> allNewOffers, IngestionMetrics metrics) {
        if (Thread.currentThread().isInterrupted()) return;
        String name = provider.sourceName();
        metrics.providers.row(name, null);
        List<JobOfferRecord> offers;
        try {
            if (!fetchedRequests.add(provider.requestKey(context))) return;
            offers = Objects.requireNonNull(provider.fetchOffers(context, metrics.providers));
        } catch (RuntimeException e) {
            var row = metrics.providers.row(name, null);
            row.error(ProviderErrorType.OTHER);
            providerErrorMetrics.increment(name, ProviderErrorType.OTHER);
            log.warn("Provider {} failed outside HTTP ({})", name, e.getClass().getSimpleName());
            return;
        }

        metrics.returnedOffers += offers.size();
        for (var raw : offers) {
            Row row = metrics.providers.row(name, provider.sourceOf(raw));
            JobOfferRecord offer = offerEnricher.cleanAndEnrich(raw);
            if (seenInRun.contains(offer.sourceUrl()) || seenInRun.contains(offer.fingerprint())
                    || store.existsBySourceOrFingerprint(offer)) {
                recordOutcome(metrics, row, OfferProcessor.Outcome.UNCHANGED);
                continue;
            }

            seenInRun.add(offer.sourceUrl());
            seenInRun.add(offer.fingerprint());
            allNewOffers.add(new SourcedOffer(offer, row));
        }
    }

    private void recordOutcome(IngestionMetrics metrics, Row row, OfferProcessor.Outcome outcome) {
        switch (outcome) {
            case FILTERED -> {
                metrics.mustHaveFiltered++;
                row.increment(Counter.MUST_HAVE_FILTERED);
            }
            case WRITE_FAILED -> {
                metrics.writeFailures++;
                row.increment(Counter.WRITE_FAILURES);
            }
            case UNCHANGED -> {
                metrics.duplicates++;
                row.increment(Counter.DUPLICATES);
            }
            case PROCESSED -> {
                metrics.processed++;
                row.increment(Counter.PROCESSED);
            }
        }
    }

    private record SourcedOffer(JobOfferRecord offer, Row row) {}
}
