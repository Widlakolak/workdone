package com.workdone.backend.joboffer.eligibility;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.model.SourceMetadata;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.workdone.backend.configuration.Preferences.*;
import static com.workdone.backend.joboffer.eligibility.Eligibility.Outcome.*;
import static com.workdone.backend.joboffer.eligibility.Eligibility.Reason.*;
import static org.assertj.core.api.Assertions.assertThat;

class SalaryEligibilityTest {
    private static final LocalDate DATE = LocalDate.of(2026, 6, 15);
    private static final EligibilityEvaluator.Context OFFLINE = new EligibilityEvaluator.Context(DATE, null, 7);

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "8 000–12 000 PLN brutto / miesiąc | 8000 | 12000 | PLN | MONTHLY",
            "8 500 - 11 000 PLN brutto miesięcznie, UoP | 8500 | 11000 | PLN | MONTHLY",
            "10 000 - 13 000 PLN netto + VAT, B2B | 10000 | 13000 | PLN | ",
            "190 - 205 PLN Net per hour - B2B | 190 | 205 | PLN | HOURLY",
            "107000 - 134000 EUR / yearly | 107000 | 134000 | EUR | ANNUAL",
            "120 zł netto za godzinę | 120 | 120 | PLN | HOURLY",
            "3000,00 PLN | 3000.00 | 3000.00 | PLN | ",
            "Od 8000 PLN | 8000 | | PLN | ",
            "Do 12000 PLN | | 12000 | PLN | ",
            "8.000 - 12.000 PLN gross per month | 8000 | 12000 | PLN | MONTHLY",
            "10-15k PLN | 10000 | 15000 | PLN | ",
            "od 10,5 do 15k PLN miesięcznie | 10500 | 15000 | PLN | MONTHLY",
            "from 10,500.50 to 15,000 USD per year | 10500.50 | 15000 | USD | ANNUAL",
            "8k–12k PLN | 8000 | 12000 | PLN | ",
            "100–150 PLN/h | 100 | 150 | PLN | HOURLY",
            "12 000–16 000 PLN netto + VAT, B2B | 12000 | 16000 | PLN | ",
            "EUR 3,000–4,000 per month | 3000 | 4000 | EUR | MONTHLY",
            "USD 80,000–100,000 per year | 80000 | 100000 | USD | ANNUAL",
            "£ 850.50–1,200.75 per day | 850.50 | 1200.75 | GBP | DAILY",
            "Fixed budget: 500 EUR | 500 | 500 | EUR | FIXED_PROJECT",
            "From 10 000 PLN | 10000 | | PLN | ",
            "Up to 15 000 PLN | | 15000 | PLN | ",
            "100.25–200.75 CHF per week | 100.25 | 200.75 | CHF | WEEKLY"
    })
    void parsesCommonBoundedFormats(String text, String low, String high, String currency, Period period) {
        var parsed = parse(text);
        assertThat(parsed.alternatives()).singleElement().satisfies(range -> {
            assertThat(range.minimum()).isEqualTo(low == null ? null : decimal(low));
            assertThat(range.maximum()).isEqualTo(high == null ? null : decimal(high));
            assertThat(range.currency()).isEqualTo(currency);
            assertThat(range.period()).isEqualTo(period);
        });
    }

    @Test
    void preservesAlternativeContractsAndDoesNotCompareTaxOrVatBases() {
        var parsed = parse("8000–12000 PLN brutto / miesiąc UoP; 12000–16000 PLN netto + VAT / miesiąc B2B");
        assertThat(parsed.status()).isEqualTo(RemunerationParser.Status.PARSED);
        assertThat(parsed.alternatives()).extracting(RemunerationParser.Range::contract)
                .containsExactly(Contract.EMPLOYMENT, Contract.BUSINESS_TO_BUSINESS);
        assertThat(parsed.alternatives()).extracting(RemunerationParser.Range::basis).containsExactly(Basis.GROSS, Basis.INVOICE);
        assertThat(parsed.alternatives().getLast().vat()).isEqualTo(Vat.EXCLUDED);
        var employment = rule("13000", "PLN", Period.MONTHLY, Basis.GROSS, Contract.EMPLOYMENT, null, false, null, false);
        var invoice = rule("11000", "PLN", Period.MONTHLY, Basis.INVOICE, Contract.BUSINESS_TO_BUSINESS, Vat.EXCLUDED, false, null, false);
        var result = evaluate(parsed, OFFLINE, employment, invoice);
        assertThat(result.finding().outcome()).isEqualTo(ELIGIBLE);
        assertThat(result.comparisons()).extracting(c -> c.finding().reason())
                .containsExactly(SALARY_BELOW_MINIMUM, SALARY_MINIMUM_MET);
        assertThat(evaluate(parse("18000 PLN net per month employment contract"), OFFLINE, employment).finding().reason())
                .isEqualTo(SALARY_INCOMPARABLE);
        assertThat(evaluate(parse("18000 PLN including VAT per month B2B"), OFFLINE, invoice).finding().outcome())
                .isEqualTo(REVIEW_REQUIRED);
        assertThat(evaluate(parse("Fixed budget: 500 EUR freelance invoice excluding VAT"), OFFLINE,
                rule("100", "EUR", Period.FIXED_PROJECT, Basis.INVOICE, Contract.FREELANCE, Vat.EXCLUDED, false, null, false))
                .finding().outcome()).isEqualTo(ELIGIBLE);
    }

    @Test
    void parsesProviderStyleAlternativesWithIndependentWorkloads() {
        var parsed = parse("10 000 - 13 000 PLN Net per month - B2B; 8 500 - 11 000 PLN Gross per month - Permanent");
        assertThat(parsed.status()).isEqualTo(RemunerationParser.Status.PARSED);
        assertThat(parsed.alternatives()).satisfiesExactly(invoice -> {
            assertThat(invoice.contract()).isEqualTo(Contract.BUSINESS_TO_BUSINESS);
            assertThat(invoice.basis()).isEqualTo(Basis.INVOICE);
            assertThat(invoice.vat()).isNull();
            assertThat(invoice.source()).isEqualTo(RemunerationParser.Source.SALARY_TEXT);
            assertThat(invoice.period()).isEqualTo(Period.MONTHLY);
        }, employment -> {
            assertThat(employment.contract()).isEqualTo(Contract.EMPLOYMENT);
            assertThat(employment.basis()).isEqualTo(Basis.GROSS);
            assertThat(employment.minimum()).isEqualByComparingTo("8500");
            assertThat(employment.maximum()).isEqualByComparingTo("11000");
        });
        var localWork = parse("200 PLN net per hour B2B full-time; 8000 PLN gross per month UoP 0.5 FTE");
        assertThat(localWork.alternatives()).extracting(range -> range.workload().kind())
                .containsExactly(RemunerationParser.WorkloadKind.FULL_TIME, RemunerationParser.WorkloadKind.PART_TIME);
        assertThat(localWork.alternatives().getLast().workload().fraction()).isEqualByComparingTo("0.5");
        assertThat(parse("200 PLN brutto / dzień, umowa-zlecenie").alternatives().getFirst().contract())
                .isEqualTo(Contract.CIVIL_CONTRACT);
        var labeled = RemunerationParser.parse(JobOfferRecord.builder().rawDescription("""
                Salary:
                10 000 - 13 000 PLN Net per month - B2B;
                8 500 - 11 000 PLN Gross per month - Permanent
                """).build());
        assertThat(labeled.status()).isEqualTo(RemunerationParser.Status.PARSED);
        assertThat(labeled.alternatives()).extracting(RemunerationParser.Range::source)
                .containsExactly(RemunerationParser.Source.LABELED_DESCRIPTION, RemunerationParser.Source.LABELED_DESCRIPTION);
    }

    @Test
    void distinguishesUndisclosedAndConflictingCompensation() {
        assertThat(parse("Do negocjacji").status()).isEqualTo(RemunerationParser.Status.MISSING);
        assertThat(parse("Wynagrodzenie nieujawnione").status()).isEqualTo(RemunerationParser.Status.MISSING);
        assertThat(parse("5000 PLN gross per month UoP; 10000 PLN gross per month UoP").status())
                .isEqualTo(RemunerationParser.Status.INVALID);
        assertThat(parse("5000 PLN net gross per month UoP").status()).isEqualTo(RemunerationParser.Status.INVALID);
        var conflicting = JobOfferRecord.builder().salaryRange("12000 USD gross per month - Permanent")
                .rawSalary(Map.of("salaryMin", "1800", "salaryMax", "2500", "salaryPeriod", "monthly",
                        "salaryCurrency", "EUR", "salaryContract", "UoP")).build();
        assertThat(RemunerationParser.parse(conflicting).status()).isEqualTo(RemunerationParser.Status.INVALID);
    }

    @Test
    void acceptsComparableEmploymentAndKeepsUnknownAlternativesFromBypassingRules() {
        var employment = rule("8000", "PLN", Period.MONTHLY, Basis.GROSS, Contract.EMPLOYMENT, null, false, null, false);
        var invoice = rule("10000", "PLN", Period.MONTHLY, Basis.INVOICE, Contract.BUSINESS_TO_BUSINESS,
                Vat.EXCLUDED, false, null, false);
        var parsed = parse("10 000 - 13 000 PLN Net per month - B2B; 8 500 - 11 000 PLN Gross per month - Permanent");
        var valid = evaluate(parsed, OFFLINE, employment, invoice);
        assertThat(valid.finding().reason()).isEqualTo(SALARY_MINIMUM_MET);
        assertThat(valid.comparisons()).extracting(c -> c.finding().reason())
                .containsExactly(SALARY_INCOMPARABLE, SALARY_MINIMUM_MET);
        for (var alternative : List.of("14000 PLN gross per month", "14000 PLN net per month - B2B")) {
            var below = evaluate(parse("7000 PLN gross per month - Permanent; " + alternative), OFFLINE, employment);
            assertThat(below.finding().outcome()).isEqualTo(REVIEW_REQUIRED);
            assertThat(below.comparisons()).extracting(c -> c.finding().reason())
                    .containsExactly(SALARY_BELOW_MINIMUM, SALARY_INCOMPARABLE);
        }
    }

    @Test
    void favorsStructuredSalaryAndFlagsMissingMalformedAndUnknownFields() {
        var offer = JobOfferRecord.builder().salaryRange("12000 USD gross per month")
                .sourceMetadata(SourceMetadata.reported("EU", "REMOTE", List.of("employment contract"), null, null))
                .rawSalary(Map.of("salaryMin", "1800", "salaryMax", "2500", "salaryPeriod", "monthly", "salaryCurrency", "EUR")).build();
        var range = RemunerationParser.parse(offer).alternatives().getFirst();
        assertThat(range.source()).isEqualTo(RemunerationParser.Source.PROVIDER_FIELDS);
        assertThat(range.minimum()).isEqualByComparingTo("1800");
        assertThat(range.currency()).isEqualTo("EUR");
        assertThat(range.contract()).isEqualTo(Contract.EMPLOYMENT);
        assertThat(parse("12000–8000 PLN gross per month").status()).isEqualTo(RemunerationParser.Status.INVALID);
        assertThat(parse("8–12k PLN").status()).isEqualTo(RemunerationParser.Status.PARTIAL);
        assertThat(parse("8500 XYZ").alternatives().getFirst().currency()).isNull();
        assertThat(RemunerationParser.parse(JobOfferRecord.builder().rawDescription("3 years of Java 21 experience and 1000 users").build()).status())
                .isEqualTo(RemunerationParser.Status.MISSING);
        assertThat(evaluate(parse(null), OFFLINE, rule("10000", "PLN", Period.MONTHLY, Basis.GROSS, Contract.EMPLOYMENT,
                null, false, null, false)).finding().outcome()).isEqualTo(ELIGIBLE);
    }

    @Test
    void distinguishesCrossingPartialBelowAndTargetRanges() {
        var rule = new SalaryRule(money("10000", "PLN", Period.MONTHLY, Basis.GROSS, Contract.EMPLOYMENT),
                money("13000", "PLN", Period.MONTHLY, Basis.GROSS, Contract.EMPLOYMENT), null, true, null, null, null, false);
        assertThat(evaluate(parse("8000–12000 PLN gross per month UoP"), OFFLINE, rule).finding().reason())
                .isEqualTo(SALARY_RANGE_CROSSES_MINIMUM);
        assertThat(evaluate(parse("up to 12000 PLN gross per month UoP"), OFFLINE, rule).finding().reason())
                .isEqualTo(SALARY_LOWER_BOUND_MISSING);
        assertThat(evaluate(parse("up to 8000 PLN gross per month UoP"), OFFLINE, rule).finding().outcome())
                .isEqualTo(EMERGENCY_ONLY);
        assertThat(evaluate(parse("from 11000 PLN gross per month UoP"), OFFLINE, rule).finding().reason())
                .isEqualTo(SALARY_UPPER_BOUND_MISSING);
        assertThat(evaluate(parse("13000–15000 PLN gross per month UoP"), OFFLINE, rule).comparisons().getFirst().targetMet())
                .isTrue();
    }

    @Test
    void convertsOnlyWithCompatiblePeriodsAndExplicitWorkload() {
        var baseline = rule("10000", "PLN", Period.MONTHLY, Basis.GROSS, Contract.EMPLOYMENT, null, false, null, false);
        assertThat(evaluate(parse("120000 PLN gross per year UoP"), OFFLINE, baseline).comparisons().getFirst().minimum())
                .isEqualByComparingTo("10000");
        assertThat(evaluate(parse("100 PLN/h gross UoP"), OFFLINE, baseline).finding().reason())
                .isEqualTo(SALARY_WORKLOAD_REQUIRED);
        var prorated = rule("10000", "PLN", Period.MONTHLY, Basis.GROSS, Contract.EMPLOYMENT, null, false, "160", true);
        var half = JobOfferRecord.builder().salaryRange("100 PLN/h gross UoP").rawDescription("Part-time, 0.5 FTE").build();
        var noProration = rule("10000", "PLN", Period.MONTHLY, Basis.GROSS, Contract.EMPLOYMENT, null, false, "160", false);
        assertThat(evaluate(RemunerationParser.parse(half), OFFLINE, noProration).finding().reason())
                .isEqualTo(SALARY_WORKLOAD_REQUIRED);
        var compared = evaluate(RemunerationParser.parse(half), OFFLINE, prorated).comparisons().getFirst();
        assertThat(compared.minimum()).isEqualByComparingTo("8000");
        assertThat(compared.appliedMinimum()).isEqualByComparingTo("5000");
        assertThat(compared.monthlyHours()).isEqualByComparingTo("80");
        assertThat(compared.workloadFraction()).isEqualByComparingTo("0.5");
        assertThat(evaluate(RemunerationParser.parse(half.withRawDescription("Part-time")), OFFLINE, prorated).finding().reason())
                .isEqualTo(SALARY_WORKLOAD_REQUIRED);
    }

    @Test
    void usesIndependentRuleForMissingSalaryWithAnExplicitContract() {
        var rule = new SalaryRule(money("4000", "EUR", Period.MONTHLY, Basis.GROSS, Contract.EMPLOYMENT), null,
                null, false, UnknownPolicy.EMERGENCY_ONLY, null, null, null);
        var policy = new Remuneration(null, null, null, null, List.of(rule));
        var salary = parse(null);
        assertThat(SalaryEligibility.evaluate(salary, policy, OFFLINE, Set.of(), Set.of(Contract.EMPLOYMENT))
                .finding().outcome()).isEqualTo(EMERGENCY_ONLY);
        assertThat(SalaryEligibility.evaluate(salary, policy, OFFLINE, Set.of(), Set.of(Contract.FREELANCE))
                .finding().outcome()).isEqualTo(ELIGIBLE);
    }

    @Test
    void dailyRateUsesExplicitMonthlyDaysWithoutComparingAProjectBudget() {
        var reference = money("9000", "PLN", Period.MONTHLY, Basis.INVOICE, Contract.FREELANCE);
        var rule = new SalaryRule(reference, null, Vat.EXCLUDED, false, null, null, decimal("18"), false);
        var daily = evaluate(parse("500 PLN per day freelance invoice excluding VAT"), OFFLINE, rule).comparisons().getFirst();
        assertThat(daily.minimum()).isEqualByComparingTo("9000");
        assertThat(daily.monthlyDays()).isEqualByComparingTo("18");
        assertThat(daily.finding().outcome()).isEqualTo(ELIGIBLE);
        assertThat(evaluate(parse("Fixed budget: 12000 PLN freelance invoice excluding VAT"), OFFLINE, rule).finding().reason())
                .isEqualTo(SALARY_INCOMPARABLE);
    }

    @Test
    void acceptedIncomparabilityIsAnExceptionAndLeavesTheMinimumUnverified() {
        var minimum = money("9000", "PLN", Period.MONTHLY, Basis.GROSS, Contract.EMPLOYMENT);
        var accepted = new SalaryRule(minimum, null, null, false, UnknownPolicy.ACCEPT, null, null, false);
        var incomparable = parse("10000 PLN net per month - Permanent");
        var exception = evaluate(incomparable, OFFLINE, accepted);
        assertThat(exception.finding()).isEqualTo(new Eligibility.Finding(Eligibility.Dimension.SALARY, ELIGIBLE,
                Eligibility.EvidenceStatus.OWNER_EXCEPTION, SALARY_INCOMPARABLE, null));
        assertThat(exception.comparisons()).singleElement().satisfies(comparison -> {
            assertThat(comparison.appliedMinimum()).isNull();
            assertThat(comparison.targetMet()).isNull();
        });
        var review = evaluate(incomparable, OFFLINE,
                new SalaryRule(minimum, null, null, false, UnknownPolicy.EXCLUDE, null, null, false));
        assertThat(review.finding().reason()).isEqualTo(SALARY_INCOMPARABLE);
        assertThat(review.finding().outcome()).isEqualTo(REVIEW_REQUIRED);
        assertThat(review.finding().status()).isEqualTo(Eligibility.EvidenceStatus.INCOMPARABLE);
        var below = evaluate(parse("8000 PLN gross per month UoP"), OFFLINE, accepted).finding();
        assertThat(below.outcome()).isEqualTo(EXCLUDED);
        assertThat(below.status()).isEqualTo(Eligibility.EvidenceStatus.CONFIRMED);
        assertThat(below.reason()).isEqualTo(SALARY_BELOW_MINIMUM);
        var verified = evaluate(parse("10000 PLN gross per month UoP"), OFFLINE, accepted).finding();
        assertThat(verified.status()).isEqualTo(Eligibility.EvidenceStatus.CONFIRMED);
        assertThat(verified.reason()).isEqualTo(SALARY_MINIMUM_MET);
    }

    @Test
    void convertsWithDatedSyntheticRatesAndReportsUnavailableOrStaleSnapshots() {
        var rule = rule("10000", "PLN", Period.MONTHLY, Basis.GROSS, Contract.EMPLOYMENT, null, false, null, false);
        var quarterly = parse("EUR 3000–4000 gross per month UoP");
        assertThat(evaluate(quarterly, OFFLINE, rule).finding().reason()).isEqualTo(SALARY_RATE_UNAVAILABLE);
        var future = new ExchangeRates("future", DATE.plusDays(1), "PLN", Map.of("EUR", decimal("4")));
        assertThat(evaluate(quarterly, new EligibilityEvaluator.Context(DATE, future, 3), rule).finding().reason())
                .isEqualTo(SALARY_RATE_STALE);
        var rates = new ExchangeRates("fixture rates", DATE.minusDays(3), "PLN", Map.of("EUR", decimal("4.25"), "USD", decimal("4")));
        var context = new EligibilityEvaluator.Context(DATE, rates, 3);
        var compared = evaluate(quarterly, context, rule).comparisons().getFirst();
        assertThat(compared.minimum()).isEqualByComparingTo("12750");
        assertThat(compared.rateSource()).isEqualTo("fixture rates");
        assertThat(compared.rateDate()).isEqualTo(DATE.minusDays(3));
        assertThat(evaluate(quarterly, new EligibilityEvaluator.Context(DATE, rates, 2), rule).finding().reason())
                .isEqualTo(SALARY_RATE_STALE);
        assertThat(evaluate(parse("GBP 3000 gross per month UoP"), context, rule).finding().reason())
                .isEqualTo(SALARY_RATE_UNAVAILABLE);
    }

    @Test
    void incompleteEmployerPayDoesNotHideLabeledSalary() {
        var component = new SourceMetadata.Compensation(SourceMetadata.CompensationKind.SALARY, "Salary", null,
                new SourceMetadata.Pay(null, null, null, null, null));
        var posting = new SourceMetadata.EmployerPosting("board", "ats", null, null, null, null, null,
                null, null, List.of(component), null);
        var offer = JobOfferRecord.builder().sourceMetadata(SourceMetadata.reported(null, null, null, null, null)
                .withEmployerPosting(posting)).rawDescription("Salary: 12000 PLN gross per month UoP").build();
        var parsed = RemunerationParser.parse(offer);
        assertThat(parsed.status()).isEqualTo(RemunerationParser.Status.PARSED);
        assertThat(parsed.alternatives().getFirst().source()).isEqualTo(RemunerationParser.Source.LABELED_DESCRIPTION);
    }

    @Test
    void supplementsOnlyMatchingAmounts() {
        var offer = JobOfferRecord.builder().rawSalary(Map.of("salaryMin", "10000"))
                .salaryRange("10000-15000 PLN brutto miesięcznie UoP").build();
        assertThat(RemunerationParser.parse(offer).status()).isEqualTo(RemunerationParser.Status.PARSED);
        var unrelated = JobOfferRecord.builder().rawSalary(Map.of("salaryMin", "10000"))
                .salaryRange("gross per month UoP").build();
        assertThat(RemunerationParser.parse(unrelated).alternatives().getFirst().basis()).isNull();
    }

    @Test
    void estimatesAndUnknownUnitsDoNotConfirmMonthlyMinimum() {
        var rule = rule("10000", "PLN", Period.MONTHLY, Basis.GROSS, Contract.EMPLOYMENT, null, false, null, false);
        var indeed = JobOfferRecord.builder().sourcePlatform("INDEED")
                .rawDescription("Estimated salary: 10-15k PLN gross per month UoP").build();
        var estimate = RemunerationParser.parse(indeed);
        assertThat(estimate.alternatives().getFirst().estimated()).isTrue();
        assertThat(evaluate(estimate, OFFLINE, rule).finding().reason()).isEqualTo(SALARY_INCOMPARABLE);
        var nfj = JobOfferRecord.builder().sourcePlatform("NO_FLUFF_JOBS")
                .salaryRange("10-15k PLN miesięcznie UoP / B2B 12-18k PLN netto + VAT miesięcznie").build();
        var alternatives = RemunerationParser.parse(nfj);
        assertThat(alternatives.alternatives().getFirst().basis()).isNull();
        assertThat(alternatives.alternatives().getLast().vat()).isEqualTo(Vat.EXCLUDED);
        assertThat(evaluate(alternatives, OFFLINE, rule).finding().outcome()).isEqualTo(REVIEW_REQUIRED);
        assertThat(parse("$10-15k gross per month UoP").alternatives().getFirst().currency()).isNull();
        assertThat(evaluate(parse("3000 PLN gross per week UoP"), OFFLINE, rule).finding().reason())
                .isEqualTo(SALARY_INCOMPARABLE);
        assertThat(parse("1;2;3;4;5").status()).isEqualTo(RemunerationParser.Status.INVALID);
        assertThat(parse("1".repeat(961)).status()).isEqualTo(RemunerationParser.Status.INVALID);
    }

    @Test
    void readsHistoricalRangeWithoutEstimateOrProjectHours() throws Exception {
        var mapper = new ObjectMapper();
        var json = mapper.readTree("""
                {"minimum":9000,"maximum":11000,"currency":"PLN","period":"MONTHLY","basis":"GROSS",
                 "contract":"EMPLOYMENT","vat":null,"source":"PROVIDER_FIELDS","original":null,
                 "workload":{"kind":"UNKNOWN","fraction":null,"hoursPerWeek":null}}
                """);
        var range = mapper.treeToValue(json, RemunerationParser.Range.class);
        assertThat(range.estimated()).isNull();
        assertThat(mapper.readTree(mapper.writeValueAsString(range))).isEqualTo(json);
    }

    @Test
    void keepsEmployerSourceAndRejectsConflictingEvidence() {
        var component = new SourceMetadata.Compensation(SourceMetadata.CompensationKind.SALARY, "Salary", "month",
                new SourceMetadata.Pay(decimal("10000"), decimal("15000"), "PLN", "month", "UoP"));
        var posting = new SourceMetadata.EmployerPosting("board", "ats", null, null, null, null, null,
                null, null, List.of(component), "10-15k PLN brutto miesięcznie UoP");
        var offer = JobOfferRecord.builder().sourceMetadata(SourceMetadata.reported(null, null, null, null, null)
                .withEmployerPosting(posting)).build();
        var parsed = RemunerationParser.parse(offer);
        assertThat(parsed.status()).isEqualTo(RemunerationParser.Status.PARSED);
        assertThat(parsed.alternatives().getFirst().source()).isEqualTo(RemunerationParser.Source.EMPLOYER_COMPENSATION);
        for (String conflicting : List.of("10-15k PLN netto", "10-15k EUR", "11-15k PLN", "10-15k PLN rocznie")) {
            assertThat(RemunerationParser.parse(offer.withRawDescription("Salary: " + conflicting)).status())
                    .as(conflicting).isEqualTo(RemunerationParser.Status.INVALID);
        }
    }

    @Test
    void preservesOneSidedProviderRangeAndEstimateFromDescription() {
        var offer = JobOfferRecord.builder().rawSalary(Map.of("salaryMax", "15000", "salaryCurrency", "PLN"))
                .salaryRange("15000 PLN").rawDescription("Szacowane wynagrodzenie: do 15000 PLN brutto miesięcznie UoP").build();
        var parsed = RemunerationParser.parse(offer);
        assertThat(parsed.status()).isEqualTo(RemunerationParser.Status.PARTIAL);
        var range = parsed.alternatives().getFirst();
        assertThat(range.minimum()).isNull();
        assertThat(range.estimated()).isTrue();
        assertThat(range.basis()).isEqualTo(Basis.GROSS);
    }

    @Test
    void doesNotBorrowTaxOrWorkloadFromConflictingFields() {
        var offer = JobOfferRecord.builder().rawSalary(Map.of("salaryMin", "10000", "salaryMax", "15000",
                "salaryContract", "B2B", "salaryBasis", "invoice", "salaryVat", "excluded"))
                .salaryRange("10-15k PLN monthly B2B including VAT").build();
        assertThat(RemunerationParser.parse(offer).status()).isEqualTo(RemunerationParser.Status.INVALID);
        var half = offer.withSalaryRange("10-15k PLN monthly B2B 0.5 FTE");
        var repeated = RemunerationParser.parse(half.withRawDescription("Salary: 10-15k PLN monthly B2B"));
        assertThat(repeated.status()).isEqualTo(RemunerationParser.Status.PARSED);
        assertThat(repeated.alternatives().getFirst().workload().fraction()).isEqualByComparingTo("0.5");
        assertThat(RemunerationParser.parse(half.withRawDescription("Full-time")).status())
                .isEqualTo(RemunerationParser.Status.INVALID);
    }

    private static RemunerationParser.Parsed parse(String amount) {
        return RemunerationParser.parse(JobOfferRecord.builder().salaryRange(amount).build());
    }

    private static SalaryEligibility.Assessment evaluate(RemunerationParser.Parsed parsed, EligibilityEvaluator.Context context,
                                                         SalaryRule... rules) {
        return SalaryEligibility.evaluate(parsed, new Remuneration(null, null, null, null, List.of(rules)), context, Set.of(), Set.of());
    }

    private static SalaryRule rule(String amount, String currency, Period period, Basis basis, Contract contract,
                                   Vat vat, boolean emergency, String hours, boolean prorate) {
        return new SalaryRule(money(amount, currency, period, basis, contract), null, vat, emergency, null,
                hours == null ? null : decimal(hours), null, prorate);
    }

    private static Money money(String amount, String currency, Period period, Basis basis, Contract contract) {
        return new Money(decimal(amount), currency, period, basis, contract);
    }

    private static BigDecimal decimal(String value) { return new BigDecimal(value); }
}
