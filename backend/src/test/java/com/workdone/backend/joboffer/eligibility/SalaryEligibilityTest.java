package com.workdone.backend.joboffer.eligibility;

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
            "8.000 - 12.000 PLN gross per month | 8000 | 12000 | PLN | MONTHLY",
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
        assertThat(parse("8–12k PLN").status()).isEqualTo(RemunerationParser.Status.INVALID);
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
    void convertsWithDatedSyntheticRatesAndReportsUnavailableOrStaleSnapshots() {
        var rule = rule("10000", "PLN", Period.MONTHLY, Basis.GROSS, Contract.EMPLOYMENT, null, false, null, false);
        var quarterly = parse("EUR 3000–4000 gross per month UoP");
        assertThat(evaluate(quarterly, OFFLINE, rule).finding().reason()).isEqualTo(SALARY_RATE_UNAVAILABLE);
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
