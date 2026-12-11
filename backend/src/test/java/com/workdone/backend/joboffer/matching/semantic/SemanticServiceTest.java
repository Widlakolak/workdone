package com.workdone.backend.joboffer.matching.semantic;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.configuration.Preferences;
import com.workdone.backend.configuration.SearchProfile;
import com.workdone.backend.joboffer.analysis.MatchingBand;
import com.workdone.backend.joboffer.eligibility.Eligibility;
import com.workdone.backend.joboffer.matching.AssessmentBatch;
import com.workdone.backend.joboffer.matching.AssessmentEngine;
import com.workdone.backend.joboffer.matching.MatchingVocabulary;
import com.workdone.backend.joboffer.matching.OfferRequirements;
import com.workdone.backend.profile.domain.CandidateFact;
import com.workdone.backend.profile.domain.CandidateReview;
import com.workdone.backend.profile.storage.CandidateStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static com.workdone.backend.joboffer.matching.semantic.Embedding.Purpose.QUERY;
import static com.workdone.backend.joboffer.matching.semantic.SemanticDiagnostic.Status.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SemanticServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-07T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final JobOfferRecord OFFER = JobOfferRecord.builder().title("Backend Developer")
            .rawDescription("Zakres obowiązków:\nObsługa zamówień.\nBenefits:\nKarnet sportowy").build();
    private static final CandidateStore.Version CANDIDATE = candidate(1);
    private final SemanticWorkerClient worker = mock(SemanticWorkerClient.class);
    private final SemanticCache cache = mock(SemanticCache.class);
    private final AtomicLong nanos = new AtomicLong();
    private final EmbeddingIdentity identity = identity('a');

    @BeforeEach
    void defaults() {
        when(worker.ready(any())).thenReturn(identity);
        when(cache.get(any(), anyString(), eq(QUERY))).thenReturn(Optional.empty());
        when(worker.embed(anyString(), eq(QUERY), eq(identity), any())).thenReturn(vector(identity, QUERY));
    }

    @Test
    void disabledExcludedArchivedAndNoApplicableProfilesSkipAllRemoteWork() {
        var disabled = service(false, 8, 90);
        assertThat(compare(disabled, disabled.startRun(false), OFFER, CANDIDATE, 101).status()).isEqualTo(DISABLED);
        var enabled = service(true, 8, 90);
        var run = enabled.startRun(false);
        for (var status : List.of(AssessmentBatch.Status.EXCLUDED, AssessmentBatch.Status.NO_APPLICABLE_PROFILE)) {
            var result = enabled.evaluate(OFFER, 101, batch(OFFER, status, MatchingBand.INSTANT, 1), CANDIDATE, run, null);
            assertThat(result.status()).isIn(EXCLUDED, NO_APPLICABLE_PROFILE);
        }
        assertThat(enabled.evaluate(OFFER, 101, batch(OFFER, AssessmentBatch.Status.RECOMMENDATION, MatchingBand.ARCHIVED, 1),
                CANDIDATE, run, null).status()).isEqualTo(ARCHIVED);
        verifyNoInteractions(cache);
        verify(worker, never()).ready(any());
    }

    @Test
    void candidateReuseBudgetAndReadOnlyPreview() {
        var service = service(true, 3, 90);
        var run = service.startRun(false);
        var first = compare(service, run, OFFER, CANDIDATE, 101);
        var second = compare(service, run, OFFER.withTitle("Backend Developer Java"), CANDIDATE, 102);
        var exhausted = compare(service, run, OFFER.withTitle("Backend Developer Kotlin"), CANDIDATE, 103);
        assertThat(first.cosine()).isEqualTo(1);
        assertThat(first.candidate().hash()).isEqualTo(second.candidate().hash());
        assertThat(first.offer().hash()).isNotEqualTo(second.offer().hash());
        assertThat(second.offerRevision()).isEqualTo(102);
        assertThat(second.candidateVersion()).isEqualTo(1);
        assertThat(exhausted.status()).isEqualTo(BUDGET_EXHAUSTED);
        assertThat(exhausted.cosine()).isNull();
        verify(worker, times(3)).embed(anyString(), eq(QUERY), eq(identity), any());
        verify(cache, times(3)).put(anyString(), any());

        clearInvocations(cache);
        var preview = compare(service, service.startRun(true), OFFER, candidate(2), 101);
        assertThat(preview.candidate().hash()).isNotEqualTo(first.candidate().hash());
        verify(cache, never()).put(anyString(), any());
    }

    @Test
    void cacheHitsConsumeNoAttemptsAndDifferentPurposeOrIdentityCannotCompare() {
        when(cache.get(any(), anyString(), eq(QUERY))).thenReturn(Optional.of(vector(identity, QUERY)));
        var service = service(true, 0, 90);
        assertThat(compare(service, service.startRun(false), OFFER, CANDIDATE, 101).status()).isEqualTo(AVAILABLE);
        verify(worker, never()).embed(anyString(), any(), any(), any());
        var first = vector(identity, QUERY);
        assertThatThrownBy(() -> first.cosine(vector(identity('b'), QUERY))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> first.cosine(vector(identity, Embedding.Purpose.PASSAGE))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void failureCooldownSharedWithPreviewAndHealthDoesNotRetryUntilElapsed() {
        var service = service(true, 8, 90);
        when(worker.embed(anyString(), any(), any(), any()))
                .thenThrow(new SemanticWorkerClient.Failure(TIMEOUT)).thenReturn(vector(identity, QUERY));
        assertThat(compare(service, service.startRun(false), OFFER, CANDIDATE, 101).status()).isEqualTo(TIMEOUT);
        assertThat(compare(service, service.startRun(true), OFFER, CANDIDATE, 101).status()).isEqualTo(COOLDOWN);
        assertThat(service.health().state()).isEqualTo(COOLDOWN);
        verify(worker, times(1)).ready(any());
        verify(worker, times(1)).embed(anyString(), any(), any(), any());
        nanos.addAndGet(Duration.ofMinutes(5).toNanos());
        assertThat(compare(service, service.startRun(false), OFFER, CANDIDATE, 101).status()).isEqualTo(AVAILABLE);
    }

    @Test
    void limitedCycleTimeAndLeaseDoNotAdmitInference() {
        var service = service(true, 8, 90);
        var run = service.startRun(false);
        var batch = batch(OFFER, AssessmentBatch.Status.RECOMMENDATION, MatchingBand.INSTANT, 1);
        assertThat(service.evaluate(OFFER, 101, batch, CANDIDATE, run, NOW.plusSeconds(2)).status()).isEqualTo(LEASE_LIMIT);
        nanos.set(Duration.ofSeconds(91).toNanos());
        assertThat(compare(service, run, OFFER, CANDIDATE, 101).status()).isEqualTo(BUDGET_EXHAUSTED);
        verify(worker, never()).ready(any());
    }

    @Test
    void concurrentManualPreviewGetsBusyWithoutQueuing() throws Exception {
        var service = service(true, 8, 90);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(worker.ready(any())).thenAnswer(call -> {
            entered.countDown();
            assertThat(release.await(3, TimeUnit.SECONDS)).isTrue();
            return identity;
        });
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(() -> compare(service, service.startRun(false), OFFER, CANDIDATE, 101));
            try {
                assertThat(entered.await(3, TimeUnit.SECONDS)).isTrue();
                assertThat(compare(service, service.startRun(true), OFFER, CANDIDATE, 101).status()).isEqualTo(BUSY);
            } finally {
                release.countDown();
            }
            assertThat(first.get().status()).isEqualTo(AVAILABLE);
        }
    }

    @Test
    void preservesScoresAndQualificationWithHighDiagnostic() {
        var service = service(true, 8, 90);
        var deterministic = batch(OFFER, AssessmentBatch.Status.RECOMMENDATION, MatchingBand.INSTANT, 1);
        var enriched = new AssessmentEngine().enrich(OFFER, deterministic, (offer, batch) ->
                service.evaluate(offer, 101, batch, CANDIDATE, service.startRun(false), null));
        assertThat(enriched.semantic().cosine()).isEqualTo(1);
        assertThat(enriched.assessments()).isEqualTo(deterministic.assessments());
        assertThat(enriched.primary()).isEqualTo(deterministic.primary());
        assertThat(enriched.primary().restrictions()).isEqualTo(deterministic.primary().restrictions());
        assertThat(enriched.status()).isEqualTo(deterministic.status());
    }

    @Test
    void inputUsesApprovedProfessionalFactsAndOfferSectionsWithoutLinks() {
        var job = new CandidateFact.Employment("Synthetic Organisation", "Programista aplikacji", CandidateFact.Collaboration.EMPLOYMENT,
                null, null, false, List.of("Rozwój usług"), List.of("Java"));
        var rejected = new CandidateFact.Skill("Marketing", List.of(), CandidateFact.SkillCategory.LANGUAGE,
                CandidateFact.Context.COMMERCIAL, null, null);
        var candidate = new CandidateStore.Version(3, 1, 1, NOW, List.of(
                new CandidateReview.Entry(job, List.of(new CandidateReview.Evidence(CandidateReview.Origin.OWNER, null)), CandidateReview.Decision.ACCEPTED),
                new CandidateReview.Entry(rejected, List.of(new CandidateReview.Evidence(CandidateReview.Origin.OWNER, null)), CandidateReview.Decision.REJECTED)));
        var texts = SemanticText.candidate(candidate).stream().map(SemanticText::input).toList();
        assertThat(String.join(" ", texts)).contains("Programista aplikacji", "Rozwój usług", "java")
                .doesNotContain("Synthetic Organisation", "Marketing");
        var offer = OFFER.withRawDescription("Zakres obowiązków:\nObsługa zamówień.\nhttps://example.test/\nBenefits:\nKarnet sportowy")
                .withTechStack(List.of("Java"));
        assertThat(SemanticText.offer(offer, OfferRequirements.extract(offer)).input())
                .contains("Obsługa zamówień", "Java").doesNotContain("https://", "Karnet");
    }

    private SemanticService service(boolean enabled, int attempts, int seconds) {
        return new SemanticService(worker, cache, CLOCK, enabled, EmbeddingIdentity.MODEL, EmbeddingIdentity.REPRESENTATION,
                attempts, seconds, nanos::get);
    }

    private static SemanticDiagnostic compare(SemanticService service, SemanticService.Run run, JobOfferRecord offer,
                                               CandidateStore.Version candidate, long revision) {
        return service.evaluate(offer, revision, batch(offer, AssessmentBatch.Status.RECOMMENDATION, MatchingBand.INSTANT,
                candidate.version()), candidate, run, NOW.plusSeconds(600));
    }

    private static AssessmentBatch batch(JobOfferRecord offer, AssessmentBatch.Status status, MatchingBand band, int candidate) {
        var profile = SearchProfile.Key.JAVA_BACKEND;
        var assessment = new AssessmentBatch.Assessment(profile, UUID.randomUUID(), 1, Preferences.Priority.HIGH,
                Eligibility.Outcome.ELIGIBLE, List.of(), null, 65.0, null, 62.0, band,
                new AssessmentBatch.Restrictions(false, false, false, List.of()), List.of());
        return new AssessmentBatch(1, 1L, candidate, 1L, NOW, AssessmentEngine.VERSION, MatchingVocabulary.VERSION, status,
                OfferRequirements.extract(offer), List.of(assessment), profile, List.of(), false);
    }

    private static CandidateStore.Version candidate(int version) {
        var fact = new CandidateFact.Skill("Java", List.of(), CandidateFact.SkillCategory.LANGUAGE,
                CandidateFact.Context.COMMERCIAL, null, null);
        return new CandidateStore.Version(version, 1, 1, NOW,
                List.of(new CandidateReview.Entry(fact, List.of(new CandidateReview.Evidence(CandidateReview.Origin.OWNER, null)), CandidateReview.Decision.ACCEPTED)));
    }

    static EmbeddingIdentity identity(char tokenizer) {
        return new EmbeddingIdentity(EmbeddingIdentity.MODEL, EmbeddingIdentity.REPRESENTATION,
                "intfloat/multilingual-e5-small", "Xenova/multilingual-e5-small",
                "761b726dd34fb83930e26aab4e9ac3899aa1fa78",
                "f80102d3f2a1229f387d3c81909990d8945513e347b0eab049f7de3c6f98c193",
                "ONNX_INT8", 384, "attention-mask-mean-l2", 128, "nfc-whitespace-v1",
                "a".repeat(64), String.valueOf(tokenizer).repeat(64));
    }

    static Embedding vector(EmbeddingIdentity identity, Embedding.Purpose purpose) {
        var data = new float[identity.dimensions()];
        data[0] = 1;
        return new Embedding(identity, purpose, 9, false, data);
    }
}
