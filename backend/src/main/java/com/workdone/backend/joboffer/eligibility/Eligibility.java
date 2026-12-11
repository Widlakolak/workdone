package com.workdone.backend.joboffer.eligibility;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.workdone.backend.common.model.Opportunity;
import com.workdone.backend.common.model.SourceMetadata;
import com.workdone.backend.configuration.Preferences.UnknownPolicy;

import java.util.List;

public final class Eligibility {
    private Eligibility() {}

    public enum Outcome { ELIGIBLE, REVIEW_REQUIRED, EMERGENCY_ONLY, EXCLUDED }
    public enum Dimension { PROFILE, PROJECT_ACCESS, LISTING_AVAILABILITY, WORK_MODE, GEOGRAPHY, OFFICE, RELOCATION, TIME_ZONE, CONTRACT, SENIORITY, SALARY }
    public enum EvidenceStatus { CONFIRMED, MISSING, CONTRADICTORY, INCOMPARABLE, OWNER_EXCEPTION }

    public enum Reason {
        TITLE_EXCLUDED, PROJECT_UNAVAILABLE, PROJECT_ACCESS_RESTRICTED, PROJECT_ACCESS_UNKNOWN, LISTING_UNAVAILABLE, MODE_ALLOWED, MODE_EXCLUDED, MODE_EMERGENCY, MODE_UNKNOWN, MODE_CONFLICT,
        SCOPE_ALLOWED, SCOPE_EXCLUDED, SCOPE_UNKNOWN, SCOPE_CONFLICT, HOME_COUNTRY_UNKNOWN,
        COUNTRY_EXCLUDED, COUNTRY_EMERGENCY, OFFICE_LOCATION_UNKNOWN, OFFICE_CITY_EXCLUDED, OFFICE_CITY_EMERGENCY,
        OFFICE_DAYS_ALLOWED, OFFICE_DAYS_EXCEEDED, OFFICE_DAYS_CROSS_LIMIT, OFFICE_DAYS_UNKNOWN,
        OFFICE_DAYS_CONFLICT, OFFICE_PERIOD_INCOMPARABLE, OFFICE_UNIT_INCOMPARABLE,
        RELOCATION_EXCLUDED, RELOCATION_REVIEW, TIME_ZONE_REVIEW, TRAVEL_REVIEW,
        CONTRACT_EXCLUDED, CONTRACT_UNKNOWN, SENIORITY_ACCEPTED, SENIORITY_PREFERRED, SENIORITY_CONDITIONAL,
        SENIORITY_EXCLUDED, SENIORITY_UNKNOWN, SENIORITY_CONFLICT, SALARY_MISSING, SALARY_INVALID,
        SALARY_NO_APPLICABLE_RULE, SALARY_MINIMUM_MET, SALARY_TARGET_MET, SALARY_BELOW_MINIMUM,
        SALARY_RANGE_CROSSES_MINIMUM, SALARY_LOWER_BOUND_MISSING, SALARY_UPPER_BOUND_MISSING,
        SALARY_INCOMPARABLE, SALARY_WORKLOAD_REQUIRED, SALARY_RATE_UNAVAILABLE, SALARY_RATE_STALE
    }

    public record Finding(Dimension dimension, Outcome outcome, EvidenceStatus status, Reason reason, String evidence) {
        public Finding { evidence = evidence == null ? null : OfferText.bounded(evidence, 160); }
    }

    static Finding confirmed(Dimension dimension, Outcome outcome, Reason reason, String evidence) {
        return new Finding(dimension, outcome, EvidenceStatus.CONFIRMED, reason, evidence);
    }

    static Finding unknown(Dimension dimension, Reason reason, String evidence, UnknownPolicy policy, Outcome fallback) {
        if (policy == null || policy == UnknownPolicy.UNKNOWN)
            return new Finding(dimension, fallback, EvidenceStatus.MISSING, reason, evidence);
        return switch (policy) {
            case ACCEPT -> new Finding(dimension, Outcome.ELIGIBLE, EvidenceStatus.OWNER_EXCEPTION, reason, evidence);
            case EMERGENCY_ONLY -> new Finding(dimension, Outcome.EMERGENCY_ONLY, EvidenceStatus.MISSING, reason, evidence);
            case EXCLUDE -> new Finding(dimension, Outcome.REVIEW_REQUIRED, EvidenceStatus.MISSING, reason, evidence);
            case UNKNOWN -> throw new IllegalStateException();
        };
    }

    static Outcome outcome(List<Finding> findings) {
        return findings.stream().map(Finding::outcome).max(Outcome::compareTo).orElse(Outcome.ELIGIBLE);
    }

    public record Result(Outcome outcome, boolean reviewRequired, boolean emergencyRestricted, boolean matchingAllowed,
                         boolean instantAllowed, List<Finding> findings, Geography.Facts work,
                         RequirementEvidence requirements, RemunerationParser.Parsed salary,
                         List<SalaryEligibility.Comparison> comparisons, Opportunity.Type opportunityType,
                         Opportunity opportunity,
                         @JsonInclude(JsonInclude.Include.NON_NULL) SourceMetadata.EmployerPosting employerPosting) {}
}
