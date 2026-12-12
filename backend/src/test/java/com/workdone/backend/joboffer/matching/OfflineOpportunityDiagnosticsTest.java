package com.workdone.backend.joboffer.matching;

import com.workdone.backend.configuration.SearchProfile;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.workdone.backend.joboffer.matching.OfflineMatchingCorpus.*;
import static com.workdone.backend.joboffer.matching.OfflineMatchingEvaluation.*;
import static com.workdone.backend.joboffer.matching.OfflineOpportunityDiagnostics.*;
import static org.assertj.core.api.Assertions.assertThat;

class OfflineOpportunityDiagnosticsTest {
    @Test
    void usesStageSpecificDenominatorsAndCrossChecksTheQualityReport() throws Exception {
        var run = assess(fixture());
        var baseline = OfflineMatchingEvaluation.report(run, null);
        var report = OfflineOpportunityDiagnostics.report(run, baseline);
        assertThat(report.plan()).hasSize(5).anySatisfy(query -> {
            assertThat(query.keywords()).containsExactly("evaluation");
            assertThat(query.market()).isEqualTo("PL");
            assertThat(query.selected()).isFalse();
        });
        var diagnostics = report.diagnostics();
        var stages = diagnostics.stages();
        assertThat(stages.planningCoverage()).isEqualTo(Fraction.of(20, 22));
        assertThat(stages.relevantPlanningCoverage()).isEqualTo(Fraction.of(9, 11));
        assertThat(stages.simulatedRetrievalRecall()).isEqualTo(Fraction.of(9, 11));
        assertThat(stages.simulatedRetrievalRecallAmongPlannedRelevant()).isEqualTo(Fraction.of(9, 9));
        assertThat(stages.applicableProfileCoverage()).isEqualTo(Fraction.of(19, 20));
        assertThat(stages.assessmentCoverage()).isEqualTo(Fraction.of(14, 14));
        assertThat(stages.incorrectHardExclusions()).isEqualTo(Fraction.of(0, 10));
        assertThat(stages.incorrectHardInclusions()).isEqualTo(Fraction.of(0, 5));
        assertThat(stages.routingRecall()).isEqualTo(Fraction.of(7, 11));
        assertThat(stages.systemReview()).isEqualTo(Fraction.of(9, 20));
        assertThat(stages.noApplicableProfile()).isEqualTo(Fraction.of(1, 20));

        var historical = baseline.synthetic().structured();
        assertThat(historical.overall().wrongHardExclusions()).isEqualTo(Fraction.of(0, 15));
        assertThat(historical.overall().relevantMissed()).isEqualTo(Fraction.of(7, 11));
        assertThat(historical.overall().missedByStage()).isEqualTo(diagnostics.missedRelevantAtTopFive());
        assertThat(historical.topK()).containsExactlyElementsOf(diagnostics.ranking().get(1).presentation().ids());
    }

    @Test
    void countsHardGateErrorsOnlyForApplicableAndAdjudicatedEligibility() throws Exception {
        var entries = fixture();
        var wronglyExcluded = withLabels(entry(entries, "geo-us"), new Labels(EligibilityLabel.ELIGIBLE, Usefulness.RELEVANT, Reason.CORE_MATCH));
        var wronglyIncluded = withLabels(entry(entries, "java-en"), new Labels(EligibilityLabel.INELIGIBLE, Usefulness.REVIEW, Reason.GEO_OUTSIDE));
        var stages = analyze(assess(List.of(wronglyExcluded, wronglyIncluded, entry(entries, "pay-fx"),
                entry(entries, "project-pl"), entry(entries, "integration-en"))).results()).stages();
        assertThat(stages.incorrectHardExclusions()).isEqualTo(Fraction.of(1, 1));
        assertThat(stages.incorrectHardInclusions()).isEqualTo(Fraction.of(1, 1));
    }

    @Test
    void keepsUndefinedRatiosAndUnresolvedGroundTruthSeparate() throws Exception {
        var empty = analyze(assess(List.of()).results());
        assertThat(empty.stages().planningCoverage()).isEqualTo(Fraction.of(0, 0));
        assertThat(empty.stages().assessmentCoverage().value()).isNull();
        assertThat(empty.ranking()).allSatisfy(ranking -> {
            var presentation = ranking.presentation();
            assertThat(presentation.ids()).isEmpty();
            assertThat(presentation.adjudicatedPrecision().value()).isNull();
            assertThat(presentation.confirmedRelevantShare().value()).isNull();
            assertThat(presentation.unresolvedShare().value()).isNull();
            assertThat(presentation.lowerPrecisionBound().value()).isNull();
            assertThat(presentation.upperPrecisionBound().value()).isNull();
        });
        var entries = fixture();
        var review = analyze(assess(List.of(entry(entries, "pay-fx"))).results());
        var shown = review.ranking().getFirst().presentation();
        assertThat(shown.adjudicatedPrecision()).isEqualTo(Fraction.of(0, 0));
        assertThat(shown.lowerPrecisionBound()).isEqualTo(Fraction.of(0, 1));
        assertThat(shown.upperPrecisionBound()).isEqualTo(Fraction.of(1, 1));
        assertThat(shown.unresolvedShare()).isEqualTo(Fraction.of(1, 1));
        var irrelevantReview = analyze(assess(List.of(entry(entries, "qa-commercial"))).results());
        assertThat(irrelevantReview.stages().systemReview()).isEqualTo(Fraction.of(1, 1));
        assertThat(irrelevantReview.traces().getFirst().labels().judged()).isTrue();
    }

    @Test
    void identifiesTheFirstLossAndRetainsAssessmentEvidence() throws Exception {
        var analysis = analyze(assess(fixture()).results());
        var missed = analysis.traces().stream().filter(trace -> trace.labels().relevant() && !trace.inTopFive()).toList();
        assertThat(missed).hasSize(7).allSatisfy(trace -> assertThat(trace.firstOmission()).isNotNull());
        assertThat(trace(analysis, "ai-plan-limit")).satisfies(trace -> {
            assertThat(trace.firstOmission()).isEqualTo(Omission.PLANNING);
            assertThat(trace.planning()).isEqualTo(Planning.REQUEST_OMITTED);
            assertThat(trace.fixtureQueryHits()).containsExactly(Query.AI);
            assertThat(trace.assessmentPath()).isEqualTo(AssessmentPath.CONTROL_ONLY);
            assertThat(trace.simulatedRetrieved()).isFalse();
            assertThat(trace.preTruncationRank()).isNull();
        });
        assertThat(trace(analysis, "integration-en").planning()).isEqualTo(Planning.NO_QUERY_HIT);
        assertThat(trace(analysis, "project-pl")).satisfies(trace -> {
            assertThat(trace.simulatedRetrieved()).isTrue();
            assertThat(trace.applicableProfiles()).isEmpty();
            assertThat(trace.firstOmission()).isEqualTo(Omission.PROFILE_APPLICABILITY);
        });
        assertThat(trace(analysis, "qa-project")).satisfies(trace -> {
            assertThat(trace.firstOmission()).isEqualTo(Omission.ROUTING);
            var profile = trace.applicableProfiles().getFirst();
            assertThat(profile.priorityScore()).isNotNull();
            assertThat(profile.qualification().mandatoryUncertainty()).isFalse();
            assertThat(profile.restrictions().reasons()).contains("DIGEST_ROUTE_DISABLED");
        });
        assertThat(missed.stream().filter(trace -> trace.firstOmission() == Omission.REPORT_LIMIT).toList())
                .hasSize(3).allSatisfy(trace -> assertThat(trace.preTruncationRank()).isGreaterThan(K));
    }

    @Test
    void preservesAllApplicableProfilesWithoutCountingAnOpportunityTwice() throws Exception {
        var entry = entry(fixture(), "java-en");
        var multi = new Entry(entry.id(), entry.language(), entry.kind(), entry.role(), entry.completeness(), entry.labels(),
                "Mid Java Backend Developer / QA Automation Engineer", entry.body(), entry.scope(), entry.location(),
                entry.mode(), entry.contract(), entry.salary(), entry.queryHits());
        var analysis = analyze(assess(List.of(multi)).results());
        var trace = analysis.traces().getFirst();
        assertThat(trace.applicableProfiles()).extracting(ProfileTrace::profile)
                .containsExactlyInAnyOrder(SearchProfile.Key.JAVA_BACKEND, SearchProfile.Key.QA_TESTING);
        assertThat(trace.primaryProfile()).isEqualTo(SearchProfile.Key.JAVA_BACKEND);
        assertThat(analysis.stages().applicableProfileCoverage()).isEqualTo(Fraction.of(1, 1));
        assertThat(analysis.ranking().getFirst().presentation().ids()).containsExactly(entry.id());
        assertThat(analysis.presentation().budgets()).allSatisfy(budget -> {
            assertThat(budget.sectioned().metrics().ids()).containsExactly(entry.id());
            assertThat(budget.sections()).singleElement().satisfies(item ->
                    assertThat(item.area()).isEqualTo(OfflinePresentation.Area.DEVELOPMENT));
        });
    }

    @Test
    void explainsReviewReasonsWithoutResolvingMissingRequirements() throws Exception {
        var analysis = analyze(assess(fixture()).results());
        for (String id : List.of("pay-crosses", "pay-fx"))
            assertThat(trace(analysis, id).reviewReasons()).containsExactlyInAnyOrder(ReviewReason.COMPENSATION_UNCERTAINTY,
                    ReviewReason.MISSING_CANDIDATE_EVIDENCE, ReviewReason.UNRESOLVED_MANDATORY_REQUIREMENTS);
        assertThat(trace(analysis, "scope-conflict").reviewReasons())
                .contains(ReviewReason.GEOGRAPHICAL_UNCERTAINTY, ReviewReason.AMBIGUOUS_ELIGIBILITY);
        assertThat(trace(analysis, "partial").reviewReasons()).contains(ReviewReason.INCOMPLETE_DESCRIPTION);
        for (String id : List.of("mandatory-unknown", "qa-commercial")) {
            var trace = trace(analysis, id);
            assertThat(trace.reviewReasons()).contains(ReviewReason.MISSING_CANDIDATE_EVIDENCE,
                    ReviewReason.UNRESOLVED_MANDATORY_REQUIREMENTS);
            assertThat(trace.applicableProfiles().getFirst().qualification().mandatoryFindings())
                    .anySatisfy(finding -> assertThat(finding.state()).isEqualTo(Qualification.State.UNKNOWN));
        }
    }

    @Test
    void comparesEqualBudgetsWithoutUsingJudgmentsToSelectItems() throws Exception {
        var entries = fixture();
        var run = assess(entries);
        var analysis = analyze(run.results());
        assertThat(analysis.ranking()).extracting(Ranking::k).containsExactly(3, 5, 10, null);
        assertThat(analysis.ranking()).extracting(Ranking::additionalRelevantSincePrevious).containsExactly(null, 1L, 2L, 1L);
        assertThat(analysis.ranking()).extracting(ranking -> ranking.presentation().ids().size()).containsExactly(3, 5, 10, 11);
        var topFive = analysis.ranking().get(1).presentation();
        assertThat(topFive.recall()).isEqualTo(Fraction.of(4, 11));
        assertThat(topFive.adjudicatedPrecision()).isEqualTo(Fraction.of(4, 4));
        assertThat(topFive.confirmedRelevantShare()).isEqualTo(Fraction.of(4, 5));
        assertThat(topFive.unresolvedShare()).isEqualTo(Fraction.of(1, 5));
        assertThat(topFive.upperPrecisionBound()).isEqualTo(Fraction.of(5, 5));
        assertThat(analysis.ranking().getLast().presentation().recall()).isEqualTo(Fraction.of(7, 11));
        assertThat(analysis.ranking().getLast().presentation().recallAmongRoutedRelevant()).isEqualTo(Fraction.of(7, 7));
        assertThat(analysis.ranking().getFirst().presentation().ids()).containsExactly("syn-legacy-positive", "syn-java-en", "syn-java-pl");

        var categories = analysis.categoryComparison();
        assertThat(categories.global().presentation().ids()).hasSize(categories.budget());
        assertThat(categories.categoryAware().presentation().ids()).hasSize(categories.budget()).doesNotHaveDuplicates();
        assertThat(categories.categoryAware().presentation().recall()).isEqualTo(Fraction.of(5, 11));
        assertThat(categories.categoryAware().visibility().get(Category.PREFERRED_EMPLOYMENT).relevantRecall())
                .isEqualTo(Fraction.of(3, 5));
        assertThat(categories.global().visibility().get(Category.ALTERNATIVE_EMPLOYMENT).returned()).isZero();
        assertThat(categories.global().visibility().get(Category.FREELANCE).returned()).isOne();
        for (var category : List.of(Category.ALTERNATIVE_EMPLOYMENT, Category.FREELANCE)) {
            assertThat(categories.categoryAware().visibility().get(category).returned()).isOne();
        }
        assertThat(categories.categoryAware().visibility().get(Category.REVIEW_REQUIRED).returned()).isEqualTo(2);
        assertThat(categories.categoryAware().visibility().get(Category.REVIEW_REQUIRED).relevantRecall()).isEqualTo(Fraction.of(2, 3));

        var relabeled = entries.stream()
                .map(e -> withLabels(e, new Labels(EligibilityLabel.REVIEW, Usefulness.REVIEW, Reason.MISSING_DETAILS))).toList();
        var relabeledAnalysis = analyze(assess(relabeled).results());
        assertThat(relabeledAnalysis.presentation().budgets()).extracting(OfflinePresentation.Budget::sections)
                .containsExactlyElementsOf(analysis.presentation().budgets().stream().map(OfflinePresentation.Budget::sections).toList());
        var relabeledComparison = relabeledAnalysis.categoryComparison();
        assertThat(relabeledComparison.categoryAware().presentation().ids())
                .containsExactlyElementsOf(categories.categoryAware().presentation().ids());
        assertThat(relabeledComparison.global().presentation().ids())
                .containsExactlyElementsOf(categories.global().presentation().ids());

        var reversed = assess(entries.reversed());
        assertThat(JSON.writeValueAsBytes(OfflineOpportunityDiagnostics.report(reversed, OfflineMatchingEvaluation.report(reversed, null))))
                .isEqualTo(JSON.writeValueAsBytes(OfflineOpportunityDiagnostics.report(run, OfflineMatchingEvaluation.report(run, null))));
    }

    private static Entry entry(List<Entry> entries, String suffix) {
        return entries.stream().filter(entry -> entry.id().equals("syn-" + suffix)).findFirst().orElseThrow();
    }

    private static Trace trace(Analysis analysis, String suffix) {
        return analysis.traces().stream().filter(trace -> trace.id().equals("syn-" + suffix)).findFirst().orElseThrow();
    }

    private static Entry withLabels(Entry entry, Labels labels) {
        return new Entry(entry.id(), entry.language(), entry.kind(), entry.role(), entry.completeness(), labels,
                entry.title(), entry.body(), entry.scope(), entry.location(), entry.mode(), entry.contract(), entry.salary(), entry.queryHits());
    }
}
