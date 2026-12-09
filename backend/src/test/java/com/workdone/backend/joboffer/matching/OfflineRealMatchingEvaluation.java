package com.workdone.backend.joboffer.matching;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.model.Opportunity;
import com.workdone.backend.configuration.SearchProfile;
import com.workdone.backend.joboffer.analysis.MatchingBand;
import com.workdone.backend.joboffer.eligibility.Eligibility;
import com.workdone.backend.joboffer.eligibility.OfferText;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import static com.workdone.backend.joboffer.matching.OfflineMatchingCorpus.*;
import static com.workdone.backend.joboffer.matching.OfflineMatchingEvaluation.*;
import static com.workdone.backend.joboffer.matching.OfflineOpportunityDiagnostics.*;
import static com.workdone.backend.joboffer.matching.OfflineRealInputs.*;

public final class OfflineRealMatchingEvaluation {
    enum RetrievalEvidence { PROVIDER_OBSERVED_KNOWN_QUERY, PROVIDER_OBSERVED_UNKNOWN_QUERY,
        LEGACY_STORED_UNKNOWN_RETRIEVAL, STORED_MANUAL, INDEPENDENT }
    enum TextLimit { DESCRIPTION_LENGTH, LINE_COUNT, LINE_LENGTH }

    record Report(String schema, String evaluatedAt, String algorithm, String vocabulary, String exchangeRates,
                  Selection selection, ActiveConfiguration activeConfiguration, int configurationRevision,
                  int candidateVersion, Long candidateActivationVersion, Map<String, Integer> profileRevisions,
                  String assessment, String judgments, Subset subset, int samples, int reportable,
                  Retrieval retrieval, AssessmentMetrics assessmentMetrics, Coverage evidenceCoverage, Fraction manualReview,
                  List<Ranking> ranking, List<CategoryBudget> categoryComparisons, List<Losses> missedRelevant,
                  List<Row> rows) {}
    record Retrieval(String planning, String simulatedCompatibility, String providerRecall,
                     Map<RetrievalEvidence, Fraction> evidenceShare, Map<RetrievalEvidence, Long> relevantByEvidence) {}
    record Losses(Integer k, Fraction missed, Map<Omission, Long> byAssessmentStage,
                  List<String> missedIds) {}
    record CategoryBudget(Integer k, CategoryComparison comparison) {}
    record Row(String id, Language language, Stratum stratum, Completeness completeness, Opportunity.Type reportedType,
               Subset subset, Labels manualLabels, RetrievalEvidence retrievalEvidence, List<String> historicalQueryRefs,
               AssessmentBatch.Status assessmentStatus, List<MatchingVocabulary.Role> recognizedRoles,
               MandatoryRequirements mandatoryRequirements, SearchProfile.Key primaryProfile, List<Profile> applicableProfiles,
               Eligibility.Outcome primaryEligibility, Set<ReviewReason> reviewReasons, Set<TextLimit> textLimits,
               boolean reportable, Integer globalRank) {}
    record Profile(SearchProfile.Key profile, Eligibility.Outcome eligibility, List<AssessmentBatch.Rule> eligibilityFindings,
                   QualificationSummary qualification, Double matchingScore, Double priorityScore, MatchingBand band,
                   AssessmentBatch.Restrictions routing) {}
    record QualificationSummary(boolean mandatoryUncertainty, boolean confirmedIncompatibility, double evidenceCoverage,
                                List<Finding> findings) {}
    record Finding(String requirement, String reason, Qualification.State state, boolean mandatory, int supportingEntries) {}

    public static void main(String[] args) {
        ((LoggerContext) LoggerFactory.getILoggerFactory()).getLogger(Logger.ROOT_LOGGER_NAME).setLevel(Level.OFF);
        var checkout = Path.of("..");
        Report report;
        Path destination;
        String failure = "REAL_MATCHING_CONTEXT_REJECTED";
        try {
            var contextFile = OfflineRealInputs.context(path("WORKDONE_MATCHING_CONTEXT"), checkout);
            var context = contextFile.assessmentContext();
            failure = "REAL_MATCHING_OBSERVATIONS_REJECTED";
            var observations = observations(path("WORKDONE_MATCHING_REAL_OBSERVATIONS"), checkout, context.evaluatedAt());
            failure = "REAL_MATCHING_OPTIONS_REJECTED";
            var subset = Subset.valueOf(System.getenv().getOrDefault("WORKDONE_MATCHING_SUBSET", "ALL"));
            destination = externalOutput(path("WORKDONE_MATCHING_REAL_REPORT"), checkout);
            failure = "REAL_MATCHING_EVALUATION_FAILED";
            report = evaluate(contextFile, context, observations, subset);
        } catch (IOException | RuntimeException e) {
            System.err.println(failure);
            System.exit(2);
            return;
        }
        try {
            Files.write(destination, JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(report), StandardOpenOption.CREATE_NEW);
        } catch (IOException | RuntimeException e) {
            System.err.println("REAL_MATCHING_REPORT_WRITE_FAILED");
            System.exit(1);
        }
    }

    private static Path path(String variable) {
        return Path.of(Objects.requireNonNull(System.getenv(variable)));
    }

    static Report evaluate(ContextFile input, AssessmentEngine.Context context, List<Observation> observations, Subset subset) {
        var assignments = split(observations);
        var selected = observations.stream().filter(e -> subset == Subset.ALL || subset == assignments.get(e.id()))
                .sorted(Comparator.comparing(Observation::id)).toList();
        var engine = new AssessmentEngine();
        var results = selected.stream().map(entry -> {
            var offer = entry.offer().toOffer(entry.id());
            var batch = engine.evaluate(offer, context);
            boolean freelance = offer.opportunityType().freelance() || entry.stratum() == Stratum.FREELANCE;
            var subject = new SampleItem(entry.id(), entry.language(), freelance ? Kind.FREELANCE_PROJECT : Kind.EMPLOYMENT,
                    freelance ? Role.FREELANCE : entry.stratum() == Stratum.JAVA_BACKEND_FULL_STACK ? Role.JAVA : Role.ALTERNATIVE,
                    entry.completeness(), entry.labels(), null);
            return new Result(subject, Planning.NOT_MEASURED, structured(batch), batch);
        }).toList();
        var relevant = results.stream().filter(r -> r.entry().labels().relevant()).toList();
        var ranked = ranked(results);
        var ranks = positions(ranked.stream().map(r -> r.entry().id()).toList());
        var comparisons = List.of(new CategoryBudget(K, compareCategories(results, relevant, ranked, K)),
                new CategoryBudget(10, compareCategories(results, relevant, ranked, 10)),
                new CategoryBudget(null, compareCategories(results, relevant, ranked, ranked.size())));
        var ranking = rankings(ranked, relevant);
        var losses = ranking.stream().map(budget -> {
            var shown = positions(budget.presentation().ids());
            var missed = relevant.stream().map(r -> r.entry().id()).filter(id -> !shown.containsKey(id)).toList();
            var byStage = missedByStage(relevant, shown);
            byStage.remove(Omission.PLANNING);
            return new Losses(budget.k(), Fraction.of(missed.size(), relevant.size()), byStage, missed);
        }).toList();
        var byId = selected.stream().collect(Collectors.toMap(Observation::id, e -> e));
        var rows = results.stream().map(r -> row(r, byId.get(r.entry().id()), assignments.get(r.entry().id()),
                ranks.get(r.entry().id()))).toList();
        var coverage = results.stream().map(r -> r.prediction().coverage()).filter(Objects::nonNull).toList();
        double covered = coverage.stream().mapToDouble(Double::doubleValue).sum();
        var profileRevisions = input.profiles().stream().collect(Collectors.toMap(p -> p.key().name(), SearchProfile.Revision::revision));
        return new Report("real-opportunity-evaluation-v1", context.evaluatedAt().toString(), AssessmentEngine.VERSION,
                MatchingVocabulary.VERSION, "NONE", input.selection(), input.activeConfiguration(), context.configurationRevision(),
                context.candidate().version(), context.candidateActivation(), profileRevisions, "OFFLINE_ALL_SUPPLIED_TO_SUBSET",
                "MANUALLY_JUDGED", subset, results.size(), ranked.size(), retrieval(selected), assessmentMetrics(results, relevant),
                new Coverage(covered, coverage.size(), coverage.isEmpty() ? null : covered / coverage.size()),
                Fraction.of(count(results, r -> r.entry().labels().needsReview()), results.size()),
                ranking, comparisons, losses, rows);
    }

    private static Retrieval retrieval(List<Observation> entries) {
        var shares = new EnumMap<RetrievalEvidence, Fraction>(RetrievalEvidence.class);
        var positives = new EnumMap<RetrievalEvidence, Long>(RetrievalEvidence.class);
        for (var evidence : RetrievalEvidence.values()) {
            var group = entries.stream().filter(e -> evidence(e) == evidence).toList();
            shares.put(evidence, Fraction.of(group.size(), entries.size()));
            positives.put(evidence, group.stream().filter(e -> e.labels().relevant()).count());
        }
        return new Retrieval("UNMEASURED", "UNMEASURED", "UNMEASURED", shares, positives);
    }

    private static RetrievalEvidence evidence(Observation entry) {
        if (entry.acquisition() == Acquisition.INDEPENDENT) return RetrievalEvidence.INDEPENDENT;
        return switch (entry.offer().provenance()) {
            case PROVIDER -> entry.historicalQueryRefs() == null ? RetrievalEvidence.PROVIDER_OBSERVED_UNKNOWN_QUERY
                    : RetrievalEvidence.PROVIDER_OBSERVED_KNOWN_QUERY;
            case LEGACY_IMPORT -> RetrievalEvidence.LEGACY_STORED_UNKNOWN_RETRIEVAL;
            case MANUAL -> RetrievalEvidence.STORED_MANUAL;
        };
    }

    private static Row row(Result result, Observation observation, Subset subset, Integer rank) {
        var batch = result.assessment();
        var mandatory = mandatoryRequirements(batch);
        var ids = mandatory.ids();
        var reviews = result.prediction().eligibility() == Eligibility.Outcome.REVIEW_REQUIRED
                ? reviewReasons(observation.completeness(), batch.primary(), ids) : Set.<ReviewReason>of();
        var profiles = batch.assessments().stream().map(a -> {
            var qualification = a.qualification();
            var summary = qualification == null ? null : new QualificationSummary(qualification.mandatoryUncertainty(),
                    qualification.confirmedIncompatibility(), qualification.coverage(), qualification.findings().stream()
                    .map(f -> new Finding(f.requirement(), f.reason(), f.state(), ids.contains(f.requirement()),
                            f.candidateEntries().size())).toList());
            return new Profile(a.profile(), a.eligibility(), a.findings(), summary, a.matchingScore(),
                    a.priorityScore(), a.band(), a.restrictions());
        }).toList();
        var metadata = observation.offer().sourceMetadata();
        var reportedType = metadata == null || metadata.opportunity() == null
                ? Opportunity.Type.UNKNOWN : metadata.opportunity().typeOrUnknown();
        return new Row(observation.id(), observation.language(), observation.stratum(), observation.completeness(),
                reportedType, subset, observation.labels(), evidence(observation),
                observation.historicalQueryRefs() == null ? null : observation.historicalQueryRefs().stream().sorted().toList(),
                batch.status(), batch.requirements().roles(), mandatory, batch.primaryProfile(), profiles,
                result.prediction().eligibility(), reviews, textLimits(observation.offer().description()), result.reportable(), rank);
    }

    private static Set<TextLimit> textLimits(String description) {
        if (description == null) return Set.of();
        var limits = EnumSet.noneOf(TextLimit.class);
        if (description.length() > 24_000) limits.add(TextLimit.DESCRIPTION_LENGTH);
        var lines = OfferText.text(description).split("\\R|;");
        if (lines.length > 180) limits.add(TextLimit.LINE_COUNT);
        for (String line : lines) if (line.length() > 800) limits.add(TextLimit.LINE_LENGTH);
        return limits;
    }
}
