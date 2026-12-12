package com.workdone.backend.joboffer.matching;

import com.workdone.backend.joboffer.eligibility.Eligibility;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static com.workdone.backend.joboffer.matching.OfflineMatchingCorpus.*;
import static com.workdone.backend.joboffer.matching.OfflineMatchingEvaluation.*;
import static com.workdone.backend.joboffer.matching.OfflinePresentation.*;
import static org.assertj.core.api.Assertions.assertThat;

class OfflinePresentationTest {
    @Test
    void separatesVisibilityFromRoutesLabelsAndLimits() throws Exception {
        var results = assess(fixture()).results();
        var report = compare(results);
        assertThat(compare(results.reversed())).isEqualTo(report);
        assertThat(report.visibleBeforeLimit()).isEqualTo(14);
        assertThat(report.routingOmissions()).isEqualTo(2);
        assertThat(report.budgets().get(1).routedBeyondLimit()).isEqualTo(6);
        for (var budget : report.budgets()) {
            for (var view : List.of(budget.global(), budget.categories(), budget.sectioned())) {
                assertThat(view.metrics().ids()).doesNotHaveDuplicates().hasSizeLessThanOrEqualTo(budget.k());
                assertThat(view.omittedByLimit() + view.metrics().ids().size()).isEqualTo(14);
                assertThat(view.ineligibleShare().numerator()).isZero();
            }
        }
        var five = report.budgets().get(1);
        assertThat(five.sectioned().metrics().recall()).isEqualTo(Fraction.of(5, 11));
        assertThat(five.sectioned().metrics().recallAmongRoutedRelevant()).isEqualTo(Fraction.of(4, 7));
        assertThat(five.sectioned().outsideRouting()).isOne();
        assertThat(five.sections()).contains(
                new Item("syn-qa-project", Area.QA_SUPPORT, Eligibility.Outcome.ELIGIBLE, null, false),
                new Item("syn-java-en", Area.DEVELOPMENT, Eligibility.Outcome.REVIEW_REQUIRED, Check.MANDATORY_EVIDENCE, true));
        var all = report.budgets().getLast();
        assertThat(report.budgets().get(2).sectioned().metrics().ids()).doesNotContain("syn-qa-commercial");
        assertThat(all.sectioned().reviewRelevantVisibility()).isEqualTo(Fraction.of(3, 3));
        assertThat(all.sections()).extracting(Item::check).contains(Check.INCOMPLETE_DESCRIPTION, Check.CONFLICT);
        assertThat(all.sectioned().metrics().ids()).doesNotContain("syn-geo-us", "syn-ai-plan-limit", "syn-project-pl");
        assertThat(compare(List.of()).budgets().getFirst().sectioned().ineligibleShare().value()).isNull();
    }

    @Test
    void highScoringMandatoryReviewPrecedesWeakerTermsEvenWithAnIncompleteAnnotation() throws Exception {
        var entries = fixture();
        var strong = entries.stream().filter(e -> e.id().equals("syn-java-en")).findFirst().orElseThrow();
        var weak = entries.stream().filter(e -> e.id().equals("syn-partial")).findFirst().orElseThrow();
        var sample = new ArrayList<Entry>();
        for (int i = 0; i < 5; i++) sample.add(copy(weak, "terms-" + i, Completeness.COMPLETE));
        sample.add(strong);
        var results = assess(sample).results();
        var top = compare(results).budgets().getFirst();
        assertThat(top.sections()).extracting(Item::check).containsExactly(Check.MANDATORY_EVIDENCE, Check.TERMS, Check.TERMS);
        assertThat(top.sectioned().metrics().ids()).containsExactly(strong.id(), "terms-0", "terms-1");
        assertThat(results).allSatisfy(r -> {
            var a = r.assessment().primary();
            assertThat(a.eligibility()).isEqualTo(Eligibility.Outcome.REVIEW_REQUIRED);
            if (r.entry().id().equals(strong.id())) {
                assertThat(a.matchingScore()).isGreaterThan(75);
                assertThat(a.priorityScore()).isGreaterThan(80);
            } else {
                assertThat(a.priorityScore()).isLessThan(65);
            }
        });
        sample.set(sample.size() - 1, copy(strong, strong.id(), Completeness.PARTIAL));
        var annotated = compare(assess(sample).results()).budgets().getFirst();
        assertThat(annotated.sectioned()).isEqualTo(top.sectioned());
        assertThat(annotated.sections().getFirst().check()).isEqualTo(Check.INCOMPLETE_DESCRIPTION);
    }

    @Test
    void manualCompletenessCannotReserveOrRemoveACategory() throws Exception {
        var entries = fixture();
        var annotated = entries.stream().map(e -> copy(e, e.id(), Completeness.PARTIAL)).toList();
        var original = compare(assess(entries).results()).budgets();
        var changed = compare(assess(annotated).results()).budgets();
        assertThat(changed).extracting(Budget::categories).containsExactlyElementsOf(original.stream().map(Budget::categories).toList());
        assertThat(changed).extracting(Budget::sectioned).containsExactlyElementsOf(original.stream().map(Budget::sectioned).toList());
    }

    @Test
    void keepsSmallBudgetsAndEmptySelectionsBounded() throws Exception {
        var empty = compare(List.of());
        assertThat(empty.budgets()).allSatisfy(b -> {
            assertThat(b.sections()).isEmpty();
            assertThat(b.sectioned().omittedByLimit()).isZero();
        });
        var pool = assess(fixture()).results().stream().filter(r -> r.entry().id().startsWith("syn-java-"))
                .sorted(java.util.Comparator.comparing(r -> r.prediction().priority(), java.util.Comparator.reverseOrder())).toList();
        assertThat(sectioned(pool, 0)).isEmpty();
        assertThat(sectioned(pool, 1)).containsExactly(pool.getFirst());
        assertThat(sectioned(pool, 2)).hasSize(2).doesNotHaveDuplicates();
    }

    private static Entry copy(Entry e, String id, Completeness completeness) {
        return new Entry(id, e.language(), e.kind(), e.role(), completeness, e.labels(), e.title(), e.body(),
                e.scope(), e.location(), e.mode(), e.contract(), e.salary(), e.queryHits());
    }

    @Test
    void breaksTiesByIdAndProtectsOtherAreasWhenOneProfileDominates() throws Exception {
        var entries = fixture();
        var java = entries.stream().filter(e -> e.id().equals("syn-java-en")).findFirst().orElseThrow();
        var many = new ArrayList<Entry>();
        for (int i = 9; i >= 0; i--) many.add(copy(java, "copy-" + i, java.completeness()));
        many.addAll(entries.stream().filter(e -> List.of("syn-qa-project", "syn-integration-pl", "syn-project-en").contains(e.id())).toList());
        var results = assess(many).results();
        var three = compare(results).budgets().getFirst();
        assertThat(three.sectioned().metrics().ids()).containsExactly("syn-project-en", "copy-0", "copy-1");
        assertThat(three.categories().metrics().ids()).containsExactly("copy-0", "syn-project-en", "syn-qa-project");
        var five = compare(results).budgets().get(1);
        assertThat(five.global().metrics().ids()).containsExactly("copy-0", "copy-1", "copy-2", "copy-3", "copy-4");
        assertThat(five.categories().metrics().ids()).containsExactly("copy-0", "copy-1", "syn-project-en", "syn-qa-project", "syn-integration-pl");
        assertThat(five.sections()).extracting(Item::area).contains(Area.DEVELOPMENT, Area.FREELANCE, Area.QA_SUPPORT, Area.INTEGRATION);
        assertThat(compare(results.reversed()).budgets().get(1)).isEqualTo(five);
    }
}
