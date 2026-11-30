package com.workdone.backend.joboffer.orchestration;

import com.workdone.backend.joboffer.analysis.*;
import com.workdone.backend.joboffer.analysis.OfferScoringResult.Status;
import com.workdone.backend.joboffer.ingestion.JobProvider;
import com.workdone.backend.joboffer.ingestion.JobSearchParametersProvider;
import com.workdone.backend.joboffer.ingestion.SearchContext;
import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.model.OfferStatus;
import com.workdone.backend.joboffer.notification.DiscordNotifier;
import com.workdone.backend.profile.service.CandidateProfileService;
import com.workdone.backend.joboffer.storage.OfferStore;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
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

    private final AtomicBoolean isIngestionRunning = new AtomicBoolean(false);

    @Scheduled(cron = "${workdone.scheduling.ingestion-cron}", zone = "${workdone.scheduling.zone-id}")
    public void runIngestion() {
        if (!isIngestionRunning.compareAndSet(false, true)) return;

        IngestionMetrics metrics = new IngestionMetrics();
        try {
            log.info("🚀 [INGESTION] Startujemy nowy run...");
            var budget = aiPolicy.startRun();

            float[] candidateVector = candidateProfileService.getCandidateVector();
            List<SearchContext> contexts = searchParametersProvider.getContexts();
            List<JobOfferRecord> allNewOffers = new ArrayList<>();
            Map<String, List<JobOfferRecord>> fetchCache = new HashMap<>();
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
                fetchAndCollect(provider, fallbackContext, fetchCache, seenInRun, allNewOffers, metrics);
            }

            for (SearchContext context : contexts) {
                for (JobProvider provider : contextualProviders) {
                    fetchAndCollect(provider, context, fetchCache, seenInRun, allNewOffers, metrics);
                }
            }

            if (allNewOffers.isEmpty()) {
                log.info("🏁 [INGESTION] Koniec. Brak nowych ofert. {}", metrics);
                return;
            }

            // KROK 2: Faza 1 - Embedding i Szybki Scoring
            List<OfferProcessor.ProcessingResult> candidates = new ArrayList<>();
            List<float[]> vectors = embeddingService.embedOffers(allNewOffers);

            for (int i = 0; i < allNewOffers.size(); i++) {
                JobOfferRecord offer = allNewOffers.get(i);
                float[] vector = (vectors.size() > i) ? vectors.get(i) : null;
                // Local hashes are incompatible with historical remote vectors.
                var result = offerProcessor.preProcess(offer, candidateVector, vector);
                if (result.processed()) {
                    metrics.processedPreAI++;
                    candidates.add(result);
                } else {
                    switch (result.outcome()) {
                        case FILTERED -> metrics.failedMustHave++;
                        case WRITE_FAILED -> metrics.writeFailures++;
                        case UNCHANGED -> metrics.alreadyExists++;
                        case PROCESSED -> throw new IllegalStateException("Processed offer missing from candidates");
                    }
                }
            }

            List<OfferProcessor.ProcessingResult> finalResults = candidates.stream()
                    .sorted(Comparator.comparing((OfferProcessor.ProcessingResult r) -> r.offer().matchingScore()).reversed())
                    .map(res -> offerProcessor.complete(res.offer(), budget))
                    .filter(result -> {
                        if (result.outcome() == OfferProcessor.Outcome.WRITE_FAILED) metrics.writeFailures++;
                        return result.processed();
                    })
                    .toList();

            for (var result : finalResults) {
                Status status = result.analysis().status();
                if (status == Status.AI) metrics.aiSuccesses++;
                if (status == Status.FAILED) metrics.aiFailures++;
                if (status == Status.SKIPPED) metrics.aiSkips++;
                if (status == Status.LOCAL_ONLY) metrics.localOnly++;
                if (result.band() == MatchingBand.INSTANT) metrics.instantFound++;
            }
            metrics.aiAttempts = budget.attempts();

            // KROK 4: Fallback na najlepszą ofertę (jeśli nie było INSTANT)
            JobOfferRecord best = finalResults.stream()
                    .map(OfferProcessor.ProcessingResult::offer)
                    .max(Comparator.comparing(JobOfferRecord::priorityScore))
                    .orElse(null);

            sendBestOfferFallbackIfNeeded(metrics.instantFound, best);

            log.info("🏁 [INGESTION] Run zakończony. {}", metrics);

        } catch (RuntimeException e) {
            log.warn("Ingestion cycle failed ({})", e.getClass().getSimpleName());
        } finally {
            isIngestionRunning.set(false);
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

    private void fetchAndCollect(JobProvider provider,
                                 SearchContext context,
                                 Map<String, List<JobOfferRecord>> fetchCache,
                                 Set<String> seenInRun,
                                 List<JobOfferRecord> allNewOffers,
                                 IngestionMetrics metrics) {
        String requestKey = provider.requestKey(context);
        List<JobOfferRecord> raw;
        if (fetchCache.containsKey(requestKey)) {
            raw = fetchCache.get(requestKey);
            log.debug("Provider {} request reused within ingestion cycle.", provider.sourceName());
        } else {
            try {
                raw = provider.fetchOffers(context);
                fetchCache.put(requestKey, raw);
            } catch (Exception e) {
                log.warn("Provider {} failed ({})", provider.sourceName(), e.getClass().getSimpleName());
                return;
            }
        }

        metrics.totalFetched += raw.size();

        List<JobOfferRecord> unique = raw.stream()
                .map(offerEnricher::cleanAndEnrich)
                .filter(offer -> {
                    boolean seen = seenInRun.contains(offer.sourceUrl()) || seenInRun.contains(offer.fingerprint());
                    if (seen) {
                        metrics.alreadyExists++;
                        return false;
                    }

                    boolean exists = store.existsBySourceOrFingerprint(offer);
                    if (exists) {
                        metrics.alreadyExists++;
                        return false;
                    }

                    seenInRun.add(offer.sourceUrl());
                    seenInRun.add(offer.fingerprint());
                    return true;
                })
                .toList();

        allNewOffers.addAll(unique);
    }
}