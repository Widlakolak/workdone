package com.workdone.backend.joboffer.matching.semantic;

import java.time.Instant;

public record SemanticDiagnostic(Status status, EmbeddingIdentity identity, Embedding.Purpose purpose,
                                 int candidateVersion, long offerRevision, Instant evaluatedAt, Double cosine,
                                 Input offer, Input candidate, int comparisons, Boolean truncated) {
    public enum Status {
        AVAILABLE, DISABLED, INCOMPATIBLE_CONFIGURATION, NO_APPLICABLE_PROFILE, EXCLUDED, ARCHIVED, EMPTY_INPUT,
        BUDGET_EXHAUSTED, LEASE_LIMIT, BUSY, COOLDOWN, MODEL_MISSING, MODEL_INTEGRITY_FAILED, INITIALIZING,
        RUNTIME_UNAVAILABLE, WORKER_UNAVAILABLE, TIMEOUT, INCOMPATIBLE_RESPONSE, INTERRUPTED, CACHE_UNAVAILABLE
    }

    public record Input(String hash, int tokenCount, boolean truncated) {}
}
