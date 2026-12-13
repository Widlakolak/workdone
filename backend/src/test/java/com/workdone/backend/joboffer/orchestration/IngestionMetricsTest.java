package com.workdone.backend.joboffer.orchestration;

import com.workdone.backend.ai.model.OfferAiClient.Id;
import com.workdone.backend.joboffer.analysis.AiExecutionPolicy.ScanType;
import com.workdone.backend.joboffer.analysis.OfferScoringResult;
import org.junit.jupiter.api.Test;

import static com.workdone.backend.joboffer.analysis.OfferScoringResult.Reason.*;
import static com.workdone.backend.joboffer.analysis.OfferScoringResult.Status.*;
import static org.assertj.core.api.Assertions.assertThat;

class IngestionMetricsTest {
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
