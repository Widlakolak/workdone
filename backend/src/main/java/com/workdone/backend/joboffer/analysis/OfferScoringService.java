package com.workdone.backend.joboffer.analysis;

import com.workdone.backend.ai.model.OfferAiClient;
import com.workdone.backend.ai.model.OfferAiClient.Failure;
import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.joboffer.analysis.AiExecutionPolicy.RunBudget;
import com.workdone.backend.joboffer.analysis.OfferScoringResult.Reason;
import com.workdone.backend.joboffer.analysis.OfferScoringResult.Status;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;

public class OfferScoringService {

    private static final Logger log = LoggerFactory.getLogger(OfferScoringService.class);
    private static final Duration MAX_COOLDOWN = Duration.ofMinutes(15);
    private static final Duration RETRY_COOLDOWN = Duration.ofSeconds(30);
    private static final Duration TRANSIENT_COOLDOWN = Duration.ofSeconds(10);

    private final List<ProviderState> providers;
    private final Clock clock;

    public OfferScoringService(List<OfferAiClient> clients, Clock clock) {
        this.providers = clients.stream().map(ProviderState::new).toList();
        this.clock = clock;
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
                if (provider.quarantined || clock.instant().isBefore(provider.cooldownUntil)) continue;
                if (!budget.tryReserve()) {
                    // Preserve the last actual failure if this call spent an attempt.
                    if (outcome.status() == Status.FAILED) return outcome;
                    return OfferScoringResult.skipped(Reason.BUDGET_EXHAUSTED);
                }

                OfferAiClient client = provider.client;
                var result = client.analyze(offer);
                Failure failure = result.failure();
                if (failure == null) {
                    return new OfferScoringResult(Status.AI, null, client.id(), client.model(), result.score());
                }

                Reason reason = Reason.valueOf(failure.name());
                outcome = new OfferScoringResult(Status.FAILED, reason, client.id(), client.model(), null);
                if (failure == Failure.INTERRUPTED) return outcome;
                Instant now = clock.instant();
                if (failure == Failure.PERMANENT) {
                    provider.quarantined = true;
                } else {
                    Duration cooldown = failure == Failure.RATE_LIMITED
                            ? retryAfter(result.retryAfter(), now) : TRANSIENT_COOLDOWN;
                    provider.cooldownUntil = now.plus(cooldown);
                }
                log.warn("Offer AI provider {} model {} failed ({})", client.id(), client.model(), reason);
            } finally {
                provider.lock.unlock();
            }
        }
        return outcome;
    }

    private static Duration retryAfter(String header, Instant now) {
        if (header == null || header.length() > 128) return RETRY_COOLDOWN;
        Duration requested;
        try {
            String value = header.strip();
            if (value.matches("[0-9]{1,18}")) {
                requested = Duration.ofSeconds(Long.parseLong(value));
            } else {
                Instant retryAt = ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
                requested = Duration.between(now, retryAt);
            }
        } catch (DateTimeParseException e) {
            return RETRY_COOLDOWN;
        }
        if (requested.isNegative() || requested.isZero()) return Duration.ofSeconds(1);
        return requested.compareTo(MAX_COOLDOWN) > 0 ? MAX_COOLDOWN : requested;
    }

    private static final class ProviderState {
        private final OfferAiClient client;
        private final ReentrantLock lock = new ReentrantLock();
        private boolean quarantined;
        private Instant cooldownUntil = Instant.MIN;

        private ProviderState(OfferAiClient client) {
            this.client = client;
        }
    }
}
