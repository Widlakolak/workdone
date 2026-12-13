package com.workdone.backend.joboffer.analysis;

import com.workdone.backend.ai.model.OfferAiClient.Id;

public record OfferScoringResult(Status status, Reason reason, Id provider, String model, Double score) {

    public enum Status { LOCAL_ONLY, AI, CACHE, SKIPPED, FAILED }

    public enum Reason {
        DISABLED, NO_RUN, CACHE_IN_FLIGHT, CACHE_UNRESOLVED, CACHE_ERROR, INPUT_REJECTED,
        NO_ELIGIBLE_PROVIDER, BUDGET_EXHAUSTED,
        RPM, RPD, MANUAL_LIMIT, AUTOMATIC_LIMIT, TPM, TPD, COOLDOWN, BUDGET_UNAVAILABLE,
        NO_COST_UNCONFIRMED, AUTHORIZATION_EXPIRED, QUOTA_EXHAUSTED, BILLING_BLOCKED, MODEL_UNAVAILABLE, AUTHENTICATION_FAILED,
        PERMANENT, RATE_LIMITED, TRANSIENT, INVALID_PAYLOAD, INTERRUPTED
    }

    public static OfferScoringResult localOnly() {
        return new OfferScoringResult(Status.LOCAL_ONLY, Reason.DISABLED, null, null, null);
    }

    public static OfferScoringResult skipped(Reason reason) {
        return new OfferScoringResult(Status.SKIPPED, reason, null, null, null);
    }
}
