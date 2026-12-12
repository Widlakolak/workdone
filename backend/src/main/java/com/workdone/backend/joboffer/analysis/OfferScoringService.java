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
import java.util.concurrent.locks.ReentrantLock;

public class OfferScoringService {

    private static final Logger log = LoggerFactory.getLogger(OfferScoringService.class);

    private final List<ProviderState> providers;

    public OfferScoringService(List<OfferAiClient> clients) {
        this.providers = clients.stream().map(ProviderState::new).toList();
    }

    public OfferScoringResult score(JobOfferRecord offer, RunBudget budget) {
        if (budget == null) return OfferScoringResult.skipped(Reason.NO_RUN);

        OfferScoringResult outcome = OfferScoringResult.skipped(Reason.NO_ELIGIBLE_PROVIDER);
        for (ProviderState provider : providers) {
            if (Thread.currentThread().isInterrupted()) {
                return OfferScoringResult.skipped(Reason.INTERRUPTED);
            }
            if (!provider.lock.tryLock()) continue;

            try {
                if (provider.quarantined) continue;
                OfferAiClient client = provider.client;
                var result = client.analyze(offer, budget);
                if (result.skipped() != null) {
                    if (outcome.status() != Status.FAILED) outcome = OfferScoringResult.skipped(result.skipped());
                    if (result.skipped() == Reason.BUDGET_EXHAUSTED || result.skipped() == Reason.BUDGET_UNAVAILABLE)
                        return outcome;
                    continue;
                }
                Failure failure = result.failure();
                if (failure == null) {
                    return new OfferScoringResult(Status.AI, null, client.id(), client.model(), result.score());
                }

                Reason reason = Reason.valueOf(failure.name());
                outcome = new OfferScoringResult(Status.FAILED, reason, client.id(), client.model(), null);
                if (failure == Failure.INTERRUPTED) return outcome;
                if (failure == Failure.PERMANENT) provider.quarantined = true;
                log.warn("Offer AI provider {} model {} failed ({})", client.id(), client.model(), reason);
            } finally {
                provider.lock.unlock();
            }
        }
        return outcome;
    }

    private static final class ProviderState {
        private final OfferAiClient client;
        private final ReentrantLock lock = new ReentrantLock();
        private boolean quarantined;

        private ProviderState(OfferAiClient client) {
            this.client = client;
        }
    }
}
