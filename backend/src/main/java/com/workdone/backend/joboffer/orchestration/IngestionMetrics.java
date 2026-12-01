package com.workdone.backend.joboffer.orchestration;

import com.workdone.backend.common.util.ProviderRunMetrics;
import com.workdone.backend.common.util.ProviderRunMetrics.ProviderSummary;

import java.time.Instant;
import java.util.Map;

import static com.workdone.backend.common.util.ProviderRunMetrics.Counter.RECEIVED_OFFERS;

public class IngestionMetrics {
    final ProviderRunMetrics providers = new ProviderRunMetrics();
    int returnedOffers;
    int duplicates;
    int mustHaveFiltered;
    int processed;
    int writeFailures;
    int aiAttempts;
    int aiSuccesses;
    int aiFailures;
    int localOnly;
    int aiSkips;
    int instantFound;

    Report report(boolean completed) {
        var providerReports = providers.snapshot();
        long received = providerReports.values().stream()
                .mapToLong(report -> report.total().counts().get(RECEIVED_OFFERS)).sum();
        return new Report(Instant.now(), completed, received, returnedOffers, duplicates, mustHaveFiltered,
                processed, writeFailures, aiAttempts, aiSuccesses, aiFailures, aiSkips, localOnly,
                instantFound, providerReports);
    }

    public record Report(Instant finishedAt, boolean completed, long receivedOffers, int returnedOffers,
                         int duplicates, int mustHaveFiltered, int processed, int writeFailures,
                         int aiAttempts, int aiSuccesses, int aiFailures, int aiSkips, int localOnly,
                         int instantFound, Map<String, ProviderSummary> providers) {
        String totals() {
            return ("Odebrane=%d, zwrócone=%d, duplikaty=%d, Must-Have=%d, zapisane=%d, błędy zapisu=%d, "
                    + "AI=%d prób/%d ocen/%d niepowodzeń/%d pominięć, lokalnie=%d, INSTANT=%d")
                    .formatted(receivedOffers, returnedOffers, duplicates, mustHaveFiltered, processed, writeFailures,
                            aiAttempts, aiSuccesses, aiFailures, aiSkips, localOnly, instantFound);
        }
    }
}
