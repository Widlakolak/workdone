package com.workdone.backend.joboffer.matching;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.model.Opportunity;
import com.workdone.backend.configuration.Preferences;
import com.workdone.backend.configuration.SearchProfile;
import com.workdone.backend.joboffer.analysis.MatchingBand;
import com.workdone.backend.joboffer.eligibility.Eligibility;
import com.workdone.backend.joboffer.eligibility.EligibilityEvaluator;
import com.workdone.backend.joboffer.eligibility.ExchangeRates;
import com.workdone.backend.joboffer.ingestion.SearchContext;
import com.workdone.backend.joboffer.ingestion.SearchPlanner;
import com.workdone.backend.profile.storage.CandidateStore;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.Set;

import static com.workdone.backend.joboffer.eligibility.Eligibility.Outcome.*;
import static com.workdone.backend.joboffer.matching.AssessmentBatch.*;
import static com.workdone.backend.joboffer.matching.MatchingVocabulary.*;

public final class AssessmentEngine {
    public static final String VERSION = "structured-v1";
    private static final List<String> ORDER = List.of("ELIGIBILITY", "PERMITTED_BAND", "PRIORITY_SCORE",
            "MATCHING_SCORE", "EVIDENCE_COVERAGE", "PROFILE_PRIORITY", "PROFILE_KEY");
    private static final Set<Eligibility.Dimension> LOCATION = Set.of(Eligibility.Dimension.WORK_MODE, Eligibility.Dimension.GEOGRAPHY,
            Eligibility.Dimension.OFFICE, Eligibility.Dimension.RELOCATION, Eligibility.Dimension.TIME_ZONE);
    private static final Map<SearchProfile.Key, Set<Role>> PROFILE_ROLES = Map.of(
            SearchProfile.Key.JAVA_BACKEND, Set.of(Role.BACKEND_DEVELOPER),
            SearchProfile.Key.FULL_STACK, Set.of(Role.FULL_STACK_DEVELOPER, Role.FRONTEND_DEVELOPER),
            SearchProfile.Key.INTEGRATION_AUTOMATION, Set.of(Role.INTEGRATION_SPECIALIST, Role.AUTOMATION_SPECIALIST, Role.IMPLEMENTATION_SPECIALIST),
            SearchProfile.Key.QA_TESTING, Set.of(Role.QA_TESTER, Role.QA_AUTOMATION),
            SearchProfile.Key.DATA_ANALYST, Set.of(Role.DATA_ANALYST),
            SearchProfile.Key.TECHNICAL_SUPPORT, Set.of(Role.TECHNICAL_SUPPORT, Role.IMPLEMENTATION_SPECIALIST),
            SearchProfile.Key.FREELANCE_DEVELOPER, Set.of(Role.BACKEND_DEVELOPER, Role.FULL_STACK_DEVELOPER, Role.SOFTWARE_DEVELOPER,
                    Role.INTEGRATION_SPECIALIST, Role.FRONTEND_DEVELOPER, Role.AUTOMATION_SPECIALIST),
            SearchProfile.Key.AI_TRAINING_EVALUATION, Set.of(Role.AI_EVALUATION));
    private static final Comparator<Assessment> PRIMARY = Comparator
            .comparing((Assessment value) -> value.eligibility() != EXCLUDED).reversed()
            .thenComparing(Comparator.comparingInt(AssessmentEngine::bandRank).reversed())
            .thenComparing(Assessment::priorityScore, Comparator.nullsLast(Comparator.reverseOrder()))
            .thenComparing(Assessment::matchingScore, Comparator.nullsLast(Comparator.reverseOrder()))
            .thenComparingDouble(a -> a.qualification() == null ? 0 : -a.qualification().coverage())
            .thenComparing(Assessment::profilePriority)
            .thenComparing(a -> a.profile().name());

    @FunctionalInterface
    public interface SemanticSignal {
        OptionalDouble diagnostic(JobOfferRecord offer, int approvedVersion);
    }
    static final SemanticSignal UNAVAILABLE = (offer, version) -> OptionalDouble.empty();

    public record Profile(SearchProfile.Revision revision, SearchProfile.Settings settings) {}
    public record Context(int configurationRevision, Long configurationActivation, CandidateStore.Version candidate,
                          Long candidateActivation, Instant evaluatedAt, List<Profile> profiles, ExchangeRates rates) {
        public Context { profiles = List.copyOf(profiles); }
    }

    private final SemanticSignal semantics;

    public AssessmentEngine() { this(UNAVAILABLE); }
    AssessmentEngine(SemanticSignal semantics) { this.semantics = semantics; }

    public AssessmentBatch evaluate(JobOfferRecord offer, Context context) {
        var requirements = OfferRequirements.extract(offer);
        var asOf = context.evaluatedAt().atOffset(ZoneOffset.UTC).toLocalDate();
        var eligibilityContext = new EligibilityEvaluator.Context(asOf, context.rates(), 7);
        ApprovedEvidence candidate = null;
        var assessments = new ArrayList<Assessment>();
        for (var profile : context.profiles()) {
            if (!profile.settings().enabled() || !applicable(offer, requirements, profile)) continue;
            var eligibility = EligibilityEvaluator.evaluate(offer, profile.settings(), eligibilityContext);
            if (!eligibility.matchingAllowed()) {
                assessments.add(excluded(profile, eligibility, null));
                continue;
            }
            if (candidate == null) candidate = new ApprovedEvidence(context.candidate().entries());
            var orderedRoles = requirements.roles().stream().filter(roles(profile.settings())::contains).toList();
            var qualifications = Qualification.evaluate(requirements, candidate, eligibility, profile.settings().preferences().experience(),
                    orderedRoles.isEmpty() ? requirements.roles() : orderedRoles, asOf);
            if (qualifications.confirmedIncompatibility()) assessments.add(excluded(profile, eligibility, qualifications));
            else assessments.add(score(offer, context, profile, eligibility, qualifications));
        }
        var primary = assessments.stream().min(PRIMARY).orElse(null);
        Status status = primary == null ? Status.NO_APPLICABLE_PROFILE
                : primary.eligibility() == EXCLUDED ? Status.EXCLUDED : Status.RECOMMENDATION;
        return new AssessmentBatch(context.configurationRevision(), context.configurationActivation(), context.candidate().version(),
                context.candidateActivation(), context.evaluatedAt(), VERSION, MatchingVocabulary.VERSION,
                status, requirements, assessments, primary == null ? null : primary.profile(), ORDER,
                status == Status.RECOMMENDATION && semantics.diagnostic(offer, context.candidate().version()).isPresent());
    }

    static boolean applicable(JobOfferRecord offer, OfferRequirements evidence, Profile profile) {
        var key = profile.revision().key();
        var settings = profile.settings();
        var target = SearchPlanner.target(key, settings);
        var type = offer.opportunityType();
        boolean freelance = type.freelance() || type == Opportunity.Type.UNKNOWN
                && offer.sourceMetadata() != null && offer.sourceMetadata().employmentTypes() != null
                && offer.sourceMetadata().employmentTypes().stream().map(MatchingVocabulary::fold).anyMatch("freelance"::equals);
        if (target == null || freelance && target == SearchContext.Target.EMPLOYMENT
                || !freelance && target == SearchContext.Target.FREELANCE) return false;

        String title = fold(offer.title());
        var knownSkills = evidence.skills().stream().flatMap(req -> req.alternatives().stream()).distinct().toList();
        var criteria = settings.criteria();
        boolean constrained = matches(criteria.required(), title, knownSkills) || matches(criteria.preferred(), title, knownSkills);
        if (key == SearchProfile.Key.OTHER_INCOME) {
            return criteria.required() != null && !criteria.required().isEmpty()
                    ? criteria.required().stream().allMatch(label -> matches(List.of(label), title, knownSkills)) : constrained;
        }
        return evidence.roles().stream().anyMatch(roles(settings)::contains) || constrained || matches(criteria.keywords(), title, knownSkills);
    }

    private static List<Role> roles(SearchProfile.Settings settings) {
        return settings.roles().stream().flatMap(selected -> PROFILE_ROLES.getOrDefault(selected, Set.of()).stream()).distinct().toList();
    }

    private static boolean matches(List<String> labels, String title, List<String> requirements) {
        if (labels == null) return false;
        return labels.stream().anyMatch(label -> contains(title, fold(label))
                || MatchingVocabulary.skills(label).stream().anyMatch(requirements::contains));
    }

    private static Assessment excluded(Profile profile, Eligibility.Result eligibility, Qualification.Result qualifications) {
        var reasons = qualifications == null ? List.of("ELIGIBILITY_EXCLUDED") : List.of("CONFIRMED_INCOMPATIBILITY");
        return assessment(profile, eligibility, EXCLUDED, qualifications, null, null, null,
                new Restrictions(false, false, false, reasons));
    }

    private static Assessment score(JobOfferRecord offer, Context context, Profile profile, Eligibility.Result eligibility,
                                    Qualification.Result qualification) {
        double matching = qualification.matching();
        var priority = new Priority(matching, locationScore(eligibility, profile.settings().preferences().location()),
                salaryScore(eligibility), profileScore(profile.settings().priority()), freshness(offer.publishedAt(), context.evaluatedAt()));
        var outcome = eligibility.outcome() == ELIGIBLE && qualification.mandatoryUncertainty() ? REVIEW_REQUIRED : eligibility.outcome();
        var routes = profile.settings().preferences().operations() == null ? null : profile.settings().preferences().operations().notificationRoutes();
        boolean sourceAllows = offer.provenance() != JobOfferRecord.Provenance.MANUAL
                && (offer.opportunity() == null || !offer.opportunity().restrictsNotification())
                && (eligibility.employerPosting() == null || !Boolean.FALSE.equals(eligibility.employerPosting().publiclyListed()));
        boolean instantAllowed = outcome == ELIGIBLE && eligibility.instantAllowed() && allowed(routes, Preferences.Route.INSTANT) && sourceAllows;
        var band = band(priority.score(), matching, qualification.coverage(), instantAllowed, qualification.mandatoryUncertainty());
        var reasons = new ArrayList<String>();
        if (outcome != ELIGIBLE) reasons.add(outcome.name());
        if (qualification.mandatoryUncertainty()) reasons.add("MANDATORY_QUALIFICATION_UNRESOLVED");
        if (qualification.coverage() < 70) reasons.add("INSUFFICIENT_COVERAGE");
        if (!sourceAllows) reasons.add("SOURCE_NOTIFICATION_SUPPRESSED");
        if (!allowed(routes, Preferences.Route.INSTANT)) reasons.add("INSTANT_ROUTE_DISABLED");
        if (!allowed(routes, Preferences.Route.PENDING)) reasons.add("PENDING_ROUTE_DISABLED");
        if (!allowed(routes, Preferences.Route.DIGEST)) reasons.add("DIGEST_ROUTE_DISABLED");
        var restrictions = new Restrictions(band == MatchingBand.INSTANT,
                band == MatchingBand.INSTANT && allowed(routes, Preferences.Route.PENDING),
                sourceAllows && (band == MatchingBand.DIGEST || band == MatchingBand.INSTANT) && allowed(routes, Preferences.Route.DIGEST),
                reasons);
        return assessment(profile, eligibility, outcome, qualification, matching, priority, band, restrictions);
    }

    private static Assessment assessment(Profile profile, Eligibility.Result eligibility, Eligibility.Outcome outcome,
                                         Qualification.Result qualification, Double matching, Priority priority,
                                         MatchingBand band, Restrictions restrictions) {
        var findings = eligibility.findings().stream().map(f -> new Rule(f.dimension(), f.reason(), f.outcome(), f.status())).toList();
        var rates = eligibility.comparisons().stream().filter(c -> c.rateSource() != null)
                .map(c -> new ExchangeProvenance(c.rateSource(), c.rateDate())).distinct().limit(32).toList();
        return new Assessment(profile.revision().key(), profile.revision().id(), profile.revision().revision(),
                profile.settings().priority(), outcome, findings, qualification, matching, priority,
                priority == null ? null : priority.score(), band, restrictions, rates);
    }

    static MatchingBand band(double priority, double matching, double coverage, boolean instantAllowed, boolean unresolved) {
        if (priority >= 85 && matching >= 75 && coverage >= 70 && instantAllowed && !unresolved) return MatchingBand.INSTANT;
        if (priority >= 65) return MatchingBand.DIGEST;
        return priority >= 45 ? MatchingBand.TRACKING : MatchingBand.ARCHIVED;
    }

    private static int bandRank(Assessment a) {
        if (a.band() == null) return 0;
        return switch (a.band()) {
            case INSTANT -> 4;
            case DIGEST -> a.restrictions().digest() ? 3 : 2;
            case TRACKING -> 2;
            case ARCHIVED -> 1;
        };
    }

    private static boolean allowed(List<Preferences.Route> routes, Preferences.Route route) {
        return routes == null || routes.contains(route);
    }

    private static int locationScore(Eligibility.Result result, Preferences.Location policy) {
        var findings = result.findings().stream().filter(f -> LOCATION.contains(f.dimension())).toList();
        if (findings.stream().anyMatch(f -> f.outcome() == EMERGENCY_ONLY)) return 25;
        if (findings.isEmpty() || findings.stream().anyMatch(f -> f.outcome() == REVIEW_REQUIRED
                || f.status() != Eligibility.EvidenceStatus.CONFIRMED)) return 50;
        var modes = result.work().modes();
        if (modes.contains(Preferences.WorkMode.REMOTE)) return 100;
        if (modes.contains(Preferences.WorkMode.HYBRID) && policy != null
                && (policy.workModes() != null && policy.workModes().contains(Preferences.WorkMode.HYBRID)
                || policy.cities() != null && policy.cities().stream().anyMatch(city -> city.modes() != null
                    && city.modes().contains(Preferences.WorkMode.HYBRID)))) return 85;
        return 70;
    }

    private static int salaryScore(Eligibility.Result result) {
        return result.comparisons().stream().mapToInt(c -> {
            if (c.minimum() != null && c.maximum() != null && Boolean.TRUE.equals(c.targetMet())) return 100;
            return switch (c.finding().reason()) {
                case SALARY_MINIMUM_MET, SALARY_TARGET_MET -> c.minimum() != null && c.maximum() != null
                        && c.appliedMinimum() != null ? 75 : 50;
                case SALARY_BELOW_MINIMUM -> 0;
                default -> 50;
            };
        }).max().orElse(50);
    }

    private static int profileScore(Preferences.Priority priority) {
        return switch (priority) {
            case MAIN -> 100;
            case HIGH -> 85;
            case MEDIUM -> 65;
            case LOW -> 40;
        };
    }

    static int freshness(Instant published, Instant evaluated) {
        if (published == null || published.isAfter(evaluated)) return 50;
        var age = Duration.between(published, evaluated);
        if (age.compareTo(Duration.ofHours(24)) <= 0) return 100;
        if (age.compareTo(Duration.ofDays(3)) <= 0) return 85;
        if (age.compareTo(Duration.ofDays(7)) <= 0) return 60;
        return age.compareTo(Duration.ofDays(14)) <= 0 ? 30 : 10;
    }
}
