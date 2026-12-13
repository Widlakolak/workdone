package com.workdone.backend.joboffer.orchestration;

import com.workdone.backend.common.util.ProviderRunMetrics;
import com.workdone.backend.common.util.ProviderRunMetrics.ProviderSummary;
import com.workdone.backend.configuration.SearchProfile;
import com.workdone.backend.configuration.SettingsSnapshot.MatchingMode;
import com.workdone.backend.joboffer.analysis.AiExecutionPolicy.ScanType;
import com.workdone.backend.joboffer.analysis.MatchingBand;
import com.workdone.backend.joboffer.analysis.OfferScoringResult;
import com.workdone.backend.joboffer.eligibility.Eligibility;
import com.workdone.backend.joboffer.matching.AssessmentBatch;

import java.time.Instant;
import java.util.EnumMap;
import java.util.Map;
import java.util.TreeMap;

import static com.workdone.backend.common.util.ProviderRunMetrics.Counter.RECEIVED_OFFERS;

public class IngestionMetrics {
    private final Instant startedAt = Instant.now();
    private final Map<SearchProfile.Key, ProfileMetrics> profiles = new EnumMap<>(SearchProfile.Key.class);
    private final Map<MatchingBand, Integer> storedBands = new EnumMap<>(MatchingBand.class);
    final ProviderRunMetrics providers = new ProviderRunMetrics();
    int returnedOffers;
    int duplicates;
    int created;
    int changed;
    int resumed;
    int identityConflicts;
    int invalidObservations;
    int mustHaveFiltered;
    int processed;
    int writeFailures;
    private final ScanType scanType;
    private final Map<String, Integer> aiSkipReasons = new TreeMap<>();
    private final Map<String, Integer> aiErrorReasons = new TreeMap<>();
    private int aiCached;
    int aiAttempts;
    int aiSuccesses;
    int aiFailures;
    int localOnly;
    int aiSkips;
    int instantFound;
    Integer candidateProfileVersion;
    boolean waitingForCandidateApproval;
    MatchingMode matchingMode = MatchingMode.LEGACY;
    Integer configurationRevision;
    int configuredProfiles;
    boolean waitingForStructuredConfiguration;
    int evaluatedProfiles;
    int evaluatedOffers;
    int profileExclusions;
    int allExcluded;
    int noApplicableProfile;
    int reviewRequired;
    int emergency;
    int missingEvidence;
    int notificationRestrictions;
    int assessmentWriteFailures;
    int staleEvaluations;
    int legacyFallbacks;
    final Map<String, Integer> matchingDistribution = new TreeMap<>();
    final Map<String, Integer> priorityDistribution = new TreeMap<>();
    final Map<String, Integer> bands = new TreeMap<>();

    IngestionMetrics(boolean manual) {
        scanType = manual ? ScanType.MANUAL : ScanType.AUTOMATIC;
    }

    void analyzed(OfferScoringResult result) {
        switch (result.status()) {
            case LOCAL_ONLY -> localOnly++;
            case AI -> aiSuccesses++;
            case CACHE -> aiCached++;
            case SKIPPED -> {
                aiSkips++;
                aiSkipReasons.merge(result.reason().name(), 1, Integer::sum);
            }
            case FAILED -> analysisFailed(result.reason().name());
        }
    }

    void analysisFailed(String reason) {
        aiFailures++;
        aiErrorReasons.merge(reason, 1, Integer::sum);
    }

    void evaluated(AssessmentBatch batch) {
        evaluatedOffers++;
        if (batch.status() == AssessmentBatch.Status.NO_APPLICABLE_PROFILE) noApplicableProfile++;
        if (batch.status() == AssessmentBatch.Status.EXCLUDED) allExcluded++;
        for (var assessment : batch.assessments()) {
            evaluatedProfiles++;
            profiles.computeIfAbsent(assessment.profile(), key -> new ProfileMetrics()).add(assessment);
            if (assessment.eligibility() == Eligibility.Outcome.EXCLUDED) profileExclusions++;
            if (assessment.eligibility() == Eligibility.Outcome.REVIEW_REQUIRED) reviewRequired++;
            if (assessment.eligibility() == Eligibility.Outcome.EMERGENCY_ONLY) emergency++;
            if (assessment.qualification() != null && (assessment.qualification().mandatoryUncertainty()
                    || assessment.qualification().coverage() < 70)) missingEvidence++;
            if (!assessment.restrictions().instant()) notificationRestrictions++;
            if (assessment.band() != null) {
                bands.merge(assessment.band().name(), 1, Integer::sum);
                matchingDistribution.merge(range(assessment.matchingScore()), 1, Integer::sum);
                priorityDistribution.merge(range(assessment.priorityScore()), 1, Integer::sum);
            }
        }
    }

    void matched(MatchingBand band, ProviderRunMetrics.Row row) {
        storedBands.merge(band, 1, Integer::sum);
        row.matched(band);
    }

    private static final class ProfileMetrics {
        private final Map<Eligibility.Outcome, Integer> eligibility = new EnumMap<>(Eligibility.Outcome.class);
        private final Map<MatchingBand, Integer> bands = new EnumMap<>(MatchingBand.class);
        private int evaluated;

        void add(AssessmentBatch.Assessment assessment) {
            evaluated++;
            eligibility.merge(assessment.eligibility(), 1, Integer::sum);
            if (assessment.band() != null) bands.merge(assessment.band(), 1, Integer::sum);
        }

        ProfileReport snapshot() {
            return new ProfileReport(evaluated, Map.copyOf(eligibility), Map.copyOf(bands));
        }
    }

    private static String range(double score) {
        return score < 25 ? "0–24" : score < 50 ? "25–49" : score < 75 ? "50–74" : "75–100";
    }

    Report report(boolean completed) {
        var providerReports = providers.snapshot();
        long received = providerReports.values().stream()
                .mapToLong(report -> report.total().counts().get(RECEIVED_OFFERS)).sum();
        var profileReports = new EnumMap<SearchProfile.Key, ProfileReport>(SearchProfile.Key.class);
        profiles.forEach((key, metrics) -> profileReports.put(key, metrics.snapshot()));
        return new Report(Instant.now(), completed, received, returnedOffers, duplicates, mustHaveFiltered,
                processed, writeFailures, aiAttempts, aiSuccesses, aiFailures, aiSkips, localOnly,
                instantFound, providerReports, created, changed, resumed, identityConflicts, invalidObservations,
                candidateProfileVersion, waitingForCandidateApproval, matchingMode, configurationRevision,
                new StructuredReport(configuredProfiles, waitingForStructuredConfiguration, evaluatedProfiles, evaluatedOffers,
                        profileExclusions, allExcluded, noApplicableProfile, reviewRequired, emergency, missingEvidence,
                        notificationRestrictions, assessmentWriteFailures, staleEvaluations, legacyFallbacks,
                        Map.copyOf(matchingDistribution), Map.copyOf(priorityDistribution), Map.copyOf(bands), Map.copyOf(profileReports)),
                scanType, aiCached, Map.copyOf(aiSkipReasons), Map.copyOf(aiErrorReasons), startedAt, Map.copyOf(storedBands));
    }

    public record ProfileReport(int evaluated, Map<Eligibility.Outcome, Integer> eligibility,
                                Map<MatchingBand, Integer> bands) {}

    public record StructuredReport(int configuredProfiles, boolean waitingForConfiguration, int evaluatedProfiles, int evaluatedOffers,
                                   int profileExclusions, int allExcluded, int noApplicableProfile, int reviewRequired,
                                   int emergency, int missingEvidence, int notificationRestrictions, int assessmentWriteFailures,
                                   int staleEvaluations, int legacyFallbacks, Map<String, Integer> matchingDistribution,
                                   Map<String, Integer> priorityDistribution, Map<String, Integer> bands,
                                   Map<SearchProfile.Key, ProfileReport> profiles) {}

    public record Report(Instant finishedAt, boolean completed, long receivedOffers, int returnedOffers,
                         int duplicates, int mustHaveFiltered, int processed, int writeFailures,
                         int aiAttempts, int aiSuccesses, int aiFailures, int aiSkips, int localOnly,
                         int instantFound, Map<String, ProviderSummary> providers, int created, int changed,
                         int resumed, int identityConflicts, int invalidObservations,
                         Integer candidateProfileVersion, boolean waitingForCandidateApproval, MatchingMode matchingMode,
                         Integer configurationRevision, StructuredReport assessments,
                         ScanType scanType, int aiCached, Map<String, Integer> aiSkipReasons,
                         Map<String, Integer> aiErrorReasons, Instant startedAt, Map<MatchingBand, Integer> storedBands) {
        String totals() {
            return ("Odebrane=%d, zwrócone=%d, nowe=%d, zmienione=%d, duplikaty=%d, wznowione=%d, konflikty=%d, niepoprawne=%d, Must-Have=%d, przetworzone=%d, błędy zapisu=%d, "
                    + "AI=%s/%d prób/%d ocen/%d z cache/%d niepowodzeń/%d pominięć, lokalnie=%d, INSTANT=%d")
                    .formatted(receivedOffers, returnedOffers, created, changed, duplicates, resumed, identityConflicts, invalidObservations,
                            mustHaveFiltered, processed, writeFailures,
                            scanType, aiAttempts, aiSuccesses, aiCached, aiFailures, aiSkips, localOnly, instantFound);
        }
    }
}
