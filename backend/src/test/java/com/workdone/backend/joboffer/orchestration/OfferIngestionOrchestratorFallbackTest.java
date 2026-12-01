package com.workdone.backend.joboffer.orchestration;

import com.workdone.backend.ai.model.OfferAiProperties;
import com.workdone.backend.common.config.WorkDoneProperties;
import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.model.OfferStatus;
import com.workdone.backend.common.util.ProviderErrorMetrics;
import com.workdone.backend.common.util.ProviderRunMetrics;
import com.workdone.backend.joboffer.analysis.*;
import com.workdone.backend.joboffer.ingestion.JobProvider;
import com.workdone.backend.joboffer.ingestion.JobSearchParametersProvider;
import com.workdone.backend.joboffer.ingestion.SearchContext;
import com.workdone.backend.joboffer.notification.DiscordNotifier;
import com.workdone.backend.joboffer.orchestration.OfferEnricher;
import com.workdone.backend.joboffer.orchestration.OfferIngestionOrchestrator;
import com.workdone.backend.joboffer.orchestration.OfferProcessor;
import com.workdone.backend.joboffer.storage.OfferStore;
import com.workdone.backend.profile.service.CandidateProfileService;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.mock.env.MockEnvironment;

import static com.workdone.backend.common.util.ProviderRunMetrics.Counter.*;
import static com.workdone.backend.joboffer.orchestration.OfferProcessor.Outcome.WRITE_FAILED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class OfferIngestionOrchestratorFallbackTest {

    private JobProvider provider;
    private OfferEnricher offerEnricher;
    private OfferStore store;
    private OfferProcessor offerProcessor;
    private CandidateProfileService candidateProfileService;
    private OfferClassificationService classificationService;
    private DiscordNotifier notifier;
    private WorkDoneProperties properties;
    private OfferEmbeddingService embeddingService;
    private JobSearchParametersProvider searchParametersProvider;
    private DynamicConfigService dynamicConfigService;
    private AiExecutionPolicy aiPolicy;
    private OfferIngestionOrchestrator orchestrator;

    @BeforeEach
    void setUp() {
        provider = mock(JobProvider.class);
        when(provider.scope()).thenReturn(JobProvider.Scope.CONTEXTUAL);
        offerEnricher = mock(OfferEnricher.class);
        store = mock(OfferStore.class);
        offerProcessor = mock(OfferProcessor.class);
        candidateProfileService = mock(CandidateProfileService.class);
        classificationService = mock(OfferClassificationService.class);
        notifier = mock(DiscordNotifier.class);
        properties = mock(WorkDoneProperties.class);
        embeddingService = mock(OfferEmbeddingService.class);
        searchParametersProvider = mock(JobSearchParametersProvider.class);
        dynamicConfigService = mock(DynamicConfigService.class);
        aiPolicy = new AiExecutionPolicy(new OfferAiProperties(List.of(), "0", null, null, null), new MockEnvironment());

        orchestrator = new OfferIngestionOrchestrator(
                List.of(provider),
                offerEnricher,
                store,
                offerProcessor,
                candidateProfileService,
                notifier,
                embeddingService,
                searchParametersProvider,
                dynamicConfigService,
                aiPolicy,
                classificationService,
                new ProviderErrorMetrics()
        );
    }

    @Test
    void shouldSendBestOfferWhenFallbackIsEnabledAndNoInstantOffers() {
        JobOfferRecord rawOffer = createSampleOffer("1");
        // Oferta po fazie 1 (semantyka)
        JobOfferRecord preProcessedOffer = rawOffer.withMatchingScore(80.0);
        // Oferta po fazie 2 (AI)
        JobOfferRecord finalOffer = preProcessedOffer.withPriorityScore(77.0).withStatus(OfferStatus.ANALYZED);

        SearchContext context = SearchContext.builder().location("Poland").build();

        when(candidateProfileService.getCandidateVector()).thenReturn(new float[]{0.1f});
        when(searchParametersProvider.getContexts()).thenReturn(List.of(context));
        when(provider.sourceName()).thenReturn("TEST_PROVIDER");
        when(provider.fetchOffers(eq(context), any())).thenReturn(List.of(rawOffer));
        when(offerEnricher.cleanAndEnrich(rawOffer)).thenReturn(rawOffer);
        when(store.existsBySourceOrFingerprint(rawOffer)).thenReturn(false);
        when(embeddingService.embedOffers(any())).thenReturn(List.of(new float[]{0.1f}));

        // Mockujemy nową logikę OfferProcessor
        when(offerProcessor.preProcess(eq(rawOffer), any(), any()))
                .thenReturn(new OfferProcessor.ProcessingResult(preProcessedOffer, null, OfferProcessor.Outcome.PROCESSED, null));

        when(offerProcessor.complete(eq(preProcessedOffer), any()))
                .thenReturn(new OfferProcessor.ProcessingResult(finalOffer, MatchingBand.DIGEST, OfferProcessor.Outcome.PROCESSED, OfferScoringResult.localOnly()));
        when(dynamicConfigService.isBestOfferFallbackEnabled()).thenReturn(true);

        orchestrator.runIngestion();

        Mockito.verify(notifier).sendInstant(finalOffer);
    }

    @Test
    void shouldContinueIngestionWhenCandidateVectorIsMissing() {
        JobOfferRecord rawOffer = createSampleOffer("2");
        SearchContext context = SearchContext.builder().location("Poland").build();

        when(candidateProfileService.getCandidateVector()).thenReturn(null);
        when(searchParametersProvider.getContexts()).thenReturn(List.of(context));
        when(provider.sourceName()).thenReturn("TEST_PROVIDER");
        when(provider.fetchOffers(eq(context), any())).thenReturn(List.of(rawOffer));
        when(offerEnricher.cleanAndEnrich(rawOffer)).thenReturn(rawOffer);
        when(store.existsBySourceOrFingerprint(rawOffer)).thenReturn(false);
        when(embeddingService.embedOffers(any())).thenReturn(List.of(new float[]{0.1f}));

        // Mockujemy pominięcie w fazie 1
        when(offerProcessor.preProcess(any(), any(), any())).thenReturn(OfferProcessor.ProcessingResult.skipped());

        orchestrator.runIngestion();

        Mockito.verify(provider).fetchOffers(eq(context), any());
    }

    @Test
    void failedStagingDoesNotTriggerAnalysisAndLaterOffersStillComplete() {
        JobOfferRecord failed = createSampleOffer("1");
        JobOfferRecord valid = createSampleOffer("2");
        SearchContext context = SearchContext.builder().location("Poland").build();
        when(searchParametersProvider.getContexts()).thenReturn(List.of(context));
        when(provider.sourceName()).thenReturn("TEST_PROVIDER");
        when(provider.fetchOffers(eq(context), any())).thenReturn(List.of(failed, valid));
        when(offerEnricher.cleanAndEnrich(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(embeddingService.embedOffers(any())).thenReturn(List.of());
        when(offerProcessor.preProcess(eq(failed), any(), any()))
                .thenReturn(new OfferProcessor.ProcessingResult(failed, null, WRITE_FAILED, null));
        when(offerProcessor.preProcess(eq(valid), any(), any()))
                .thenReturn(new OfferProcessor.ProcessingResult(valid, null, OfferProcessor.Outcome.PROCESSED, null));
        when(offerProcessor.complete(eq(valid), any()))
                .thenReturn(new OfferProcessor.ProcessingResult(valid, MatchingBand.TRACKING, OfferProcessor.Outcome.PROCESSED, OfferScoringResult.localOnly()));

        orchestrator.runIngestion();

        Mockito.verify(offerProcessor, Mockito.never()).complete(eq(failed), any());
        Mockito.verify(offerProcessor).complete(eq(valid), any());
    }

    @Test
    void failedProviderDoesNotStopTheNextAndCachedRequestsAreNotCountedTwice() {
        JobProvider failed = mock(JobProvider.class);
        when(failed.sourceName()).thenReturn("FAILED_PROVIDER");
        when(failed.scope()).thenReturn(JobProvider.Scope.GLOBAL);
        when(failed.requestKey(any())).thenReturn("failed");
        when(failed.fetchOffers(any(), any())).thenThrow(new IllegalStateException("Synthetic private details"));

        JobOfferRecord duplicate = createSampleOffer("duplicate");
        JobOfferRecord filtered = createSampleOffer("filtered");
        JobOfferRecord staged = createSampleOffer("staged");
        JobOfferRecord writeFailed = createSampleOffer("write-failed");
        JobOfferRecord completed = staged.withPriorityScore(70.0);
        SearchContext context = SearchContext.builder().location("Fixture").build();

        when(searchParametersProvider.getContexts()).thenReturn(List.of(context, context));
        when(provider.sourceName()).thenReturn("RSS_AGGREGATOR");
        when(provider.requestKey(any())).thenReturn("rss");
        when(provider.sourceOf(any())).thenReturn("Test Feed");
        when(provider.fetchOffers(any(), any())).thenAnswer(invocation -> {
            ProviderRunMetrics metrics = invocation.getArgument(1);
            var row = metrics.row("RSS_AGGREGATOR", "Test Feed");
            row.increment(REQUESTS);
            row.increment(SUCCESSFUL_REQUESTS);
            row.add(RECEIVED_OFFERS, 5);
            row.increment(LOCATION_FILTERED);
            row.add(RETURNED_OFFERS, 4);
            return List.of(duplicate, filtered, staged, writeFailed);
        });
        when(offerEnricher.cleanAndEnrich(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(store.existsBySourceOrFingerprint(duplicate)).thenReturn(true);
        when(embeddingService.embedOffers(any())).thenReturn(List.of());
        when(offerProcessor.preProcess(eq(filtered), any(), any())).thenReturn(OfferProcessor.ProcessingResult.skipped());
        when(offerProcessor.preProcess(eq(writeFailed), any(), any()))
                .thenReturn(new OfferProcessor.ProcessingResult(writeFailed, null, WRITE_FAILED, null));
        when(offerProcessor.preProcess(eq(staged), any(), any()))
                .thenReturn(new OfferProcessor.ProcessingResult(staged, null, OfferProcessor.Outcome.PROCESSED, null));
        when(offerProcessor.complete(eq(staged), any()))
                .thenReturn(new OfferProcessor.ProcessingResult(completed, MatchingBand.DIGEST, OfferProcessor.Outcome.PROCESSED,
                        OfferScoringResult.localOnly()));

        var orchestrator = new OfferIngestionOrchestrator(List.of(failed, provider), offerEnricher, store,
                offerProcessor, candidateProfileService, notifier, embeddingService, searchParametersProvider,
                dynamicConfigService, aiPolicy, classificationService, new ProviderErrorMetrics());
        orchestrator.runIngestion();

        Mockito.verify(provider).fetchOffers(eq(context), any());
        var report = orchestrator.lastReport();
        assertThat(report.completed()).isTrue();
        assertThat(report.receivedOffers()).isEqualTo(5);
        assertThat(report.returnedOffers()).isEqualTo(4);
        assertThat(report.duplicates()).isOne();
        assertThat(report.mustHaveFiltered()).isOne();
        assertThat(report.processed()).isOne();
        assertThat(report.writeFailures()).isOne();
        assertThat(report.providers().get("FAILED_PROVIDER").total().errors())
                .containsEntry(com.workdone.backend.common.util.ProviderErrorType.OTHER, 1L);
        assertThat(report.providers().get("RSS_AGGREGATOR").sources().get("Test Feed").counts())
                .containsEntry(REQUESTS, 1L).containsEntry(LOCATION_FILTERED, 1L)
                .containsEntry(DUPLICATES, 1L).containsEntry(MUST_HAVE_FILTERED, 1L)
                .containsEntry(PROCESSED, 1L).containsEntry(WRITE_FAILURES, 1L);
    }

    @Test
    void disabledOrFailedDigestDoesNotMarkOffersSent() {
        JobOfferRecord offer = createSampleOffer("1").withMatchingScore(70.0);
        when(store.findByStatus(OfferStatus.NEW)).thenReturn(List.of(offer));
        when(store.findByStatus(OfferStatus.ANALYZED)).thenReturn(List.of());
        when(notifier.sendDigest(List.of(offer))).thenReturn(false);

        orchestrator.sendDailyDigest();

        Mockito.verify(notifier).sendDigest(List.of(offer));
        Mockito.verify(store, Mockito.never()).updateStatusBySourceUrl(offer.sourceUrl(), OfferStatus.SENT);
    }

    private JobOfferRecord createSampleOffer(String id) {
        return JobOfferRecord.builder()
                .id(id)
                .fingerprint("fp-" + id)
                .title("Offer " + id)
                .companyName("ACME")
                .sourceUrl("https://example.com/job/" + id)
                .location("Remote")
                .rawDescription("Desc")
                .salaryRange("n/a")
                .techStack(List.of("Java"))
                .matchingScore(0.0)
                .priorityScore(0.0)
                .status(OfferStatus.NEW)
                .publishedAt(LocalDateTime.now())
                .sourcePlatform("TEST")
                .build();
    }
}
