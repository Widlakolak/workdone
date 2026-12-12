package com.workdone.backend.joboffer.matching;

import com.workdone.backend.joboffer.analysis.MatchingBand;
import com.workdone.backend.joboffer.eligibility.Eligibility;

import java.util.Comparator;
import java.util.List;

import static com.workdone.backend.joboffer.matching.OfflineMatchingCorpus.*;
import static com.workdone.backend.joboffer.matching.OfflineMatchingEvaluation.*;
import static com.workdone.backend.joboffer.matching.OfflineOpportunityDiagnostics.*;

/** Read-only comparison. Neither route flags nor manual judgments select entries. */
final class OfflinePresentation {
    enum Area { DEVELOPMENT, INTEGRATION, QA_SUPPORT, OTHER_EMPLOYMENT, FREELANCE }

    enum Check { TERMS, MANDATORY_EVIDENCE, INCOMPLETE_DESCRIPTION, CONFLICT }

    record Item(String id, Area area, Eligibility.Outcome section, Check check, boolean reportable) {}
    record View(Presentation metrics, Fraction reviewRelevantVisibility, Fraction ineligibleShare,
                long unresolved, int omittedByLimit, long outsideRouting) {}
    record Budget(int k, long routedBeyondLimit, View global, View categories, View sectioned, List<Item> sections) {}
    record Comparison(int visibleBeforeLimit, long routingOmissions, List<Budget> budgets) {}

    private static final Comparator<Result> SCORE = Comparator
            .comparing((Result r) -> r.prediction().priority(), Comparator.reverseOrder())
            .thenComparing(r -> r.assessment().primary().matchingScore(), Comparator.reverseOrder())
            .thenComparing(r -> r.entry().id());
    private static final Comparator<Result> SECTIONS = Comparator.comparing(OfflinePresentation::section)
            .thenComparing(SCORE);

    static Comparison compare(List<Result> results) {
        var pool = results.stream().filter(Result::inAssessmentPool).filter(r -> visible(r.assessment().primary()))
                .sorted(SCORE).toList();
        var relevant = results.stream().filter(r -> r.entry().labels().relevant()).toList();
        long routed = count(results, Result::reportable);
        long review = count(results, OfflinePresentation::reviewRelevant);
        var budgets = List.of(3, K, 10, 20).stream().map(k -> {
            var global = pool.stream().limit(k).toList();
            var categories = diversify(pool, k, OfflinePresentation::representative);
            var split = sectioned(pool, k);
            return new Budget(k, Math.max(0, routed - k), view(global, relevant, review, pool.size()),
                    view(categories, relevant, review, pool.size()),
                    view(split, relevant, review, pool.size()), split.stream().map(r -> new Item(r.entry().id(),
                            area(r), section(r), check(r), r.reportable())).toList());
        }).toList();
        long omissions = count(results, r -> r.inAssessmentPool() && r.prediction().blockedBy() == Omission.ROUTING);
        return new Comparison(pool.size(), omissions, budgets);
    }

    // The pool is in global score order. Group only after allocating the shared budget.
    static List<Result> sectioned(List<Result> pool, int k) {
        int protectedCount = k >= 3 ? 2 : Math.min(k, 1);
        return diversify(pool, k, protectedCount, OfflinePresentation::representative)
                .stream().sorted(SECTIONS).toList();
    }

    static boolean visible(AssessmentBatch.Assessment a) {
        if (a == null || a.eligibility() == Eligibility.Outcome.EXCLUDED || a.band() == MatchingBand.ARCHIVED) return false;
        if (a.findings().stream().anyMatch(f -> f.dimension() == Eligibility.Dimension.PROJECT_ACCESS
                && f.outcome() != Eligibility.Outcome.ELIGIBLE)) return false;
        // A tracking entry needs a positive matching signal beyond the neutral score.
        return a.band() != MatchingBand.TRACKING || a.matchingScore() > 50;
    }

    private static Area representative(Result r) {
        var a = r.assessment().primary();
        if (a.band() == MatchingBand.TRACKING || a.matchingScore() <= 50
                || section(r) == Eligibility.Outcome.EMERGENCY_ONLY) return null;
        if (conflict(a) || a.qualification().mandatoryUncertainty() && a.matchingScore() < 75) return null;
        return area(r);
    }

    private static boolean conflict(AssessmentBatch.Assessment a) {
        return a.findings().stream().anyMatch(f -> f.status() == Eligibility.EvidenceStatus.CONTRADICTORY)
                || a.qualification().findings().stream().anyMatch(f -> f.reason().equals("SKILL_EVIDENCE_CONFLICT"));
    }

    private static Area area(Result r) {
        if (r.entry().kind() == Kind.FREELANCE_PROJECT) return Area.FREELANCE;
        return switch (r.assessment().primaryProfile()) {
            case JAVA_BACKEND, FULL_STACK -> Area.DEVELOPMENT;
            case INTEGRATION_AUTOMATION -> Area.INTEGRATION;
            case QA_TESTING, TECHNICAL_SUPPORT -> Area.QA_SUPPORT;
            default -> Area.OTHER_EMPLOYMENT;
        };
    }

    private static Eligibility.Outcome section(Result r) {
        return r.assessment().primary().eligibility();
    }

    private static Check check(Result r) {
        if (section(r) != Eligibility.Outcome.REVIEW_REQUIRED) return null;
        var a = r.assessment().primary();
        if (conflict(a)) return Check.CONFLICT;
        // PARTIAL is a human corpus annotation, used only to describe an already selected item.
        if (r.entry().completeness() == Completeness.PARTIAL) return Check.INCOMPLETE_DESCRIPTION;
        return a.qualification().mandatoryUncertainty() ? Check.MANDATORY_EVIDENCE : Check.TERMS;
    }

    private static boolean reviewRelevant(Result r) {
        var labels = r.entry().labels();
        return labels.eligibility() == EligibilityLabel.REVIEW && labels.usefulness() == Usefulness.RELEVANT;
    }

    private static View view(List<Result> shown, List<Result> relevant, long review, int total) {
        var metrics = presentation(shown, relevant);
        return new View(metrics, Fraction.of(count(shown, OfflinePresentation::reviewRelevant), review),
                Fraction.of(count(shown, r -> r.entry().labels().eligibility() == EligibilityLabel.INELIGIBLE), shown.size()),
                metrics.unresolvedShare().numerator(), total - shown.size(), count(shown, r -> !r.reportable()));
    }

    private OfflinePresentation() {}
}
