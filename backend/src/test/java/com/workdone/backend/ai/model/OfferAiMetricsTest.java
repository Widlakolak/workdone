package com.workdone.backend.ai.model;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static com.workdone.backend.ai.storage.AiAnalysisCacheStore.State.*;
import static org.assertj.core.api.Assertions.assertThat;

class OfferAiMetricsTest {
    @Test
    void rateIncludesOnlyCompletedLookupsAndRestartsWithClient() {
        var metrics = new OfferAiMetrics(Instant.EPOCH);
        metrics.record(CACHE_IN_FLIGHT);
        metrics.record(CACHE_UNRESOLVED);
        metrics.cacheErrors.increment();
        metrics.rejected.increment();
        metrics.truncated.increment();
        metrics.saved.increment();
        assertThat(metrics.snapshot().hitRate()).isNull();
        metrics.record(CACHE_HIT);
        metrics.record(CACHE_MISS);
        metrics.record(CACHE_EXPIRED);
        var snapshot = metrics.snapshot();
        assertThat(snapshot.counts()).hasSize(7).allSatisfy((key, count) -> assertThat(count).isOne());
        assertThat(snapshot.hitRateDenominator()).isEqualTo(3);
        assertThat(snapshot.hitRate()).isEqualTo(1.0 / 3);
        assertThat(snapshot.avoidedHttp()).isOne();
        assertThat(snapshot.truncated()).isOne();
        assertThat(snapshot.saved()).isOne();
        var restarted = new OfferAiMetrics(Instant.EPOCH.plusSeconds(5)).snapshot();
        assertThat(restarted.startedAt()).isAfter(snapshot.startedAt());
        assertThat(restarted.hitRate()).isNull();
        assertThat(restarted.hitRateDenominator()).isZero();
    }
}
