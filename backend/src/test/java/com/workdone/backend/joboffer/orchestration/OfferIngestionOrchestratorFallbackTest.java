package com.workdone.backend.joboffer.orchestration;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.model.SourceMetadata;
import com.workdone.backend.common.util.ProviderErrorMetrics;
import com.workdone.backend.configuration.ConfigurationStore;
import com.workdone.backend.configuration.LegacySettings;
import com.workdone.backend.configuration.Preferences;
import com.workdone.backend.configuration.SettingsSnapshot;
import com.workdone.backend.joboffer.matching.StructuredMatching;
import com.workdone.backend.joboffer.analysis.*;
import com.workdone.backend.joboffer.ingestion.JobProvider;
import com.workdone.backend.joboffer.ingestion.JobSearchParametersProvider;
import com.workdone.backend.joboffer.ingestion.SearchContext;
import com.workdone.backend.joboffer.notification.OfferNotifications;
import com.workdone.backend.joboffer.storage.InMemoryOfferStore;
import com.workdone.backend.profile.service.CandidateProfileService;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.workdone.backend.common.util.ProviderRunMetrics.Counter.*;
import static com.workdone.backend.joboffer.orchestration.OfferIngestionOrchestrator.DigestState.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class OfferIngestionOrchestratorFallbackTest {
    private final JobProvider provider = mockProvider();
    private final InMemoryOfferStore store = spy(new InMemoryOfferStore());
    private final OfferProcessor processor = mock(OfferProcessor.class);
    private final OfferNotifications notifications = mock(OfferNotifications.class);
    private final DynamicConfigService config = mock(DynamicConfigService.class);
    private final ProviderErrorMetrics errors = new ProviderErrorMetrics();
    private final AiExecutionPolicy policy = mock(AiExecutionPolicy.class);
    private final CandidateProfileService candidate = mock(CandidateProfileService.class);

    @Test
    void manualAndScheduledScansUseDistinctAttemptCategories() {
        var job = orchestrator(List.of());
        job.runManualIngestion();
        verify(policy).startManualRun();
        verify(policy, never()).startRun();
        job.runIngestion();
        verify(policy).startRun();
    }

    @Test
    void globalDigestReportTracksSelectionAndReplacesItOnFailure() {
        var job = orchestrator(List.of());
        assertThat(job.lastGlobalDigest()).isNull();
        job.sendDailyDigest();
        assertThat(job.lastGlobalDigest().state()).isEqualTo(WAITING_FOR_PROFILE);
        verifyNoInteractions(notifications);

        when(candidate.hasApprovedProfile()).thenReturn(true);
        when(notifications.digest()).thenReturn(null, 0, 3).thenThrow(new IllegalStateException("fixture"));
        job.sendDailyDigest();
        assertThat(job.lastGlobalDigest().state()).isEqualTo(DISABLED);
        job.sendDailyDigest();
        assertThat(job.lastGlobalDigest().state()).isEqualTo(NO_CANDIDATES);
        assertThat(job.lastGlobalDigest().selectedOffers()).isZero();
        job.sendDailyDigest();
        assertThat(job.lastGlobalDigest().state()).isEqualTo(RESERVATION_CHECKED);
        assertThat(job.lastGlobalDigest().selectedOffers()).isEqualTo(3);
        job.sendDailyDigest();
        assertThat(job.lastGlobalDigest().state()).isEqualTo(FAILED);
        assertThat(job.lastGlobalDigest().selectedOffers()).isNull();
    }

    @Test
    void sendsFallbackOnlyForNewEligibleObservation() {
        var offer = offer("new");
        when(provider.fetchOffers(any(), any())).thenReturn(List.of(offer));
        when(config.isBestOfferFallbackEnabled()).thenReturn(true);
        var job = orchestrator(List.of(provider));
        job.runIngestion();
        job.runIngestion();
        verify(notifications, times(1)).legacyFallback(argThat(value -> value.sourceUrl().endsWith("/new")), anyLong());
        assertThat(job.lastReport().duplicates()).isEqualTo(1);
        assertThat(job.lastReport().processed()).isZero();
    }

    @Test
    void firstAttemptRetainsFallbackEligibilityWithoutProviderObservations() {
        store.observe(offer("persisted"));
        when(config.isBestOfferFallbackEnabled()).thenReturn(true);
        var job = orchestrator(List.of());
        job.runIngestion();
        assertThat(job.lastReport().resumed()).isOne();
        assertThat(job.lastReport().processed()).isOne();
        verify(notifications).legacyFallback(argThat(value -> value.sourceUrl().endsWith("/persisted")), anyLong());
    }

    @Test
    void fallbackSkipsTrackingAndArchivedEvenWhenEnabled() {
        when(provider.fetchOffers(any(), any())).thenReturn(List.of(offer("tracking"), offer("archived")));
        when(config.isBestOfferFallbackEnabled()).thenReturn(true);
        var job = orchestrator(List.of(provider));
        when(processor.band(any())).thenAnswer(call -> call.<JobOfferRecord>getArgument(0).sourceUrl().endsWith("/tracking")
                ? MatchingBand.TRACKING : MatchingBand.ARCHIVED);
        job.runIngestion();
        assertThat(job.lastReport().processed()).isEqualTo(2);
        verifyNoInteractions(notifications);
    }

    @Test
    void employerProcessingKeepsAnalysisLocalWithAnAvailableAiBudget() {
        var analysis = mock(OfferAnalysisFacade.class);
        var actual = new OfferProcessor(null, null, null, analysis, null, null);
        var posting = new SourceMetadata.EmployerPosting("demo", "greenhouse:demo", null, null, null,
                null, null, null, null, null, null);
        var employer = offer("employer").withSourceMetadata(SourceMetadata.reported(null, null, null, null, null)
                .withEmployerPosting(posting));
        var budget = mock(AiExecutionPolicy.RunBudget.class);
        assertThat(actual.analyze(employer, budget)).isEqualTo(OfferScoringResult.localOnly());
        verifyNoInteractions(analysis);
        var existing = offer("existing");
        actual.analyze(existing, budget);
        verify(analysis).analyzeOffer(existing, budget);
    }

    @Test
    void isolatesProviderFailureAndAttributesObservationAndFilteringSeparately() {
        JobProvider failed = mockProvider();
        when(failed.sourceName()).thenReturn("failed");
        when(failed.scope()).thenReturn(JobProvider.Scope.GLOBAL);
        when(failed.supports(any())).thenReturn(true);
        when(failed.requestKey(any())).thenReturn("failed");
        when(failed.fetchOffers(any(), any())).thenThrow(new IllegalStateException("synthetic"));
        var filtered = offer("filtered");
        var normal = offer("normal");
        when(provider.sourceOf(any())).thenReturn("feed");
        when(provider.fetchOffers(any(), any())).thenReturn(List.of(filtered, normal, normal));
        var job = orchestrator(List.of(failed, provider));
        doReturn(null).when(processor).prepare(
                argThat(value -> value != null && value.sourceUrl().endsWith("/filtered")), any(), any());
        job.runIngestion();
        var report = job.lastReport();
        assertThat(report.returnedOffers()).isEqualTo(3);
        assertThat(report.created()).isEqualTo(2);
        assertThat(report.duplicates()).isOne();
        assertThat(report.processed()).isOne();
        assertThat(report.mustHaveFiltered()).isOne();
        var feed = report.providers().get("fixture").sources().get("feed");
        assertThat(feed.storedBands()).containsEntry(MatchingBand.DIGEST, 1L);
        assertThat(feed.counts()).containsEntry(CREATED, 2L).containsEntry(PROCESSED, 1L).containsEntry(MUST_HAVE_FILTERED, 1L);
        verify(provider, times(1)).fetchOffers(any(), any());
    }

    @Test
    void failedWriteAndConflictingIdentityDoNotBlockAnotherOffer() {
        var failed = offer("failed");
        var normal = offer("normal").withExternalId("1");
        var conflict = normal.withExternalId("2");
        var invalid = offer("invalid").withSourceUrl("file:///fixture");
        doThrow(new org.springframework.dao.DataAccessResourceFailureException("synthetic"))
                .when(store).observe(argThat(value -> value != null && value.sourceUrl().endsWith("/failed")));
        when(provider.fetchOffers(any(), any())).thenReturn(List.of(failed, normal, conflict, invalid));
        var job = orchestrator(List.of(provider));
        job.runIngestion();
        var report = job.lastReport();
        assertThat(report.writeFailures()).isOne();
        assertThat(report.identityConflicts()).isOne();
        assertThat(report.invalidObservations()).isOne();
        assertThat(report.processed()).isOne();
    }

    @Test
    void waitsForApprovalWithoutClaimingAndPinsOneVersionAcrossProviderCollection() {
        var job = orchestrator(List.of(provider));
        when(candidate.approvedRepresentation()).thenReturn(java.util.Optional.empty());
        when(provider.fetchOffers(any(), any())).thenReturn(List.of(offer("retained")));
        job.runIngestion();
        verify(store, never()).claimPending();
        verifyNoInteractions(notifications);
        assertThat(job.lastReport().waitingForCandidateApproval()).isTrue();
        assertThat(job.lastReport().created()).isOne();

        when(candidate.approvedRepresentation()).thenReturn(java.util.Optional.of(
                new CandidateProfileService.Representation(1, 1, new float[]{1})));
        when(provider.fetchOffers(any(), any())).thenAnswer(call -> {
            when(candidate.approvedRepresentation()).thenReturn(java.util.Optional.of(
                    new CandidateProfileService.Representation(2, 1, new float[]{2})));
            return List.of(offer("next"));
        });
        job.runIngestion();
        verify(processor, times(2)).prepare(any(), argThat(vector -> vector[0] == 1), any());
        assertThat(job.lastReport().candidateProfileVersion()).isEqualTo(1);
        assertThat(job.lastReport().processed()).isEqualTo(2);
        verify(provider, times(2)).fetchOffers(any(), any());
    }

    @Test
    void structuredCycleCollectsWithUsableSearchesButDoesNotClaimWithoutApprovedFacts() {
        var job = orchestrator(List.of(provider));
        var matching = mock(StructuredMatching.class);
        job.initializeStructuredMatching(matching);
        var mode = new SettingsSnapshot(1, new LegacySettings(ScoreThresholds.DEFAULTS, List.of(), List.of(),
                false, false, "mid"), Preferences.EMPTY, null, SettingsSnapshot.MatchingMode.STRUCTURED_V1);
        var profiles = java.util.Arrays.stream(com.workdone.backend.configuration.SearchProfile.Key.values())
                .collect(java.util.stream.Collectors.toMap(key -> key, key -> 1));
        var active = new ConfigurationStore.Active(2, new ConfigurationStore.Revision(3, java.time.Instant.EPOCH,
                new ConfigurationStore.Draft(mode, profiles)));
        when(config.active()).thenReturn(active);
        var plan = new SearchContext(List.of("integracja"), "PL", true, 10, null, SearchContext.Target.EMPLOYMENT);
        when(matching.pin(active)).thenReturn(new StructuredMatching.Cycle(3, 1, null, null, List.of(plan)));
        when(provider.fetchOffers(any(), any())).thenReturn(List.of(offer("retained-structured")));
        job.runIngestion();
        assertThat(job.lastReport().created()).isEqualTo(1);
        assertThat(job.lastReport().waitingForCandidateApproval()).isTrue();
        verify(provider).fetchOffers(eq(plan), any());
        verify(store, never()).claimPending();
        verifyNoInteractions(candidate, processor, notifications);
    }

    private OfferIngestionOrchestrator orchestrator(List<JobProvider> providers) {
        when(provider.scope()).thenReturn(JobProvider.Scope.CONTEXTUAL);
        when(provider.sourceName()).thenReturn("fixture");
        when(provider.supports(any())).thenReturn(true);
        when(provider.requestKey(any())).thenReturn("fixture");
        var search = mock(JobSearchParametersProvider.class);
        var context = SearchContext.builder().build();
        when(search.getContexts()).thenReturn(List.of(context, context));
        when(policy.startRun()).thenReturn(mock(AiExecutionPolicy.RunBudget.class));
        when(processor.prepare(any(), any(), any())).thenAnswer(call -> call.<JobOfferRecord>getArgument(0).withMatchingScore(60.0));
        when(processor.grade(any())).thenAnswer(call -> call.<JobOfferRecord>getArgument(0).withPriorityScore(70.0));
        when(processor.band(any())).thenReturn(MatchingBand.DIGEST);
        when(processor.analyze(any(), any())).thenReturn(OfferScoringResult.localOnly());
        when(candidate.approvedRepresentation()).thenReturn(java.util.Optional.of(new CandidateProfileService.Representation(1, 1, new float[1024])));
        return new OfferIngestionOrchestrator(providers, new OfferEnricher(new OfferFingerprintFactory()), store, processor,
                candidate, notifications, mock(OfferEmbeddingService.class), search, config, policy, errors);
    }

    private static JobProvider mockProvider() {
        var provider = mock(JobProvider.class);
        doCallRealMethod().when(provider).fetchPlanned(any(), any());
        return provider;
    }

    private JobOfferRecord offer(String id) {
        return JobOfferRecord.builder().title("Fixture").companyName("Synthetic").sourcePlatform("fixture")
                .sourceUrl("https://example.test/" + id).build();
    }
}
