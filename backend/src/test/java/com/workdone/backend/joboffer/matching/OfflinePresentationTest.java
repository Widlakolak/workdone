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
    void breaksTiesByIdAndProtectsOtherAreasWhenOneProfileDominates() throws Exception {
        var entries = fixture();
        var java = entries.stream().filter(e -> e.id().equals("syn-java-en")).findFirst().orElseThrow();
        var many = new ArrayList<Entry>();
        for (int i = 9; i >= 0; i--) many.add(new Entry("copy-" + i, java.language(), java.kind(), java.role(),
                java.completeness(), java.labels(), java.title(), java.body(), java.scope(), java.location(),
                java.mode(), java.contract(), java.salary(), java.queryHits()));
        many.addAll(entries.stream().filter(e -> List.of("syn-qa-project", "syn-integration-pl", "syn-project-en").contains(e.id())).toList());
        var results = assess(many).results();
        var five = compare(results).budgets().get(1);
        assertThat(five.global().metrics().ids()).containsExactly("copy-0", "copy-1", "copy-2", "copy-3", "copy-4");
        assertThat(five.categories().metrics().ids()).containsExactly("copy-0", "copy-1", "syn-project-en", "syn-qa-project", "syn-integration-pl");
        assertThat(five.sections()).extracting(Item::area).contains(Area.DEVELOPMENT, Area.FREELANCE, Area.QA_SUPPORT, Area.INTEGRATION);
        assertThat(compare(results.reversed()).budgets().get(1)).isEqualTo(five);
    }
}
