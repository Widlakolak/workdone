package com.workdone.backend.joboffer.eligibility;

import com.workdone.backend.configuration.Preferences.Basis;
import com.workdone.backend.configuration.Preferences.Contract;
import com.workdone.backend.configuration.Preferences.Money;
import com.workdone.backend.configuration.Preferences.Period;
import com.workdone.backend.configuration.Preferences.Remuneration;
import com.workdone.backend.configuration.Preferences.SalaryRule;
import com.workdone.backend.configuration.Preferences.UnknownPolicy;
import com.workdone.backend.joboffer.eligibility.EligibilityEvaluator.Context;
import com.workdone.backend.joboffer.eligibility.RemunerationParser.Parsed;
import com.workdone.backend.joboffer.eligibility.RemunerationParser.Range;
import com.workdone.backend.joboffer.eligibility.RemunerationParser.Status;
import com.workdone.backend.joboffer.eligibility.RemunerationParser.WorkloadKind;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import static com.workdone.backend.joboffer.eligibility.Eligibility.*;
import static com.workdone.backend.joboffer.eligibility.Eligibility.Dimension.SALARY;
import static com.workdone.backend.joboffer.eligibility.Eligibility.Outcome.*;
import static com.workdone.backend.joboffer.eligibility.Eligibility.Reason.*;

public final class SalaryEligibility {
    private static final MathContext MATH = MathContext.DECIMAL128;
    private static final BigDecimal MONTHS = BigDecimal.valueOf(12);

    private SalaryEligibility() {}

    public record Comparison(int alternative, Finding finding, BigDecimal minimum, BigDecimal maximum, String currency,
                             Period period, BigDecimal appliedMinimum, BigDecimal appliedTarget, Boolean targetMet,
                             BigDecimal monthlyHours, BigDecimal monthlyDays, BigDecimal workloadFraction,
                             String rateSource, LocalDate rateDate) {}
    record Assessment(Finding finding, List<Comparison> comparisons) {}
    private record Normalized(BigDecimal minimum, BigDecimal maximum, BigDecimal threshold, BigDecimal target,
                              BigDecimal monthlyHours, BigDecimal monthlyDays, BigDecimal workloadFraction,
                              String rateSource, LocalDate rateDate, Reason error) {}

    static Assessment evaluate(Parsed parsed, Remuneration policy, Context context, Set<Contract> excludedContracts,
                               Set<Contract> reportedContracts) {
        var unknownPolicy = policy == null ? null : policy.unknown();
        var rules = policy == null ? List.<SalaryRule>of() : policy.effectiveRules();
        if (parsed.status() == Status.MISSING) {
            var applicable = rules.stream().filter(rule -> reportedContracts.contains(rule.key().contract())
                    && !excludedContracts.contains(rule.key().contract()))
                    .map(rule -> rule.unknown() == null ? unknownPolicy : rule.unknown()).distinct().toList();
            var missingPolicy = applicable.size() == 1 ? applicable.getFirst() : unknownPolicy;
            return new Assessment(unknown(SALARY, SALARY_MISSING, null, missingPolicy, ELIGIBLE), List.of());
        }
        if (parsed.status() == Status.INVALID) {
            return new Assessment(new Finding(SALARY, REVIEW_REQUIRED, EvidenceStatus.CONTRADICTORY, SALARY_INVALID, null), List.of());
        }
        if (rules.isEmpty()) return new Assessment(confirmed(SALARY, ELIGIBLE, SALARY_NO_APPLICABLE_RULE, null), List.of());
        var knownContracts = new HashSet<>(reportedContracts);
        parsed.alternatives().stream().map(Range::contract).filter(Objects::nonNull).forEach(knownContracts::add);
        knownContracts.removeAll(excludedContracts);
        boolean relevantRules = rules.stream().anyMatch(rule -> knownContracts.contains(rule.key().contract()));
        var comparisons = new ArrayList<Comparison>();
        for (int alternative = 0; alternative < parsed.alternatives().size(); alternative++) {
            var range = parsed.alternatives().get(alternative);
            if (range.contract() != null && excludedContracts.contains(range.contract())) continue;
            if (range.contract() == null || Boolean.TRUE.equals(range.estimated())) {
                comparisons.add(comparison(alternative, incomparable(SALARY_INCOMPARABLE)));
                continue;
            }
            var applicable = rules.stream().filter(r -> r.key().contract() == range.contract()).toList();
            if (applicable.isEmpty()) {
                comparisons.add(comparison(alternative, relevantRules ? incomparable(SALARY_INCOMPARABLE)
                        : confirmed(SALARY, ELIGIBLE, SALARY_NO_APPLICABLE_RULE, null)));
                continue;
            }

            var comparable = applicable.stream().filter(r -> r.key().basis() == range.basis())
                    .filter(r -> r.key().period() == range.period()).findFirst();
            if (comparable.isEmpty() && range.period() != Period.FIXED_PROJECT) {
                comparable = applicable.stream().filter(r -> r.key().basis() == range.basis())
                        .filter(r -> r.key().period() == Period.MONTHLY).findFirst();
            }
            if (comparable.isEmpty()) {
                var policies = applicable.stream().map(rule -> rule.unknown() == null ? unknownPolicy : rule.unknown()).distinct().toList();
                comparisons.add(comparison(alternative, incomparable(SALARY_INCOMPARABLE,
                        policies.size() == 1 ? policies.getFirst() : unknownPolicy)));
            } else {
                comparisons.add(compare(alternative, range, comparable.orElseThrow(), context, unknownPolicy));
            }
        }
        var best = comparisons.stream().map(Comparison::finding).min(Comparator.comparing(Finding::outcome)
                        .thenComparing(finding -> finding.status() != EvidenceStatus.CONFIRMED)
                        .thenComparingInt(finding -> switch (finding.reason()) {
                            case SALARY_TARGET_MET -> 0;
                            case SALARY_MINIMUM_MET, SALARY_UPPER_BOUND_MISSING -> 1;
                            case SALARY_INCOMPARABLE, SALARY_NO_APPLICABLE_RULE -> 3;
                            default -> 2;
                        }))
                .orElseGet(() -> confirmed(SALARY, ELIGIBLE, SALARY_NO_APPLICABLE_RULE, null));
        return new Assessment(best, List.copyOf(comparisons));
    }

    private static Comparison compare(int alternative, Range range, SalaryRule rule, Context context, UnknownPolicy defaultUnknown) {
        Money reference = rule.minimum() == null ? rule.target() : rule.minimum();
        var values = normalize(range, rule, reference, context);
        if (values.error != null) {
            var policy = rule.unknown() == null ? defaultUnknown : rule.unknown();
            return comparison(alternative, incomparable(values.error, policy));
        }
        Finding finding;
        boolean targetMet = values.target != null && values.minimum != null && values.minimum.compareTo(values.target) >= 0;
        if (values.threshold == null || values.minimum != null && values.minimum.compareTo(values.threshold) >= 0) {
            finding = confirmed(SALARY, ELIGIBLE, targetMet ? SALARY_TARGET_MET
                    : values.threshold != null ? values.maximum == null ? SALARY_UPPER_BOUND_MISSING : SALARY_MINIMUM_MET
                    : SALARY_NO_APPLICABLE_RULE, null);
        } else if (values.maximum != null && values.maximum.compareTo(values.threshold) < 0) {
            boolean emergency = Boolean.TRUE.equals(rule.emergencyBelowMinimum());
            finding = new Finding(SALARY, emergency ? EMERGENCY_ONLY : EXCLUDED,
                    emergency ? EvidenceStatus.OWNER_EXCEPTION : EvidenceStatus.CONFIRMED, SALARY_BELOW_MINIMUM, null);
        } else if (values.minimum == null || values.maximum == null) {
            finding = unknown(SALARY, values.minimum == null ? SALARY_LOWER_BOUND_MISSING : SALARY_UPPER_BOUND_MISSING,
                    null, rule.unknown() == null ? defaultUnknown : rule.unknown(), REVIEW_REQUIRED);
        } else {
            finding = confirmed(SALARY, REVIEW_REQUIRED, SALARY_RANGE_CROSSES_MINIMUM, null);
        }
        return new Comparison(alternative, finding, values.minimum, values.maximum, reference.currency(), reference.period(),
                values.threshold, values.target, values.target == null || values.minimum == null ? null : targetMet,
                values.monthlyHours, values.monthlyDays, values.workloadFraction, values.rateSource, values.rateDate);
    }

    private static Normalized normalize(Range range, SalaryRule rule, Money reference, Context context) {
        if (range.contract() != reference.contract() || range.basis() != reference.basis()
                || range.currency() == null || range.period() == null
                || reference.basis() == Basis.INVOICE && (range.vat() == null || rule.vat() == null || range.vat() != rule.vat())) {
            return failed(SALARY_INCOMPARABLE);
        }
        var min = range.minimum();
        var max = range.maximum();
        var threshold = rule.minimum() == null ? null : rule.minimum().amount();
        var target = rule.target() == null ? null : rule.target().amount();
        BigDecimal fraction = null;
        if (reference.period() == Period.MONTHLY && Boolean.TRUE.equals(rule.proratePartTime())) {
            if (range.workload().kind() == WorkloadKind.PART_TIME) {
                fraction = range.workload().fraction();
                if (fraction == null) return failed(SALARY_WORKLOAD_REQUIRED);
                threshold = multiply(threshold, fraction);
                target = multiply(target, fraction);
            } else if (range.workload().kind() == WorkloadKind.UNKNOWN && range.workload().fraction() != null) {
                return failed(SALARY_WORKLOAD_REQUIRED);
            }
        }

        BigDecimal monthlyHours = null;
        BigDecimal monthlyDays = null;
        if (range.period() != reference.period()) {
            if (reference.period() != Period.MONTHLY) return failed(SALARY_INCOMPARABLE);
            switch (range.period()) {
                case ANNUAL -> {
                    min = divide(min, MONTHS);
                    max = divide(max, MONTHS);
                }
                case HOURLY, DAILY -> {
                    var workload = range.period() == Period.HOURLY ? rule.monthlyHours() : rule.monthlyDays();
                    if (workload == null || range.workload().kind() == WorkloadKind.PART_TIME && fraction == null
                            || range.workload().kind() == WorkloadKind.UNKNOWN && range.workload().fraction() != null)
                        return failed(SALARY_WORKLOAD_REQUIRED);
                    if (fraction != null) workload = multiply(workload, fraction);
                    min = multiply(min, workload);
                    max = multiply(max, workload);
                    if (range.period() == Period.HOURLY) monthlyHours = workload;
                    else monthlyDays = workload;
                }
                default -> { return failed(SALARY_INCOMPARABLE); }
            }
        }

        String source = null;
        LocalDate date = null;
        if (!range.currency().equals(reference.currency())) {
            var rates = context.rates();
            if (rates == null || rates.price(range.currency()) == null || rates.price(reference.currency()) == null)
                return failed(SALARY_RATE_UNAVAILABLE);
            if (rates.effectiveDate().isAfter(context.asOf())
                    || rates.effectiveDate().isBefore(context.asOf().minusDays(context.maximumRateAgeDays())))
                return failed(SALARY_RATE_STALE);
            min = rates.convert(min, range.currency(), reference.currency());
            max = rates.convert(max, range.currency(), reference.currency());
            source = rates.source();
            date = rates.effectiveDate();
        }
        return new Normalized(min, max, threshold, target, monthlyHours, monthlyDays, fraction, source, date, null);
    }

    private static Normalized failed(Reason error) {
        return new Normalized(null, null, null, null, null, null, null, null, null, error);
    }

    private static Finding incomparable(Reason reason) {
        return new Finding(SALARY, REVIEW_REQUIRED, EvidenceStatus.INCOMPARABLE, reason, null);
    }

    private static Finding incomparable(Reason reason, UnknownPolicy policy) {
        var finding = unknown(SALARY, reason, null, policy, REVIEW_REQUIRED);
        return finding.status() == EvidenceStatus.OWNER_EXCEPTION ? finding
                : new Finding(SALARY, finding.outcome(), EvidenceStatus.INCOMPARABLE, reason, null);
    }

    private static Comparison comparison(int alternative, Finding finding) {
        return new Comparison(alternative, finding, null, null, null, null, null, null, null, null, null, null, null, null);
    }

    private static BigDecimal multiply(BigDecimal value, BigDecimal multiplier) {
        return value == null ? null : value.multiply(multiplier, MATH);
    }

    private static BigDecimal divide(BigDecimal value, BigDecimal divisor) {
        return value == null ? null : value.divide(divisor, MATH);
    }
}
