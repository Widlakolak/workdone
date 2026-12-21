package com.workdone.backend.joboffer.matching;

import com.workdone.backend.configuration.Preferences;
import com.workdone.backend.joboffer.eligibility.Eligibility;
import com.workdone.backend.profile.domain.CandidateFact;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static com.workdone.backend.joboffer.eligibility.RequirementEvidence.Strength.REQUIRED;
import static com.workdone.backend.joboffer.matching.MatchingVocabulary.*;

public final class Qualification {
    public enum State { SUPPORTED, CONTRADICTED, UNKNOWN }
    public record Finding(String requirement, String reason, State state, double score, List<Integer> candidateEntries,
                          Integer minimumMonths, Integer maximumMonths) {}
    public record Component(double score, int supported, int contradicted, int unknown, boolean applicable,
                            boolean sufficientEvidence, double coverage) {}
    public record Result(Component skills, Component experience, Component role, Component seniority, Component transferable,
                         List<Finding> findings, boolean mandatoryUncertainty, boolean confirmedIncompatibility, double coverage) {
        public double matching() {
            return (35 * skills.score() + 25 * experience.score() + 20 * role.score()
                    + 10 * seniority.score() + 10 * transferable.score()) / 100;
        }
    }

    private record Rated(Finding finding, int weight, boolean mandatory, boolean exclusion) {
        Rated(Finding finding, int weight) { this(finding, weight, false, false); }

        static Rated requirement(Finding finding, boolean required, boolean hard) {
            return new Rated(finding, required ? 2 : 1, required, required && hard && finding.state() == State.CONTRADICTED);
        }

        boolean unresolved() { return mandatory && finding.state() != State.SUPPORTED; }
    }

    private Qualification() {}

    static Result evaluate(OfferRequirements requirements, ApprovedEvidence approved, Eligibility.Result eligibility,
                           Preferences.Experience policy, List<Role> relevantRoles, LocalDate asOf) {
        var skills = new ArrayList<Rated>();
        for (var item : requirements.skills()) {
            var result = matchSkill(item, approved);
            var rated = Rated.requirement(result, item.strength() == REQUIRED, true);
            // Keep the finding for auditing even if a stricter, mandatory single arm already implies the group.
            boolean redundant = item.alternatives().size() > 1 && requirements.skills().stream().anyMatch(single -> single.implies(item));
            skills.add(redundant ? new Rated(result, 0, rated.mandatory(), rated.exclusion()) : rated);
        }
        var experience = new ArrayList<Rated>();
        for (var item : requirements.experience()) {
            var outcome = experience(item, approved, relevantRoles, asOf, policy);
            experience.add(Rated.requirement(outcome, item.requirement().strength() == REQUIRED, false));
        }
        for (var item : requirements.languages())
            skills.add(Rated.requirement(language(item, approved), item.strength() == REQUIRED, true));
        for (var item : requirements.degrees()) {
            var result = degree(item, approved, relevantRoles, policy, asOf);
            skills.add(Rated.requirement(result, item.requirement().strength() == REQUIRED, false));
        }

        var role = role(relevantRoles, approved);
        var seniority = seniority(eligibility, requirements);
        var consumed = new HashSet<Integer>();
        for (var item : skills) consumed.addAll(item.finding().candidateEntries());
        for (var item : experience) consumed.addAll(item.finding().candidateEntries());
        role.forEach(item -> consumed.addAll(item.finding().candidateEntries()));
        var transfers = transferable(requirements, approved, consumed);

        var all = new ArrayList<Rated>();
        all.addAll(skills);
        all.addAll(experience);
        all.addAll(role);
        all.addAll(seniority);
        all.addAll(transfers);
        boolean uncertain = all.stream().anyMatch(Rated::unresolved) || !requirements.ambiguous().isEmpty();
        boolean incompatible = all.stream().anyMatch(Rated::exclusion);

        var s = component(skills);
        var e = component(experience);
        var r = component(role);
        var l = component(seniority);
        var t = component(transfers);
        double total = applicable(s, .35) + applicable(e, .25) + applicable(r, .20) + applicable(l, .10) + applicable(t, .10);
        double covered = s.coverage() * .35 + e.coverage() * .25 + r.coverage() * .20 + l.coverage() * .10 + t.coverage() * .10;
        return new Result(s, e, r, l, t, all.stream().map(Rated::finding).toList(), uncertain, incompatible,
                total == 0 ? 0 : Math.clamp(covered / total, 0, 100));
    }

    private static double applicable(Component value, double weight) { return value.applicable() ? weight : 0; }

    private static Component component(List<Rated> items) {
        int supported = 0;
        int contradicted = 0;
        int unknown = 0;
        int weight = 0;
        double score = 0;
        for (var value : items) {
            if (value.weight() == 0) continue;
            switch (value.finding().state()) {
                case SUPPORTED -> supported++;
                case CONTRADICTED -> contradicted++;
                case UNKNOWN -> unknown++;
            }
            weight += value.weight();
            score += value.finding().score() * value.weight();
        }
        if (weight == 0) return new Component(50, 0, 0, 0, false, false, 0);
        int known = supported + contradicted;
        return new Component(score / weight, supported, contradicted, unknown, true, known > 0, 100.0 * known / (known + unknown));
    }

    static Finding matchSkill(OfferRequirements.Skill item, ApprovedEvidence approved) {
        var alternatives = new ArrayList<Finding>();
        for (String needed : item.alternatives()) {
            var exact = approved.evidenceFor(needed);
            var negatives = exact.stream().filter(skill -> skill.context() == ApprovedEvidence.SkillContext.NEGATIVE).toList();
            if (!negatives.isEmpty()) {
                boolean contradictory = exact.size() != negatives.size();
                alternatives.add(finding(item.id(), contradictory ? "SKILL_EVIDENCE_CONFLICT" : "SKILL_INCOMPATIBLE",
                        contradictory ? State.UNKNOWN : State.CONTRADICTED, contradictory ? 50 : 0,
                        exact.stream().map(ApprovedEvidence.Skill::entry).distinct().toList()));
                continue;
            }
            var evidence = exact.stream().map(skill -> exact(item, skill)).max(order());
            if (evidence.isPresent()) {
                alternatives.add(evidence.orElseThrow());
                continue;
            }
            var related = approved.skills().stream().filter(skill -> skill.context() != ApprovedEvidence.SkillContext.NEGATIVE
                            && skill.context() != ApprovedEvidence.SkillContext.UNKNOWN && relatedSkill(needed, skill.technology()))
                    .findFirst();
            alternatives.add(related.map(skill -> finding(item.id(), "RELATED_SKILL", State.UNKNOWN, 50, List.of(skill.entry())))
                    .orElseGet(() -> finding(item.id(), "SKILL_UNKNOWN", State.UNKNOWN, 50, List.of())));
        }
        var best = alternatives.stream().max(order()).orElseThrow();
        if (alternatives.size() == 1 || best.state() == State.SUPPORTED) return best;
        var entries = alternatives.stream().flatMap(f -> f.candidateEntries().stream()).distinct().sorted().toList();
        return finding(item.id(), best.reason(), best.state(), best.score(), entries);
    }

    private static Comparator<Finding> order() {
        return Comparator.comparingInt((Finding finding) -> switch (finding.state()) {
            case SUPPORTED -> 2;
            case UNKNOWN -> 1;
            case CONTRADICTED -> 0;
        }).thenComparingDouble(Finding::score)
                .thenComparing(finding -> finding.reason().equals("SKILL_EVIDENCE_CONFLICT"));
    }

    private static Finding exact(OfferRequirements.Skill item, ApprovedEvidence.Skill entry) {
        var context = entry.context();
        if (item.commercial() && context != ApprovedEvidence.SkillContext.COMMERCIAL)
            return finding(item.id(), "COMMERCIAL_CONTEXT_MISSING", State.UNKNOWN, 50, List.of(entry.entry()));
        for (var demand : item.demands()) {
            boolean adequate = switch (demand) {
                case PROFESSIONAL -> context == ApprovedEvidence.SkillContext.COMMERCIAL
                        || context == ApprovedEvidence.SkillContext.PROFESSIONAL;
                case PRACTICAL -> entry.practice();
                case PRODUCTION, ADVANCED -> entry.practice() && demand.matches(entry.proficiency())
                        && !entry.proficiency().matches(".*\\b(?:not|no|without|nie|bez|brak)\\b.*");
            };
            if (!adequate) return finding(item.id(), "SKILL_" + demand + "_UNVERIFIED", State.UNKNOWN, 50, List.of(entry.entry()));
        }
        var state = context == ApprovedEvidence.SkillContext.UNKNOWN || item.strength() == REQUIRED && !entry.practice()
                ? State.UNKNOWN : State.SUPPORTED;
        return finding(item.id(), "SKILL_" + context.name(), state, switch (context) {
            case COMMERCIAL, PROFESSIONAL -> 100;
            case PRACTICAL -> 90;
            case SELF_REPORTED -> 70;
            case COURSE, EDUCATIONAL -> 60;
            case UNKNOWN -> 50;
            case NEGATIVE -> 0;
        }, List.of(entry.entry()));
    }

    static Finding experience(OfferRequirements.Experience item, ApprovedEvidence approved,
                                      List<Role> relevantRoles, LocalDate asOf, Preferences.Experience policy) {
        var scope = item.roles().isEmpty() ? relevantRoles : item.roles();
        if (Boolean.TRUE.equals(item.alternative()) && item.skills().isEmpty())
            return finding(item.id(), "SECOND_AREA_UNVERIFIED", State.UNKNOWN, 50, approved.roles().stream()
                    .filter(entry -> scope.contains(entry.role())).map(ApprovedEvidence.RoleEvidence::entry).distinct().toList());
        if (Boolean.TRUE.equals(item.alternative())) {
            return item.skills().stream().map(skill -> experience(item,
                    approved.duration(List.of(skill), scope, item.requirement().kind(), asOf, !item.roles().isEmpty()), policy))
                    .max(order()).orElseThrow();
        }
        var actual = approved.duration(item.skills(), scope, item.requirement().kind(), asOf, !item.roles().isEmpty());
        if (Boolean.TRUE.equals(item.requirement().equivalentExperienceAccepted()) && actual.minimum() == null
                && item.skills().isEmpty() && actual.entries().isEmpty()) {
            var projects = approved.roles().stream().filter(entry -> entry.source() == ApprovedEvidence.RoleSource.PROJECT
                    && scope.contains(entry.role())).map(ApprovedEvidence.RoleEvidence::entry).distinct().toList();
            return finding(item.id(), "EXPERIENCE_EQUIVALENCE_UNVERIFIED", State.UNKNOWN, 50, projects);
        }
        return experience(item, actual, policy);
    }

    private static Finding experience(OfferRequirements.Experience item, ApprovedEvidence.Duration actual,
                                      Preferences.Experience policy) {
        int wanted = item.requirement().minimumMonths();
        if (Boolean.TRUE.equals(item.requirement().equivalentExperienceAccepted())
                && (actual.minimum() == null || actual.minimum() < wanted))
            return new Finding(item.id(), "EXPERIENCE_EQUIVALENCE_UNVERIFIED", State.UNKNOWN, 50, actual.entries(),
                    actual.minimum(), actual.maximum());
        if (actual.minimum() == null)
            return new Finding(item.id(), actual.maximum() == null ? "EXPERIENCE_UNKNOWN" : "TECHNOLOGY_DURATION_UNVERIFIED",
                    State.UNKNOWN, 50, actual.entries(), null, actual.maximum());
        int minimum = actual.minimum();
        int maximum = actual.maximum();
        boolean satisfied = minimum >= wanted;
        int tolerance = policy == null || policy.experienceShortfallMonths() == null ? 0 : policy.experienceShortfallMonths();
        String reason = satisfied ? "EXPERIENCE_MET" : maximum >= wanted ? "EXPERIENCE_PRECISION_REVIEW"
                : wanted - minimum <= tolerance ? "EXPERIENCE_SHORTFALL_TOLERATED" : "EXPERIENCE_SHORTFALL";
        State state = satisfied ? State.SUPPORTED : maximum >= wanted ? State.UNKNOWN : State.CONTRADICTED;
        return new Finding(item.id(), reason, state, wanted == 0 ? 100 : Math.min(100, 100.0 * minimum / wanted),
                actual.entries(), minimum, maximum);
    }

    static Finding language(OfferRequirements.Language item, ApprovedEvidence approved) {
        if (item.alternatives().isEmpty()) return languageOption(item, approved);
        var options = java.util.stream.Stream.concat(java.util.stream.Stream.of(item), item.alternatives().stream())
                .map(option -> languageOption(option, approved)).toList();
        var best = options.stream().max(order()).orElseThrow();
        var refs = best.state() == State.SUPPORTED ? best.candidateEntries()
                : options.stream().flatMap(option -> option.candidateEntries().stream()).distinct().sorted().toList();
        return finding(item.id(), best.reason(), best.state(), best.score(), refs);
    }

    private static Finding languageOption(OfferRequirements.Language item, ApprovedEvidence approved) {
        var facts = approved.languages().stream().filter(fact -> fact.value().name().equals(item.language())).toList();
        if (item.description() != null)
            return finding(item.id(), "LANGUAGE_" + item.description(), State.UNKNOWN, 50,
                    facts.stream().map(ApprovedEvidence.Fact::entry).limit(8).toList());
        if (item.minimum() == CandidateFact.Proficiency.UNKNOWN) {
            if (facts.isEmpty()) return finding(item.id(), "LANGUAGE_KNOWLEDGE_UNKNOWN", State.UNKNOWN, 50, List.of());
            return finding(item.id(), "LANGUAGE_KNOWLEDGE_CONFIRMED", State.SUPPORTED, 100, List.of(facts.getFirst().entry()));
        }
        var evidence = facts.stream().filter(fact -> fact.value().proficiency() != CandidateFact.Proficiency.UNKNOWN).toList();
        if (evidence.isEmpty() || evidence.stream().map(fact -> fact.value().proficiency()).distinct().count() > 1)
            return finding(item.id(), "LANGUAGE_LEVEL_UNKNOWN", State.UNKNOWN, 50,
                    facts.stream().map(ApprovedEvidence.Fact::entry).limit(8).toList());
        var first = evidence.getFirst();
        if ((first.value().proficiency() == CandidateFact.Proficiency.NATIVE) != (item.minimum() == CandidateFact.Proficiency.NATIVE))
            return finding(item.id(), "LANGUAGE_NATIVE_UNVERIFIED", State.UNKNOWN, 50, List.of(first.entry()));
        boolean qualifies = first.value().proficiency().compareTo(item.minimum()) >= 0;
        return finding(item.id(), qualifies ? "LANGUAGE_LEVEL_MET" : "LANGUAGE_LEVEL_INCOMPATIBLE",
                qualifies ? State.SUPPORTED : State.CONTRADICTED, qualifies ? 100 : 0, List.of(first.entry()));
    }

    static Finding degree(OfferRequirements.Degree item, ApprovedEvidence approved, List<Role> roles,
                                  Preferences.Experience policy, LocalDate asOf) {
        var facts = approved.education().stream().filter(fact -> fact.value().degree() != null
                && fact.value().completion() == CandidateFact.Completion.COMPLETED
                && degreeRank(fact.value().degree()) >= (item.minimumLevel() == null ? 1 : item.minimumLevel())).toList();
        var matching = facts.stream().filter(e -> item.field() == null || !item.field().equals("related")
                && item.field().equals(OfferRequirements.fieldKey(e.value().field())))
                .filter(e -> !Boolean.TRUE.equals(item.engineer()) || OfferRequirements.pattern("inzynier|bachelor of engineering|beng").matcher(fold(e.value().field())).find())
                .filter(e -> approved.education().stream().noneMatch(other -> conflictingEducation(e.value(), other.value())))
                .findFirst();
        if (matching.isPresent()) return finding(item.id(), "DEGREE_MET", State.SUPPORTED, 100, List.of(matching.get().entry()));
        var entries = approved.education().stream().map(ApprovedEvidence.Fact::entry).toList();
        if (Boolean.TRUE.equals(item.requirement().equivalentExperienceAccepted())) {
            if (policy != null && policy.degreeSubstitution() == Preferences.DegreeSubstitution.EXCLUDE)
                return finding(item.id(), "DEGREE_SUBSTITUTION_DISABLED", State.UNKNOWN, 50, entries);
            if (item.substitute() != null) {
                var result = experience(item.substitute(), approved, roles, asOf, policy);
                boolean met = result.state() == State.SUPPORTED;
                return new Finding(item.id(), met ? "DEGREE_EQUIVALENT_EXPERIENCE_MET" : "DEGREE_EQUIVALENCE_UNVERIFIED",
                        met ? State.SUPPORTED : State.UNKNOWN, met ? 100 : 50, result.candidateEntries(),
                        result.minimumMonths(), result.maximumMonths());
            }
            return finding(item.id(), "DEGREE_EQUIVALENCE_UNVERIFIED", State.UNKNOWN, 50, entries);
        }
        if (!facts.isEmpty()) return finding(item.id(), "DEGREE_UNVERIFIED", State.UNKNOWN, 50, entries);
        // This describes only the documented degrees. It is not a hard exclusion of the person.
        if (!entries.isEmpty() && approved.education().stream().allMatch(e ->
                e.value().completion() == CandidateFact.Completion.COMPLETED
                        && e.value().degree() != null && degreeRank(e.value().degree()) > 0))
            return finding(item.id(), "DEGREE_LEVEL_INSUFFICIENT", State.CONTRADICTED, 0, entries);
        if (approved.education().stream().anyMatch(e -> e.value().completion() == CandidateFact.Completion.ONGOING))
            return finding(item.id(), "DEGREE_ONGOING", State.UNKNOWN, 50, entries);
        if (entries.isEmpty()) return finding(item.id(), "DEGREE_UNKNOWN", State.UNKNOWN, 50, entries);
        boolean incomplete = approved.education().stream().anyMatch(e -> e.value().completion() == CandidateFact.Completion.INCOMPLETE);
        return finding(item.id(), incomplete ? "DEGREE_INCOMPLETE" : "DEGREE_COMPLETION_UNKNOWN", State.UNKNOWN, 50, entries);
    }

    private static boolean conflictingEducation(CandidateFact.Education completed, CandidateFact.Education other) {
        return (other.completion() == CandidateFact.Completion.INCOMPLETE || other.completion() == CandidateFact.Completion.ONGOING)
                && completed.institution().equalsIgnoreCase(other.institution()) && completed.degree() == other.degree()
                && OfferRequirements.fieldKey(completed.field()).equals(OfferRequirements.fieldKey(other.field()))
                && java.util.Objects.equals(completed.start(), other.start());
    }

    private static int degreeRank(CandidateFact.Degree degree) {
        return switch (degree) {
            case OTHER -> 0;
            case BACHELOR -> 1;
            case MASTER -> 2;
            case DOCTORATE -> 3;
        };
    }

    private static List<Rated> role(List<Role> roles, ApprovedEvidence approved) {
        if (roles.isEmpty()) return List.of();
        var best = approved.roles().stream().filter(entry -> roles.contains(entry.role()))
                .min(Comparator.comparing(ApprovedEvidence.RoleEvidence::source));
        if (best.isPresent() && best.orElseThrow().source() != ApprovedEvidence.RoleSource.TRANSFER) {
            var entry = best.orElseThrow();
            var reason = switch (entry.source()) {
                case PROFESSIONAL -> "ROLE_EXACT";
                case PROJECT -> "ROLE_PROJECT";
                default -> "ROLE_PRACTICAL";
            };
            return List.of(new Rated(finding("role", reason, State.SUPPORTED,
                    entry.source() == ApprovedEvidence.RoleSource.PROFESSIONAL ? 100 : 90, List.of(entry.entry())), 1));
        }
        var related = approved.roles().stream().filter(entry -> entry.source() != ApprovedEvidence.RoleSource.TRANSFER
                && roles.stream().anyMatch(role -> relatedRole(role, entry.role())))
                .min(Comparator.comparing(ApprovedEvidence.RoleEvidence::source));
        if (related.isPresent()) {
            var entry = related.orElseThrow();
            return List.of(new Rated(finding("role", entry.source() == ApprovedEvidence.RoleSource.PROJECT
                    ? "ROLE_PROJECT_RELATED" : "ROLE_RELATED", State.SUPPORTED, 75, List.of(entry.entry())), 1));
        }
        if (best.isPresent()) return List.of(new Rated(finding("role", "ROLE_TRANSFERABLE", State.SUPPORTED, 65,
                List.of(best.orElseThrow().entry())), 1));
        return List.of(new Rated(finding("role", "ROLE_UNKNOWN", State.UNKNOWN, 50, List.of()), 1));
    }

    private static List<Rated> seniority(Eligibility.Result eligibility, OfferRequirements requirements) {
        if (requirements.seniority() == Preferences.Seniority.UNKNOWN && !requirements.seniorityConflict()
                && eligibility.requirements().seniorityAlternatives() == null) return List.of();
        return eligibility.findings().stream().filter(f -> f.dimension() == Eligibility.Dimension.SENIORITY)
                .findFirst().map(f -> List.of(new Rated(finding("seniority", f.reason().name(),
                        switch (f.reason()) {
                            case SENIORITY_EXCLUDED -> State.CONTRADICTED;
                            case SENIORITY_PREFERRED, SENIORITY_ACCEPTED, SENIORITY_CONDITIONAL -> State.SUPPORTED;
                            default -> State.UNKNOWN;
                        }, switch (f.reason()) {
                            case SENIORITY_EXCLUDED -> 0;
                            case SENIORITY_PREFERRED -> 100;
                            case SENIORITY_ACCEPTED -> 80;
                            default -> 50;
                        }, List.of()), 1))).orElseGet(List::of);
    }

    private static List<Rated> transferable(OfferRequirements requirements, ApprovedEvidence approved, Set<Integer> used) {
        var result = new ArrayList<Rated>();
        for (String tag : requirements.transfers()) {
            var kind = requirements.requiredTransfers().get(tag);
            boolean required = kind != null;
            var exact = approved.transfers().stream().filter(value -> value.tag().equals(tag))
                    .min(Comparator.comparing((ApprovedEvidence.Transfer value) -> !value.supports(kind))
                            .thenComparing(value -> used.contains(value.entry())));
            if (exact.isPresent()) {
                var task = exact.orElseThrow();
                int entry = task.entry();
                if (!task.supports(kind)) {
                    result.add(Rated.requirement(finding("transfer-" + tag, kind + "_CONTEXT_MISSING",
                            State.UNKNOWN, 50, List.of(entry)), true, false));
                    continue;
                }
                // A consumed fact can verify a mandatory condition without another scoring bonus.
                boolean fresh = used.add(entry);
                result.add(new Rated(finding("transfer-" + tag, fresh ? "TRANSFER_SUPPORTED" : "TRANSFER_ALREADY_USED",
                        State.SUPPORTED, 100, List.of(entry)), fresh ? (required ? 2 : 1) : 0, required, false));
                continue;
            }
            var related = approved.transfers().stream().filter(value -> !used.contains(value.entry())
                    && relatedTransfer(tag, value.tag())).findFirst();
            if (related.isPresent()) {
                int entry = related.orElseThrow().entry();
                used.add(entry);
                result.add(Rated.requirement(finding("transfer-" + tag, "TRANSFER_PARTIAL", State.UNKNOWN, 75, List.of(entry)), required, false));
                continue;
            }
            result.add(Rated.requirement(finding("transfer-" + tag, "TRANSFER_UNKNOWN", State.UNKNOWN, 50, List.of()), required, false));
        }
        return result;
    }

    private static boolean relatedTransfer(String first, String second) {
        var tests = Set.of("API_TESTING", "REGRESSION_TESTING");
        var data = Set.of("DATA_TRANSFORMATION", "SQL_REPORTING");
        var support = Set.of("APPLICATION_SUPPORT", "CONFIGURATION");
        return tests.contains(first) && tests.contains(second) || data.contains(first) && data.contains(second)
                || support.contains(first) && support.contains(second);
    }

    private static Finding finding(String ref, String reason, State state, double score, List<Integer> entries) {
        return new Finding(ref, reason, state, score, entries, null, null);
    }
}
