package com.workdone.backend.joboffer.orchestration;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.util.ProviderErrorMetrics;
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
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class OfferIngestionOrchestratorFallbackTest {
    private final JobProvider provider = mock(JobProvider.class);
    private final InMemoryOfferStore store = spy(new InMemoryOfferStore());
    private final OfferProcessor processor = mock(OfferProcessor.class);
    private final OfferNotifications notifications = mock(OfferNotifications.class);
    private final DynamicConfigService config = mock(DynamicConfigService.class);
    private final ProviderErrorMetrics errors = new ProviderErrorMetrics();
    private final AiExecutionPolicy policy = mock(AiExecutionPolicy.class);

    @Test
    void sendsFallbackOnlyForNewEligibleObservation() {
        var offer = offer("new");
        when(provider.fetchOffers(any(), any())).thenReturn(List.of(offer));
        when(config.isBestOfferFallbackEnabled()).thenReturn(true);
        var job = orchestrator(List.of(provider));
        job.runIngestion();
        job.runIngestion();
        verify(notifications, times(1)).instant(argThat(value -> value.sourceUrl().endsWith("/new")), anyLong());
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
        verify(notifications).instant(argThat(value -> value.sourceUrl().endsWith("/persisted")), anyLong());
    }

    @Test
    void isolatesProviderFailureAndAttributesObservationAndFilteringSeparately() {
        JobProvider failed = mock(JobProvider.class);
        when(failed.sourceName()).thenReturn("failed");
        when(failed.scope()).thenReturn(JobProvider.Scope.GLOBAL);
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
        var feed = report.providers().get("fixture").sources().get("feed").counts();
        assertThat(feed).containsEntry(CREATED, 2L).containsEntry(PROCESSED, 1L).containsEntry(MUST_HAVE_FILTERED, 1L);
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

    private OfferIngestionOrchestrator orchestrator(List<JobProvider> providers) {
        when(provider.scope()).thenReturn(JobProvider.Scope.CONTEXTUAL);
        when(provider.sourceName()).thenReturn("fixture");
        when(provider.requestKey(any())).thenReturn("fixture");
        var search = mock(JobSearchParametersProvider.class);
        var context = SearchContext.builder().build();
        when(search.getContexts()).thenReturn(List.of(context, context));
        when(policy.startRun()).thenReturn(mock(AiExecutionPolicy.RunBudget.class));
        when(processor.prepare(any(), any(), any())).thenAnswer(call -> call.<JobOfferRecord>getArgument(0).withMatchingScore(60.0));
        when(processor.grade(any())).thenAnswer(call -> call.<JobOfferRecord>getArgument(0).withPriorityScore(70.0));
        when(processor.band(any())).thenReturn(MatchingBand.DIGEST);
        when(processor.analyze(any(), any())).thenReturn(OfferScoringResult.localOnly());
        return new OfferIngestionOrchestrator(providers, new OfferEnricher(new OfferFingerprintFactory()), store, processor,
                mock(CandidateProfileService.class), notifications, mock(OfferEmbeddingService.class), search, config, policy, errors);
    }

    private JobOfferRecord offer(String id) {
        return JobOfferRecord.builder().title("Fixture").companyName("Synthetic").sourcePlatform("fixture")
                .sourceUrl("https://example.test/" + id).build();
    }
}
