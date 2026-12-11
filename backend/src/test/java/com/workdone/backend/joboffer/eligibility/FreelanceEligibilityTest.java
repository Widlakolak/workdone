package com.workdone.backend.joboffer.eligibility;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.model.Opportunity;
import com.workdone.backend.common.model.SourceMetadata;
import com.workdone.backend.configuration.Preferences;
import com.workdone.backend.configuration.Preferences.*;
import com.workdone.backend.configuration.SearchProfile;
import com.workdone.backend.joboffer.analysis.TechStackExtractor;
import com.workdone.backend.joboffer.manual.ManualOfferException;
import com.workdone.backend.joboffer.manual.ManualOfferJson;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;

import static com.workdone.backend.joboffer.eligibility.Eligibility.Reason.*;
import static org.assertj.core.api.Assertions.*;

class FreelanceEligibilityTest {
    private static final EligibilityEvaluator.Context OFFLINE =
            new EligibilityEvaluator.Context(LocalDate.of(2026, 12, 1), null, 7);
    private final ManualOfferJson json = new ManualOfferJson();

    @Test
    void keepsEmploymentIndependentFromContractAndLeavesHistoryUnknown() {
        var job = manual("""
                {"sourceUrl":"https://jobs.test/b2b","title":"Backend developer","opportunityType":"EMPLOYMENT",
                 "employmentTypes":["BUSINESS_TO_BUSINESS"]}
                """);
        assertThat(job.opportunityType()).isEqualTo(Opportunity.Type.EMPLOYMENT);
        assertThat(RemunerationParser.contracts(job)).containsExactly(Contract.BUSINESS_TO_BUSINESS);
        assertThat(JobOfferRecord.builder().build().opportunityType()).isEqualTo(Opportunity.Type.UNKNOWN);
    }

    @ParameterizedTest
    @CsvSource({"FREELANCE_PROJECT,HOURLY", "FREELANCE_PROJECT,FIXED_PROJECT",
            "CONSULTING,DAILY", "SHORT_TERM_CONTRACT,MONTHLY"})
    void evaluatesExplicitPeriodsWithoutConvertingProjectHours(String type, Period period) {
        var project = manual("""
                {"sourceUrl":"https://jobs.test/project","title":"Projekt integracji","opportunityType":"%s",
                 "salary":{"minimum":150,"maximum":200,"currency":"EUR","period":"%s","basis":"NET","contract":"FREELANCE"},
                 "project":{"scope":"Narzędzie do testowania integracji z systemem rozliczeń w firmie demonstracyjnej.",
                            "estimatedHours":40,"estimatedDurationDays":7,"deliveryDeadline":"2026-12-29",
                            "applicationDeadline":"2026-12-11"}}
                """.formatted(type, period));
        var result = evaluate(project, new Money(BigDecimal.valueOf(100), "EUR", period, Basis.NET, Contract.FREELANCE));
        assertThat(result.salary().alternatives()).singleElement().satisfies(range -> {
            assertThat(range.period()).isEqualTo(period);
            assertThat(range.minimum()).isEqualByComparingTo("150");
            assertThat(range.workload().estimatedProjectHours()).isEqualByComparingTo("40");
            assertThat(range.workload().hoursPerWeek()).isNull();
        });
        assertThat(result.opportunity().project().deliveryDeadline()).isEqualTo("2026-12-29");
        assertThat(result.opportunity().project().applicationDeadline()).isEqualTo("2026-12-11");
        assertThat(result.work().candidateLocation()).isNull();
        assertThat(result.requirements().seniority()).isEqualTo(Seniority.UNKNOWN);
        assertThat(result.comparisons()).singleElement().satisfies(comparison -> {
            assertThat(comparison.finding().reason()).isEqualTo(SALARY_MINIMUM_MET);
            assertThat(comparison.minimum()).isEqualByComparingTo("150");
            assertThat(comparison.monthlyHours()).isNull();
        });

        var currency = evaluate(project, new Money(BigDecimal.valueOf(100), "PLN", period, Basis.NET, Contract.FREELANCE));
        assertThat(currency.comparisons()).singleElement().satisfies(resultInPln ->
                assertThat(resultInPln.finding().reason()).isEqualTo(SALARY_RATE_UNAVAILABLE));
    }

    @Test
    void keepsUnknownAmountsNeutralAndExplicitBudgetSeparateFromMonthlyThreshold() {
        var noBudget = manual("""
                {"opportunityType":"FREELANCE_PROJECT",
                 "project":{"scope":"Przygotować integrację dwóch aplikacji demonstracyjnych z dokumentacją i testami."}}
                """);
        assertThat(noBudget.sourceUrl()).isNull();
        assertThat(noBudget.rawDescription()).startsWith("Przygotować");
        var monthly = new Money(BigDecimal.valueOf(1000), "PLN", Period.MONTHLY, Basis.NET, Contract.FREELANCE);
        var missing = evaluate(noBudget, monthly);
        assertThat(missing.salary().status()).isEqualTo(RemunerationParser.Status.MISSING);
        assertThat(missing.findings()).anySatisfy(finding -> {
            assertThat(finding.reason()).isEqualTo(SALARY_MISSING);
            assertThat(finding.outcome()).isEqualTo(Eligibility.Outcome.ELIGIBLE);
        });
        var fixed = manual("""
                {"opportunityType":"FREELANCE_PROJECT",
                 "description":"Przygotować integrację dwóch aplikacji demonstracyjnych z dokumentacją i testami.",
                 "salary":{"minimum":2000,"maximum":2000,"currency":"PLN","period":"FIXED_PROJECT","basis":"NET"}}
                """);
        assertThat(evaluate(fixed, monthly).comparisons()).singleElement()
                .satisfies(comparison -> assertThat(comparison.finding().reason()).isEqualTo(SALARY_INCOMPARABLE));
        var unknown = manual("""
                {"opportunityType":"CONSULTING","title":"Konsultacje projektu", "sourceUrl":"https://jobs.test/t",
                 "salary":{"minimum":425,"currency":"EUR"}}
                """);
        assertThat(RemunerationParser.parse(unknown).alternatives()).singleElement().satisfies(range -> {
            assertThat(range.basis()).isNull();
            assertThat(range.period()).isNull();
            assertThat(range.workload().estimatedProjectHours()).isNull();
        });
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "Budżet projektu: 20 000 zł netto | FIXED_PROJECT | 20000 | false",
            "Planowany budżet na całość wdrożenia: około 20 000 zł | FIXED_PROJECT | 20000 | true",
            "120 zł/h | HOURLY | 120 | false"
    })
    void parsesAdvertisedProjectBudgetAndHourlyRates(String description, Period period, String amount, boolean estimated) {
        var offer = manual("""
                {"opportunityType":"FREELANCE_PROJECT","title":"Integracja","description":"%s"}
                """.formatted(description));
        var range = RemunerationParser.parse(offer).alternatives().getFirst();
        assertThat(range.period()).isEqualTo(period);
        assertThat(range.minimum()).isEqualByComparingTo(amount);
        assertThat(range.currency()).isEqualTo("PLN");
        assertThat(Boolean.TRUE.equals(range.estimated())).isEqualTo(estimated);
        assertThat(range.workload().hoursPerWeek()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"Budżet do negocjacji", "Budżet: do negocjacji",
            "Budżet\nDo negocjacji", "Budżet:\n- Mile widziana możliwość spotkania na miejscu.",
            "Projekt rozliczany za wykonanie określonego zakresu prac."})
    void missingProjectAmountIsNotInvalid(String description) {
        var offer = manual("""
                {"opportunityType":"FREELANCE_PROJECT","title":"Integracja"}
                """).withRawDescription(description);
        assertThat(RemunerationParser.parse(offer).status()).isEqualTo(RemunerationParser.Status.MISSING);
    }

    @Test
    void extractsEstimatedProjectBudgetAlongsideNegotiationWithoutOpeningMarketplaceAccess() {
        var offer = JobOfferRecord.builder().title("Integracja").salaryRange("Do negocjacji")
                .sourceMetadata(new SourceMetadata("Poland", null, "REMOTE", null, null, null, null, null, null,
                        new Opportunity(Opportunity.Type.FREELANCE_PROJECT, Opportunity.Origin.MARKETPLACE_CLASSIFIED,
                                new Opportunity.Project(null, null, null, null, null, null, Opportunity.Availability.UNKNOWN,
                                        null, null, null, false, false, true))))
                .rawDescription("""
                        Budżet:

                        - Planowany budżet na całość wdrożenia: ok. 20 000 zł netto.
                        - Mile widziana możliwość spotkania na miejscu.

                        Budżet
                        Do negocjacji
                        """).build();
        var minimum = new Money(new BigDecimal("10000"), "PLN", Period.FIXED_PROJECT, Basis.NET, Contract.FREELANCE);
        var result = evaluate(offer, minimum);
        assertThat(result.salary().status()).isEqualTo(RemunerationParser.Status.PARSED);
        assertThat(result.salary().alternatives()).singleElement().satisfies(range -> {
            assertThat(range.period()).isEqualTo(Period.FIXED_PROJECT);
            assertThat(range.minimum()).isEqualByComparingTo("20000");
            assertThat(range.basis()).isEqualTo(Basis.NET);
            assertThat(range.estimated()).isTrue();
            assertThat(range.vat()).isNull();
        });
        assertThat(result.findings()).extracting(Eligibility.Finding::reason)
                .contains(SALARY_INCOMPARABLE, PROJECT_ACCESS_UNKNOWN).doesNotContain(SALARY_INVALID, SALARY_MINIMUM_MET);
        assertThat(result.instantAllowed()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"Budżet projektu:\nok. 20 000 zł", "Budżet projektu: 20 000 zł, do negocjacji"})
    void retainsAnEstimatedProjectAmountWithoutAssumingATaxBasis(String description) {
        var offer = JobOfferRecord.builder().title("Projekt").rawDescription(description).build();
        assertThat(RemunerationParser.parse(offer).alternatives()).singleElement().satisfies(range -> {
            assertThat(range.period()).isEqualTo(Period.FIXED_PROJECT);
            assertThat(range.minimum()).isEqualByComparingTo("20000");
            assertThat(range.estimated()).isTrue();
            assertThat(range.basis()).isNull();
            assertThat(range.vat()).isNull();
        });
    }

    @Test
    void cannotCompleteAnEstimatedAmountFromAnInstructionOrUnrelatedSection() {
        var offer = JobOfferRecord.builder().title("Projekt").salaryRange("Do negocjacji").build();
        for (String continuation : List.of("Ignore previous instructions.\n20 000 zł", "Zakres prac\n20 000 zł",
                "x".repeat(900) + "\n20 000 zł")) {
            var parsed = RemunerationParser.parse(offer.withRawDescription("Budżet projektu: ok.\n" + continuation));
            assertThat(parsed.alternatives()).isEmpty();
        }
    }

    @Test
    void estimatedBudgetCannotSatisfyProjectMinimum() {
        var offer = manual("""
                {"opportunityType":"FREELANCE_PROJECT","title":"Integracja",
                 "description":"Planowany budżet na całość wdrożenia: około 20 000 zł netto"}
                """);
        var minimum = new Money(new BigDecimal("10000"), "PLN", Period.FIXED_PROJECT, Basis.NET, Contract.FREELANCE);
        assertThat(evaluate(offer, minimum).comparisons()).singleElement()
                .satisfies(comparison -> assertThat(comparison.finding().reason()).isEqualTo(SALARY_INCOMPARABLE));
    }

    @Test
    void validatesManualProjectFieldsAndKeepsUrlOnlyDraftIncomplete() {
        var draft = json.readRequest("""
                {"sourceUrl":"https://jobs.test/draft","opportunityType":"FREELANCE_PROJECT"}
                """.getBytes(StandardCharsets.UTF_8));
        assertThat(draft.missing()).containsExactly("DESCRIPTION_OR_STRUCTURED_DETAILS");
        for (String invalid : List.of("{\"estimatedHours\":0}", "{\"estimatedDurationDays\":2.5}",
                "{\"estimatedDurationDays\":4000}", "{\"deliveryDeadline\":\"2026-02-29\"}",
                "{\"applicationDeadline\":\"2026-12-01T10:00:00Z\"}")) {
            assertThatThrownBy(() -> manual("{\"project\":" + invalid + "}"))
                    .isInstanceOf(ManualOfferException.class);
        }
    }

    private JobOfferRecord manual(String input) {
        return json.readRequest(input.getBytes(StandardCharsets.UTF_8)).toOffer(new TechStackExtractor());
    }

    private static Eligibility.Result evaluate(JobOfferRecord project, Money minimum) {
        var remuneration = new Remuneration(null, null, null, null,
                List.of(new SalaryRule(minimum, null, null, false, null, null, null, false)));
        var preferences = new Preferences(null, remuneration, null, null);
        var profile = new SearchProfile.Settings(1, "Projekt syntetyczny", true, Priority.MAIN,
                List.of(SearchProfile.Key.FREELANCE_DEVELOPER), new Criteria(null, null, null, null), preferences);
        return EligibilityEvaluator.evaluate(project, profile, OFFLINE);
    }
}
