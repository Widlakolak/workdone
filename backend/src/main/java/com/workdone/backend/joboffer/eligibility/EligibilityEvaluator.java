package com.workdone.backend.joboffer.eligibility;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.model.Opportunity;
import com.workdone.backend.configuration.Preferences.Contract;
import com.workdone.backend.configuration.Preferences.Route;
import com.workdone.backend.configuration.SearchProfile;

import java.time.LocalDate;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;

import static com.workdone.backend.joboffer.eligibility.Eligibility.*;
import static com.workdone.backend.joboffer.eligibility.Eligibility.Outcome.*;
import static com.workdone.backend.joboffer.eligibility.Eligibility.Reason.*;

public final class EligibilityEvaluator {
    private EligibilityEvaluator() {}

    public record Context(LocalDate asOf, ExchangeRates rates, int maximumRateAgeDays, Instant evaluatedAt) {
        public Context(LocalDate asOf, ExchangeRates rates, int maximumRateAgeDays) {
            this(asOf, rates, maximumRateAgeDays, asOf.atStartOfDay().toInstant(ZoneOffset.UTC));
        }

        public Context {
            Objects.requireNonNull(asOf);
            Objects.requireNonNull(evaluatedAt);
            if (maximumRateAgeDays < 0 || maximumRateAgeDays > 30) throw new IllegalArgumentException("Invalid maximum rate age");
        }
    }

    /** Evaluates a single effective profile. Scoring and notification systems are outside this calculation. */
    public static Result evaluate(JobOfferRecord offer, SearchProfile.Settings profile, Context context) {
        var preferences = profile.preferences();
        String description = OfferText.eligibilityText(offer.rawDescription());
        var work = Geography.parse(offer, description);
        var findings = new ArrayList<>(Geography.evaluate(work, preferences.location()));
        var title = OfferText.fold(OfferText.bounded(offer.title(), 240));
        var exclusions = profile.criteria().exclusions();
        if (exclusions != null) {
            exclusions.stream().filter(term -> OfferText.contains(title, OfferText.fold(term))).findFirst()
                    .ifPresent(term -> findings.add(confirmed(Dimension.PROFILE, EXCLUDED, TITLE_EXCLUDED, term)));
        }
        var requirements = RequirementEvidence.extract(offer, preferences.experience());
        findings.add(RequirementEvidence.evaluate(requirements, preferences.experience()));

        var remuneration = RemunerationParser.parse(offer, description);
        var operations = preferences.operations();
        var opportunity = offer.opportunity();
        var opportunityType = offer.opportunityType();
        var posting = offer.sourceMetadata() == null ? null : offer.sourceMetadata().employerPosting();
        if (posting != null && Boolean.FALSE.equals(posting.publiclyListed())) {
            findings.add(confirmed(Dimension.LISTING_AVAILABILITY, EXCLUDED, LISTING_UNAVAILABLE, null));
        }
        projectAccess(opportunity, context.evaluatedAt(), findings);
        var excludedContracts = EnumSet.noneOf(Contract.class);
        if (operations != null) {
            if (Boolean.FALSE.equals(operations.employment())) excludedContracts.add(Contract.EMPLOYMENT);
            if (Boolean.FALSE.equals(operations.freelance())) excludedContracts.add(Contract.FREELANCE);
        }
        if (!excludedContracts.isEmpty()) {
            var contracts = EnumSet.noneOf(Contract.class);
            contracts.addAll(RemunerationParser.contracts(offer));
            remuneration.alternatives().stream().map(RemunerationParser.Range::contract).filter(Objects::nonNull)
                    .forEach(contracts::add);
            boolean categoryExcluded = operations != null
                    && (opportunityType == Opportunity.Type.EMPLOYMENT && Boolean.FALSE.equals(operations.employment())
                    || opportunityType.freelance() && Boolean.FALSE.equals(operations.freelance()));
            if (categoryExcluded) {
                findings.add(confirmed(Dimension.CONTRACT, EXCLUDED, CONTRACT_EXCLUDED, opportunityType.name()));
            } else if (contracts.isEmpty()) {
                findings.add(unknown(Dimension.CONTRACT, CONTRACT_UNKNOWN, null, null, REVIEW_REQUIRED));
            } else if (excludedContracts.containsAll(contracts)) {
                findings.add(confirmed(Dimension.CONTRACT, EXCLUDED, CONTRACT_EXCLUDED, contracts.toString()));
            }
        }

        var salary = SalaryEligibility.evaluate(remuneration, preferences.remuneration(), context, excludedContracts, RemunerationParser.contracts(offer));
        findings.add(salary.finding());
        var outcome = outcome(findings);
        boolean emergency = findings.stream().anyMatch(f -> f.outcome() == EMERGENCY_ONLY);
        boolean review = findings.stream().anyMatch(f -> f.outcome() == REVIEW_REQUIRED
                || f.outcome() == EMERGENCY_ONLY && (f.status() == EvidenceStatus.MISSING || f.status() == EvidenceStatus.INCOMPARABLE));
        List<Route> routes = operations == null ? null : operations.notificationRoutes();
        return new Result(outcome, review, emergency, outcome != EXCLUDED,
                outcome == ELIGIBLE && (routes == null || routes.contains(Route.INSTANT)),
                List.copyOf(findings), work.facts(), requirements, remuneration, salary.comparisons(), opportunityType, opportunity,
                posting);
    }

    private static void projectAccess(Opportunity opportunity, Instant now, List<Finding> findings) {
        if (opportunity == null) return;
        var project = opportunity.project();
        var availability = opportunity.availabilityAt(now);
        if (availability == Opportunity.Availability.UNAVAILABLE) {
            findings.add(confirmed(Dimension.PROJECT_ACCESS, EXCLUDED, PROJECT_UNAVAILABLE, project.status()));
        } else if (opportunity.origin() == Opportunity.Origin.MARKETPLACE_CLASSIFIED
                && (availability != Opportunity.Availability.OPEN || opportunity.restrictsNotification())) {
            if (project != null && (Boolean.TRUE.equals(project.plusOnly()) || Boolean.TRUE.equals(project.personal()))) {
                findings.add(confirmed(Dimension.PROJECT_ACCESS, REVIEW_REQUIRED, PROJECT_ACCESS_RESTRICTED,
                        Boolean.TRUE.equals(project.personal()) ? "PERSONAL" : "PLUS"));
            } else {
                findings.add(unknown(Dimension.PROJECT_ACCESS, PROJECT_ACCESS_UNKNOWN,
                        project == null ? null : project.status(), null, REVIEW_REQUIRED));
            }
        }
    }
}
