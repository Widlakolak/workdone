package com.workdone.backend.joboffer.orchestration;

import com.workdone.backend.ai.model.OfferAiClient.Id;
import com.workdone.backend.joboffer.analysis.AiExecutionPolicy.ScanType;
import com.workdone.backend.joboffer.analysis.OfferScoringResult;
import com.workdone.backend.configuration.SearchProfile.Key;
import com.workdone.backend.joboffer.matching.AssessmentBatch;
import com.workdone.backend.joboffer.matching.AssessmentBatch.Assessment;
import com.workdone.backend.joboffer.matching.AssessmentBatch.Restrictions;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static com.workdone.backend.common.util.ProviderRunMetrics.Counter.*;
import static com.workdone.backend.joboffer.analysis.MatchingBand.*;
import static com.workdone.backend.joboffer.eligibility.Eligibility.Outcome.*;

import static com.workdone.backend.joboffer.analysis.OfferScoringResult.Reason.*;
import static com.workdone.backend.joboffer.analysis.OfferScoringResult.Status.*;
import static org.assertj.core.api.Assertions.assertThat;

class IngestionMetricsTest {
    @Test
    void reportsCompletedPollsWithoutNewOffersOnlyAfterObservation() {
        var metrics = new IngestionMetrics(false);
        var row = metrics.providers.row("REMOTIVE", null);
        row.increment(SUCCESSFUL_REQUESTS);
        row.add(RETURNED_OFFERS, 2);
        row.increment(DUPLICATES);
        assertThat(metrics.providers.snapshot().get("REMOTIVE").total().counts()).containsEntry(RUNS_WITHOUT_NEW_OFFERS, 0L);
        row.increment(CHANGED);
        assertThat(metrics.providers.snapshot().get("REMOTIVE").total().counts())
                .containsEntry(RUNS_WITHOUT_NEW_OFFERS, 1L).containsEntry(CHANGED, 1L).containsEntry(DUPLICATES, 1L);
        row.increment(RETURNED_OFFERS);
        row.increment(CREATED);
        assertThat(metrics.providers.snapshot().get("REMOTIVE").total().counts())
                .containsEntry(RUNS_WITHOUT_NEW_OFFERS, 0L).containsEntry(CREATED, 1L);
    }

    @Test
    void separatesProfileEvaluationsFromStoredPrimaryBandsAndAggregatesProviderSources() {
        var metrics = new IngestionMetrics(false);
        var source = metrics.providers.row("ATS", "board-1");
        source.add(RECEIVED_OFFERS, 4);
        source.increment(DUPLICATES);
        var second = metrics.providers.row("ATS", "board-2");
        second.add(RECEIVED_OFFERS, 3);

        var java = new Assessment(Key.JAVA_BACKEND, null, 1, null, REVIEW_REQUIRED, List.of(),
                null, 70d, null, 80d, DIGEST, new Restrictions(false, true, true, List.of()), List.of());
        var fullStack = new Assessment(Key.FULL_STACK, null, 1, null, EXCLUDED, List.of(),
                null, null, null, null, null, new Restrictions(false, false, false, List.of()), List.of());
        metrics.evaluated(new AssessmentBatch(1, 1L, 1, 1L, Instant.EPOCH, "fixture", "fixture",
                AssessmentBatch.Status.RECOMMENDATION, null, List.of(java, fullStack), Key.JAVA_BACKEND, List.of(), false));
        metrics.evaluated(new AssessmentBatch(1, 1L, 1, 1L, Instant.EPOCH, "fixture", "fixture",
                AssessmentBatch.Status.NO_APPLICABLE_PROFILE, null, List.of(), null, List.of(), false));
        metrics.matched(DIGEST, source);
        metrics.matched(TRACKING, second);

        var report = metrics.report(true);
        assertThat(report.startedAt()).isBeforeOrEqualTo(report.finishedAt());
        assertThat(report.receivedOffers()).isEqualTo(7);
        assertThat(report.storedBands()).containsEntry(DIGEST, 1).containsEntry(TRACKING, 1);
        assertThat(report.assessments().evaluatedOffers()).isEqualTo(2);
        assertThat(report.assessments().noApplicableProfile()).isOne();
        assertThat(report.assessments().profiles().get(Key.JAVA_BACKEND).eligibility()).containsOnlyKeys(REVIEW_REQUIRED);
        assertThat(report.assessments().profiles().get(Key.FULL_STACK).bands()).isEmpty();
        assertThat(report.assessments().profiles().get(Key.FULL_STACK).eligibility()).containsEntry(EXCLUDED, 1);
        var provider = report.providers().get("ATS");
        assertThat(provider.total().storedBands()).containsEntry(DIGEST, 1L).containsEntry(TRACKING, 1L);
        assertThat(provider.total().counts()).containsEntry(DUPLICATES, 1L).containsEntry(RECEIVED_OFFERS, 7L);
        assertThat(provider.sources().get("board-2").storedBands()).containsOnlyKeys(TRACKING);
    }

    @Test
    void reportsFinalOutcomesSeparatelyFromReservations() {
        var metrics = new IngestionMetrics(true);
        metrics.analyzed(OfferScoringResult.localOnly());
        metrics.analyzed(new OfferScoringResult(AI, null, Id.GROQ, "m", 50.0));
        metrics.analyzed(new OfferScoringResult(CACHE, null, Id.GROQ, "m", 50.0));
        metrics.analyzed(OfferScoringResult.skipped(RPM));
        metrics.analyzed(OfferScoringResult.skipped(CACHE_UNRESOLVED));
        metrics.analyzed(new OfferScoringResult(FAILED, RATE_LIMITED, Id.GROQ, "m", null));
        metrics.analysisFailed("INTERNAL");
        metrics.aiAttempts = 3;
        var report = metrics.report(true);
        assertThat(report.scanType()).isEqualTo(ScanType.MANUAL);
        assertThat(report.localOnly()).isOne();
        assertThat(report.aiSuccesses()).isOne();
        assertThat(report.aiCached()).isOne();
        assertThat(report.aiSkips()).isEqualTo(2);
        assertThat(report.aiSkipReasons()).containsEntry("RPM", 1).containsEntry("CACHE_UNRESOLVED", 1);
        assertThat(report.aiFailures()).isEqualTo(2);
        assertThat(report.aiErrorReasons()).containsEntry("RATE_LIMITED", 1).containsEntry("INTERNAL", 1);
        assertThat(report.aiAttempts()).isEqualTo(3);
        assertThat(new IngestionMetrics(false).report(false).scanType()).isEqualTo(ScanType.AUTOMATIC);
    }
}
