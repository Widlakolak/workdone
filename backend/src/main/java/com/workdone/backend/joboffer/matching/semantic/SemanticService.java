package com.workdone.backend.joboffer.matching.semantic;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.joboffer.analysis.MatchingBand;
import com.workdone.backend.joboffer.eligibility.Eligibility;
import com.workdone.backend.joboffer.matching.AssessmentBatch;
import com.workdone.backend.profile.storage.CandidateStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;

import static com.workdone.backend.joboffer.matching.semantic.Embedding.Purpose.QUERY;
import static com.workdone.backend.joboffer.matching.semantic.SemanticDiagnostic.Status.*;

@Service
public class SemanticService {
    private static final Duration INFERENCE_DEADLINE = Duration.ofSeconds(20);
    private static final Duration CACHE_TIME = Duration.ofSeconds(8);
    private static final long COOLDOWN_NANOS = Duration.ofMinutes(5).toNanos();
    private final SemanticWorkerClient worker;
    private final SemanticCache cache;
    private final Clock clock;
    private final LongSupplier ticker;
    private final boolean enabled;
    private final boolean compatible;
    private final int maxAttempts;
    private final int maxSeconds;
    private final AtomicBoolean slot = new AtomicBoolean();
    private long failureAt;
    private boolean failed;

    @Autowired
    public SemanticService(SemanticWorkerClient worker, SemanticCache cache, Clock clock,
                           @Value("${workdone.semantic.enabled:false}") boolean enabled,
                           @Value("${workdone.semantic.model-id:" + EmbeddingIdentity.MODEL + "}") String model,
                           @Value("${workdone.semantic.representation:" + EmbeddingIdentity.REPRESENTATION + "}") String version,
                           @Value("${workdone.semantic.max-inferences-per-run:8}") int maxAttempts,
                           @Value("${workdone.semantic.max-run-seconds:90}") int maxSeconds) {
        this(worker, cache, clock, enabled, model, version, maxAttempts, maxSeconds, System::nanoTime);
    }

    SemanticService(SemanticWorkerClient worker, SemanticCache cache, Clock clock, boolean enabled, String model,
                    String version, int maxAttempts, int maxSeconds, LongSupplier ticker) {
        this.worker = worker;
        this.cache = cache;
        this.clock = clock;
        this.ticker = ticker;
        this.enabled = enabled;
        this.compatible = EmbeddingIdentity.MODEL.equals(model) && EmbeddingIdentity.REPRESENTATION.equals(version);
        this.maxAttempts = Math.clamp(maxAttempts, 0, 8);
        this.maxSeconds = Math.clamp(maxSeconds, 0, 90);
    }

    public Run startRun(boolean readOnly) {
        return new Run(ticker.getAsLong() + TimeUnit.SECONDS.toNanos(maxSeconds), readOnly);
    }

    public final class Run {
        private final long deadline;
        private final boolean readOnly;
        private EmbeddingIdentity identity;
        private int attempts;
        private int candidateVersion;
        private final Map<String, Embedding> localCandidate = new HashMap<>();

        private Run(long deadline, boolean readOnly) {
            this.deadline = deadline;
            this.readOnly = readOnly;
        }
    }

    public record Health(SemanticDiagnostic.Status state, EmbeddingIdentity identity, Integer cacheEntries,
                         int cacheLimit) {}

    public Health health() {
        var disabled = configurationStatus();
        if (disabled != null) return new Health(disabled, null, null, SemanticCache.MAX_ENTRIES);
        if (!slot.compareAndSet(false, true)) return new Health(BUSY, null, null, SemanticCache.MAX_ENTRIES);
        try {
            Integer entries = null;
            try {
                entries = cache.count();
            } catch (RuntimeException ignored) {
                // Stan workera pozostaje dostępny przy awarii cache.
            }
            try {
                checkCooldown();
                var identity = worker.ready(Duration.ofSeconds(2));
                return new Health(AVAILABLE, identity, entries, SemanticCache.MAX_ENTRIES);
            } catch (SemanticWorkerClient.Failure e) {
                coolDown(e);
                return new Health(e.status, null, entries, SemanticCache.MAX_ENTRIES);
            }
        } finally {
            slot.set(false);
        }
    }

    public SemanticDiagnostic evaluate(JobOfferRecord offer, long revision, AssessmentBatch deterministic,
                                       CandidateStore.Version candidate, Run run, Instant lease) {
        var state = configurationStatus();
        if (state == null) state = skip(deterministic, run.readOnly);
        if (state != null) return unavailable(state, candidate, revision, null);
        if (!slot.compareAndSet(false, true)) return unavailable(BUSY, candidate, revision, null);
        try {
            requireTime(run, lease);
            checkCooldown();
            var candidateTexts = SemanticText.candidate(candidate);
            var offerText = SemanticText.offer(offer, deterministic.requirements());
            if (offerText == null || candidateTexts.isEmpty()) return unavailable(EMPTY_INPUT, candidate, revision, run.identity);
            if (run.identity == null) run.identity = worker.ready(limit(run, lease, Duration.ofSeconds(2)));
            if (run.candidateVersion != candidate.version()) {
                run.localCandidate.clear();
                run.candidateVersion = candidate.version();
            }
            var candidates = new ArrayList<Embedding>();
            for (var text : candidateTexts) {
                var value = run.localCandidate.get(text.hash());
                if (value == null) {
                    value = get(text, run, lease);
                    run.localCandidate.put(text.hash(), value);
                }
                candidates.add(value);
            }
            var offerVector = get(offerText, run, lease);
            double best = Double.NEGATIVE_INFINITY;
            int index = 0;
            boolean truncated = offerText.clipped() || offerVector.truncated();
            for (int i = 0; i < candidates.size(); i++) {
                var prepared = candidates.get(i);
                truncated |= candidateTexts.get(i).clipped() || prepared.truncated();
                double score = prepared.cosine(offerVector);
                if (score > best) {
                    index = i;
                    best = score;
                }
            }
            return new SemanticDiagnostic(AVAILABLE, run.identity, QUERY, candidate.version(), revision, clock.instant(), best,
                    reference(offerText, offerVector), reference(candidateTexts.get(index), candidates.get(index)),
                    candidates.size(), truncated);
        } catch (SemanticWorkerClient.Failure e) {
            coolDown(e);
            return unavailable(e.status, candidate, revision, run.identity);
        } catch (RuntimeException e) {
            return unavailable(CACHE_UNAVAILABLE, candidate, revision, run.identity);
        } finally {
            slot.set(false);
        }
    }

    private Embedding get(SemanticText text, Run run, Instant lease) {
        limit(run, lease, CACHE_TIME, CACHE_TIME);
        var existing = cache.get(run.identity, text.hash(), QUERY);
        if (existing.isPresent()) return existing.get();
        if (run.attempts >= maxAttempts) throw new SemanticWorkerClient.Failure(BUDGET_EXHAUSTED);
        var budget = limit(run, lease, INFERENCE_DEADLINE, run.readOnly ? Duration.ZERO : CACHE_TIME);
        // Każde rozpoczęte żądanie liczy się do limitu, również po błędzie workera.
        run.attempts++;
        var result = worker.embed(text.input(), QUERY, run.identity, budget);
        if (!run.readOnly) {
            limit(run, lease, CACHE_TIME, CACHE_TIME);
            cache.put(text.hash(), result);
        }
        return result;
    }

    private void requireTime(Run run, Instant lease) {
        limit(run, lease, Duration.ofSeconds(1));
    }

    private Duration limit(Run run, Instant lease, Duration maximum) {
        return limit(run, lease, maximum, Duration.ZERO);
    }

    private Duration limit(Run run, Instant lease, Duration maximum, Duration reserved) {
        long left = run.deadline - ticker.getAsLong() - reserved.toNanos();
        if (left <= 0) throw new SemanticWorkerClient.Failure(BUDGET_EXHAUSTED);
        if (Thread.currentThread().isInterrupted()) throw new SemanticWorkerClient.Failure(INTERRUPTED);
        if (lease != null) {
            long untilLease = Duration.between(clock.instant(), lease).minusSeconds(3).minus(reserved).toNanos();
            if (untilLease <= 0) throw new SemanticWorkerClient.Failure(LEASE_LIMIT);
            left = Math.min(left, untilLease);
        }
        return Duration.ofNanos(Math.min(left, maximum.toNanos()));
    }

    private void checkCooldown() {
        if (failed && ticker.getAsLong() - failureAt < COOLDOWN_NANOS) throw new SemanticWorkerClient.Failure(COOLDOWN);
    }

    private void coolDown(SemanticWorkerClient.Failure e) {
        switch (e.status) {
            case BUSY, MODEL_MISSING, MODEL_INTEGRITY_FAILED, INITIALIZING, RUNTIME_UNAVAILABLE,
                    WORKER_UNAVAILABLE, TIMEOUT, INCOMPATIBLE_RESPONSE -> {
                failureAt = ticker.getAsLong();
                failed = true;
            }
            default -> { }
        }
    }

    private SemanticDiagnostic.Status configurationStatus() {
        return !enabled ? DISABLED : compatible ? null : INCOMPATIBLE_CONFIGURATION;
    }

    private static SemanticDiagnostic.Status skip(AssessmentBatch batch, boolean preview) {
        return switch (batch.status()) {
            case EXCLUDED -> EXCLUDED;
            case NO_APPLICABLE_PROFILE -> NO_APPLICABLE_PROFILE;
            case RECOMMENDATION -> !preview && batch.primary().band() == MatchingBand.ARCHIVED
                    && batch.primary().eligibility() != Eligibility.Outcome.REVIEW_REQUIRED
                    ? ARCHIVED : null;
        };
    }

    private SemanticDiagnostic unavailable(SemanticDiagnostic.Status status, CandidateStore.Version candidate,
                                           long revision, EmbeddingIdentity identity) {
        return new SemanticDiagnostic(status, identity, QUERY, candidate.version(), revision, clock.instant(),
                null, null, null, 0, null);
    }

    private static SemanticDiagnostic.Input reference(SemanticText text, Embedding vector) {
        return new SemanticDiagnostic.Input(text.hash(), vector.tokenCount(), text.clipped() || vector.truncated());
    }
}
