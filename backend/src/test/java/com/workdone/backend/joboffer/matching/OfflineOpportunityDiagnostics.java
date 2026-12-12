package com.workdone.backend.joboffer.matching;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.workdone.backend.configuration.Preferences;
import com.workdone.backend.configuration.SearchProfile;
import com.workdone.backend.joboffer.analysis.MatchingBand;
import com.workdone.backend.joboffer.eligibility.Eligibility;
import com.workdone.backend.joboffer.eligibility.RequirementEvidence.ExperienceKind;
import com.workdone.backend.joboffer.ingestion.SearchContext;
import com.workdone.backend.joboffer.ingestion.SearchPlanner;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.workdone.backend.joboffer.eligibility.Eligibility.Outcome.EXCLUDED;
import static com.workdone.backend.joboffer.eligibility.Eligibility.Outcome.REVIEW_REQUIRED;
import static com.workdone.backend.joboffer.eligibility.RequirementEvidence.Strength.REQUIRED;
import static com.workdone.backend.joboffer.matching.OfflineMatchingCorpus.*;
import static com.workdone.backend.joboffer.matching.OfflineMatchingEvaluation.*;

final class OfflineOpportunityDiagnostics {
    static final String SCHEMA = "opportunity-coverage-v1";

    enum Category { PREFERRED_EMPLOYMENT, ALTERNATIVE_EMPLOYMENT, FREELANCE, REVIEW_REQUIRED }
    enum AssessmentPath { SIMULATED_PIPELINE, CONTROL_ONLY }
    enum ReviewReason {
        GEOGRAPHICAL_UNCERTAINTY, COMPENSATION_UNCERTAINTY, MISSING_CANDIDATE_EVIDENCE,
        UNRESOLVED_MANDATORY_REQUIREMENTS, INCOMPLETE_DESCRIPTION, AMBIGUOUS_ELIGIBILITY
    }

    record Report(String schema, String corpus, String context, String evaluatedAt,
                  int configurationRevision, int candidateVersion, Map<String, Integer> profileRevisions,
                  String exchangeRates, Scope scope, List<PlanProfile> activeProfiles, List<PlanQuery> plan,
                  Analysis diagnostics) {}
    record Scope(String planning, String providerRetrieval, String normalization,
                 String persistence, String notificationDelivery) {}
    record Analysis(StageMetrics stages, Map<Omission, Long> missedRelevantAtTopFive, List<Ranking> ranking,
                    CategoryComparison categoryComparison, List<Trace> traces, OfflinePresentation.Comparison presentation) {}
    record StageMetrics(Fraction planningCoverage, Fraction relevantPlanningCoverage, Fraction simulatedRetrievalRecall,
                        Fraction simulatedRetrievalRecallAmongPlannedRelevant, Fraction applicableProfileCoverage,
                        Fraction assessmentCoverage, Fraction incorrectHardExclusions, Fraction incorrectHardInclusions,
                        Fraction routingRecall, Fraction systemReview, Fraction noApplicableProfile) {}
    record Presentation(List<String> ids, Fraction recall, Fraction recallAmongRoutedRelevant, Fraction adjudicatedPrecision,
                        Fraction confirmedRelevantShare, Fraction unresolvedShare,
                        Fraction lowerPrecisionBound, Fraction upperPrecisionBound) {}
    record Ranking(Integer k, Long additionalRelevantSincePrevious, Presentation presentation) {}
    record CategoryVisibility(long samples, long reportable, long returned, Fraction relevantRecall) {}
    record CategoryComparison(int budget, CategoryPresentation global, CategoryPresentation categoryAware) {}
    record CategoryPresentation(Presentation presentation, Map<Category, CategoryVisibility> visibility) {}
    record AssessmentMetrics(Fraction applicableProfileCoverage, Fraction assessmentCoverage,
                             Fraction incorrectHardExclusions, Fraction incorrectHardInclusions,
                             Fraction routingRecall, Fraction systemReview, Fraction noApplicableProfile) {}

    record Trace(String id, Kind kind, Role role, Completeness completeness, Labels labels,
                 List<Category> categories, Planning planning, List<Query> fixtureQueryHits,
                 boolean simulatedRetrieved, AssessmentPath assessmentPath, AssessmentBatch.Status assessmentStatus,
                 List<MatchingVocabulary.Role> recognizedRoles, MandatoryRequirements mandatoryRequirements,
                 SearchProfile.Key primaryProfile, List<ProfileTrace> applicableProfiles,
                 boolean reportable, Integer preTruncationRank, boolean inTopFive, Omission firstOmission,
                 Set<ReviewReason> reviewReasons) {}
    record MandatoryRequirements(List<OfferRequirements.Skill> skills, List<OfferRequirements.Experience> experience,
                                 List<OfferRequirements.Degree> degrees, List<OfferRequirements.Language> languages,
                                 List<String> ambiguous,
                                 @JsonInclude(JsonInclude.Include.NON_EMPTY) Map<String, ExperienceKind> transfers) {
        Set<String> ids() {
            return Stream.of(skills.stream().map(OfferRequirements.Skill::id),
                            experience.stream().map(OfferRequirements.Experience::id),
                            degrees.stream().map(OfferRequirements.Degree::id),
                            languages.stream().map(OfferRequirements.Language::id),
                            transfers.keySet().stream().map(tag -> "transfer-" + tag))
                    .flatMap(stream -> stream).collect(Collectors.toSet());
        }
    }
    record QualificationTrace(boolean mandatoryUncertainty, boolean confirmedIncompatibility, double evidenceCoverage,
                              List<Qualification.Finding> mandatoryFindings) {}
    record ProfileTrace(SearchProfile.Key profile, Eligibility.Outcome eligibility, List<AssessmentBatch.Rule> eligibilityFindings,
                        QualificationTrace qualification, Double matchingScore, Double priorityScore, MatchingBand band,
                        AssessmentBatch.Restrictions restrictions) {}
    record PlanProfile(SearchProfile.Key key, List<String> keywords, SearchContext.Target target,
                       List<Preferences.Route> notificationRoutes) {}
    record PlanQuery(List<String> keywords, String market, boolean remoteOnly, SearchContext.Target target, boolean selected) {}

    static Report report(StructuredRun run, OfflineMatchingEvaluation.Report baseline) {
        var profiles = OfflineMatchingScenario.STRUCTURED.profiles().stream()
                .filter(profile -> profile.settings().enabled()).map(profile -> {
                    var key = profile.revision().key();
                    var settings = profile.settings();
                    var operations = settings.preferences().operations();
                    return new PlanProfile(key, settings.criteria().keywords(), SearchPlanner.target(key, settings),
                            operations == null ? null : operations.notificationRoutes());
                }).toList();
        var plan = run.plan().criteria().stream().map(query -> new PlanQuery(query.keywords(), query.location(),
                query.remoteOnly(), query.target(), run.plan().selected().contains(query))).toList();
        return new Report(SCHEMA, "quality-v1.json", baseline.context(), baseline.evaluatedAt(),
                baseline.configurationRevision(), baseline.candidateVersion(), baseline.profileRevisions(), baseline.exchangeRates(),
                new Scope("SEARCH_PLANNER_ON_SYNTHETIC_CONFIGURATION", "SIMULATED_FIXTURE_HITS_ON_SELECTED_QUERIES",
                        "UNMEASURED", "UNMEASURED", "UNMEASURED"), profiles, plan, analyze(run.results()));
    }

    static Analysis analyze(List<Result> results) {
        var relevant = results.stream().filter(r -> r.entry().labels().relevant()).toList();
        var ranked = ranked(results);
        var topFive = ranked.stream().limit(K).toList();
        var positions = positions(ids(ranked));
        var topFivePositions = positions(ids(topFive));
        var missed = missedByStage(relevant, topFivePositions);
        var comparison = compareCategories(results, relevant, ranked, K);
        var traces = results.stream().map(r -> trace(r, positions.get(r.entry().id()), topFivePositions)).toList();
        return new Analysis(stageMetrics(results, relevant), missed, rankings(ranked, relevant), comparison, traces, OfflinePresentation.compare(results));
    }

    private static StageMetrics stageMetrics(List<Result> results, List<Result> relevant) {
        var arrived = results.stream().filter(Result::arrived).toList();
        long retrievedRelevant = count(relevant, Result::arrived);
        var assessment = assessmentMetrics(arrived, relevant);
        // Fixture query matches determine plan coverage and simulated returns together.
        return new StageMetrics(Fraction.of(arrived.size(), results.size()), Fraction.of(retrievedRelevant, relevant.size()),
                Fraction.of(retrievedRelevant, relevant.size()), Fraction.of(retrievedRelevant, retrievedRelevant),
                assessment.applicableProfileCoverage(), assessment.assessmentCoverage(), assessment.incorrectHardExclusions(),
                assessment.incorrectHardInclusions(), assessment.routingRecall(), assessment.systemReview(), assessment.noApplicableProfile());
    }

    static AssessmentMetrics assessmentMetrics(List<Result> pool, List<Result> relevant) {
        var withProfile = pool.stream().filter(r -> r.assessment().primary() != null).toList();
        var admittedToScoring = withProfile.stream().filter(r -> r.prediction().eligibility() != EXCLUDED).toList();
        var labelledEligible = withProfile.stream().filter(r -> r.entry().labels().eligibility() == EligibilityLabel.ELIGIBLE).toList();
        var labelledIneligible = withProfile.stream().filter(r -> r.entry().labels().eligibility() == EligibilityLabel.INELIGIBLE).toList();
        return new AssessmentMetrics(Fraction.of(withProfile.size(), pool.size()),
                Fraction.of(count(admittedToScoring, r -> r.prediction().computed()), admittedToScoring.size()),
                Fraction.of(count(labelledEligible, r -> r.prediction().eligibility() == EXCLUDED), labelledEligible.size()),
                Fraction.of(count(labelledIneligible, r -> r.prediction().eligibility() != EXCLUDED), labelledIneligible.size()),
                Fraction.of(count(relevant, Result::reportable), relevant.size()),
                Fraction.of(count(pool, OfflineOpportunityDiagnostics::requiresReview), pool.size()),
                Fraction.of(pool.size() - withProfile.size(), pool.size()));
    }

    static Map<Omission, Long> missedByStage(List<Result> relevant, Map<String, Integer> positions) {
        var missed = new EnumMap<Omission, Long>(Omission.class);
        for (var stage : Omission.values()) {
            missed.put(stage, count(relevant, r -> r.omission(positions) == stage));
        }
        return missed;
    }

    static CategoryComparison compareCategories(List<Result> results, List<Result> relevant, List<Result> ranked, int budget) {
        return new CategoryComparison(budget,
                categoryPresentation(results, relevant, ranked.stream().limit(budget).toList()),
                categoryPresentation(results, relevant, diversify(ranked, budget,
                        r -> requiresReview(r) ? Category.REVIEW_REQUIRED : opportunityCategory(r))));
    }

    static List<Ranking> rankings(List<Result> ranked, List<Result> relevant) {
        var rankings = new ArrayList<Ranking>();
        for (int limit : List.of(3, K, 10)) {
            var presentation = presentation(ranked.stream().limit(limit).toList(), relevant);
            Long gain = rankings.isEmpty() ? null
                    : presentation.recall().numerator() - rankings.getLast().presentation().recall().numerator();
            rankings.add(new Ranking(limit, gain, presentation));
        }
        var all = presentation(ranked, relevant);
        rankings.add(new Ranking(null, all.recall().numerator() - rankings.getLast().presentation().recall().numerator(), all));
        return List.copyOf(rankings);
    }

    static Presentation presentation(List<Result> shown, List<Result> relevant) {
        long positive = count(shown, r -> r.entry().labels().relevant());
        long judged = count(shown, r -> r.entry().labels().judged());
        long unresolved = shown.size() - judged;
        var confirmedShare = Fraction.of(positive, shown.size());
        long routedPositive = count(shown, r -> r.reportable() && r.entry().labels().relevant());
        return new Presentation(ids(shown), Fraction.of(positive, relevant.size()),
                Fraction.of(routedPositive, count(relevant, Result::reportable)), Fraction.of(positive, judged),
                confirmedShare, Fraction.of(unresolved, shown.size()), confirmedShare,
                Fraction.of(positive + unresolved, shown.size()));
    }

    static <T> List<Result> diversify(List<Result> ranked, int budget, Function<Result, T> category) {
        return diversify(ranked, budget, 0, category);
    }

    static <T> List<Result> diversify(List<Result> ranked, int budget, int protectedCount, Function<Result, T> category) {
        var covered = new HashSet<T>();
        var chosen = new HashSet<String>();
        for (var result : ranked) {
            if (chosen.size() == budget) break;
            var bucket = category.apply(result);
            boolean newCategory = bucket != null && covered.add(bucket);
            if (chosen.size() < protectedCount || newCategory) chosen.add(result.entry().id());
        }
        for (var result : ranked) {
            if (chosen.size() == budget) break;
            chosen.add(result.entry().id());
        }
        return ranked.stream().filter(r -> chosen.contains(r.entry().id())).toList();
    }

    private static CategoryPresentation categoryPresentation(List<Result> results, List<Result> relevant, List<Result> shown) {
        var visibility = new EnumMap<Category, CategoryVisibility>(Category.class);
        for (var category : Category.values()) {
            var members = results.stream().filter(r -> categories(r).contains(category)).toList();
            var shownMembers = shown.stream().filter(r -> categories(r).contains(category)).toList();
            visibility.put(category, new CategoryVisibility(members.size(), count(members, Result::reportable),
                    shownMembers.size(), Fraction.of(count(shownMembers, r -> r.entry().labels().relevant()),
                            count(members, r -> r.entry().labels().relevant()))));
        }
        return new CategoryPresentation(presentation(shown, relevant), visibility);
    }

    private static Category opportunityCategory(Result result) {
        if (result.entry().kind() == Kind.FREELANCE_PROJECT) return Category.FREELANCE;
        var profile = result.assessment().primaryProfile();
        boolean preferred = profile == null ? result.entry().role() == Role.JAVA
                : profile == SearchProfile.Key.JAVA_BACKEND || profile == SearchProfile.Key.FULL_STACK;
        return preferred ? Category.PREFERRED_EMPLOYMENT : Category.ALTERNATIVE_EMPLOYMENT;
    }

    private static boolean requiresReview(Result result) {
        return result.prediction().eligibility() == REVIEW_REQUIRED;
    }

    private static List<Category> categories(Result result) {
        var opportunity = opportunityCategory(result);
        return requiresReview(result) ? List.of(opportunity, Category.REVIEW_REQUIRED) : List.of(opportunity);
    }

    private static List<String> ids(List<Result> results) {
        return results.stream().map(r -> r.entry().id()).toList();
    }

    private static Trace trace(Result result, Integer position, Map<String, Integer> topFivePositions) {
        var entry = result.entry();
        var batch = result.assessment();
        var mandatory = mandatoryRequirements(batch);
        var mandatoryIds = mandatory.ids();
        var profiles = batch.assessments().stream().map(a -> profileTrace(a, mandatoryIds)).toList();
        return new Trace(entry.id(), entry.kind(), entry.role(), entry.completeness(), entry.labels(), categories(result),
                result.planning(), entry.fixtureQueryHits(), result.arrived(),
                result.arrived() ? AssessmentPath.SIMULATED_PIPELINE : AssessmentPath.CONTROL_ONLY,
                batch.status(), batch.requirements().roles(), mandatory, batch.primaryProfile(), profiles, result.reportable(),
                position, topFivePositions.containsKey(entry.id()), result.omission(topFivePositions),
                requiresReview(result) ? reviewReasons(entry.completeness(), batch.primary(), mandatoryIds) : Set.of());
    }

    static MandatoryRequirements mandatoryRequirements(AssessmentBatch batch) {
        var requirements = batch.requirements();
        return new MandatoryRequirements(
                requirements.skills().stream().filter(r -> r.strength() == REQUIRED).toList(),
                requirements.experience().stream().filter(r -> r.requirement().strength() == REQUIRED).toList(),
                requirements.degrees().stream().filter(r -> r.requirement().strength() == REQUIRED).toList(),
                requirements.languages().stream().filter(r -> r.strength() == REQUIRED).toList(),
                requirements.ambiguous(), requirements.requiredTransfers());
    }

    static ProfileTrace profileTrace(AssessmentBatch.Assessment assessment, Set<String> mandatoryIds) {
        var qualification = assessment.qualification();
        var summary = qualification == null ? null : new QualificationTrace(qualification.mandatoryUncertainty(),
                qualification.confirmedIncompatibility(), qualification.coverage(),
                qualification.findings().stream().filter(f -> mandatoryIds.contains(f.requirement())).toList());
        return new ProfileTrace(assessment.profile(), assessment.eligibility(), assessment.findings(), summary,
                assessment.matchingScore(), assessment.priorityScore(), assessment.band(), assessment.restrictions());
    }

    static Set<ReviewReason> reviewReasons(Completeness completeness, AssessmentBatch.Assessment primary, Set<String> mandatoryIds) {
        var reasons = EnumSet.noneOf(ReviewReason.class);
        if (completeness == Completeness.PARTIAL) reasons.add(ReviewReason.INCOMPLETE_DESCRIPTION);
        for (var rule : primary.findings()) {
            if (rule.outcome() != REVIEW_REQUIRED) continue;
            reasons.add(switch (rule.dimension()) {
                case WORK_MODE, GEOGRAPHY, OFFICE, RELOCATION, TIME_ZONE -> ReviewReason.GEOGRAPHICAL_UNCERTAINTY;
                case SALARY -> ReviewReason.COMPENSATION_UNCERTAINTY;
                default -> ReviewReason.AMBIGUOUS_ELIGIBILITY;
            });
            if (rule.status() == Eligibility.EvidenceStatus.CONTRADICTORY) reasons.add(ReviewReason.AMBIGUOUS_ELIGIBILITY);
        }
        var qualification = primary.qualification();
        if (qualification != null && qualification.mandatoryUncertainty()) {
            reasons.add(ReviewReason.UNRESOLVED_MANDATORY_REQUIREMENTS);
            if (qualification.findings().stream().filter(f -> mandatoryIds.contains(f.requirement()))
                    .anyMatch(f -> f.state() == Qualification.State.UNKNOWN
                            && (f.candidateEntries().isEmpty() || f.reason().equals("COMMERCIAL_CONTEXT_MISSING")
                            || f.reason().equals("TECHNOLOGY_DURATION_UNVERIFIED")))) {
                reasons.add(ReviewReason.MISSING_CANDIDATE_EVIDENCE);
            }
        }
        return reasons;
    }

    private OfflineOpportunityDiagnostics() {}
}
