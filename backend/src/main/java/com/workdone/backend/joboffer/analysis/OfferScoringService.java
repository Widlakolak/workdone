package com.workdone.backend.joboffer.analysis;

import com.workdone.backend.ai.model.OfferAiClient;
import com.workdone.backend.ai.model.OfferAiClient.Failure;
import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.joboffer.analysis.AiExecutionPolicy.RunBudget;
import com.workdone.backend.joboffer.analysis.OfferScoringResult.Reason;
import com.workdone.backend.joboffer.analysis.OfferScoringResult.Status;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

public class OfferScoringService {

    private static final Logger log = LoggerFactory.getLogger(OfferScoringService.class);

    private final List<ProviderState> providers;

    public OfferScoringService(List<OfferAiClient> clients) {
        this.providers = clients.stream().map(ProviderState::new).toList();
    }

    public boolean quarantined(OfferAiClient.Id id) {
        return providers.stream().anyMatch(provider -> provider.client.id() == id && provider.quarantined);
    }

    public OfferScoringResult score(JobOfferRecord offer, RunBudget budget) {
        if (budget == null) return OfferScoringResult.skipped(Reason.NO_RUN);

        OfferScoringResult outcome = OfferScoringResult.skipped(Reason.NO_ELIGIBLE_PROVIDER);
        for (ProviderState provider : providers) {
            if (Thread.currentThread().isInterrupted()) {
                return OfferScoringResult.skipped(Reason.INTERRUPTED);
            }
            if (provider.quarantined) continue;
            OfferAiClient client = provider.client;
            var result = client.analyze(offer, budget);
            if (result.skipped() != null) {
                Reason reason = result.skipped();
                if (reason == Reason.CACHE_IN_FLIGHT || reason == Reason.CACHE_UNRESOLVED
                        || reason == Reason.CACHE_ERROR || reason == Reason.INPUT_REJECTED
                        || reason == Reason.BUDGET_UNAVAILABLE)
                    return OfferScoringResult.skipped(reason);
                if (outcome.status() != Status.FAILED) outcome = OfferScoringResult.skipped(reason);
                continue;
            }
            Failure failure = result.failure();
            if (failure == null) {
                return new OfferScoringResult(result.cached() ? Status.CACHE : Status.AI,
                        null, client.id(), client.model(), result.score());
            }

            Reason reason = Reason.valueOf(failure.name());
            outcome = new OfferScoringResult(Status.FAILED, reason, client.id(), client.model(), null);
            if (result.unknown() || failure == Failure.INTERRUPTED) return outcome;
            if (failure == Failure.PERMANENT) provider.quarantined = true;
            log.warn("Offer AI provider {} model {} failed ({})", client.id(), client.model(), reason);
        }
        return outcome;
    }

    private static final class ProviderState {
        private final OfferAiClient client;
        private volatile boolean quarantined;

        private ProviderState(OfferAiClient client) {
            this.client = client;
        }
    }
}
