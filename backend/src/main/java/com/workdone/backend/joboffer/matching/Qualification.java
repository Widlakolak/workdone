package com.workdone.backend.joboffer.matching;

import com.workdone.backend.configuration.Preferences;
import com.workdone.backend.joboffer.eligibility.Eligibility;
import com.workdone.backend.joboffer.eligibility.RequirementEvidence;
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

    private record Rated(Finding finding, int weight, boolean mandatory, boolean material, boolean exclusion) {
        Rated(Finding finding, int weight) { this(finding, weight, false, false, false); }
    }

    private Qualification() {}

    static Result evaluate(OfferRequirements requirements, ApprovedEvidence approved, Eligibility.Result eligibility,
                           Preferences.Experience policy, List<Role> relevantRoles, LocalDate asOf) {
        var skills = new ArrayList<Rated>();
        for (var item : requirements.skills()) {
            Finding result = matchSkill(item, approved);
            boolean required = item.strength() == REQUIRED;
            skills.add(new Rated(result, required ? 2 : 1, required, required && result.state() != State.SUPPORTED,
                    required && result.state() == State.CONTRADICTED));
        }
        var experience = new ArrayList<Rated>();
        for (var item : requirements.experience()) {
            var req = item.requirement();
            var referenced = approved.duration(item.skills(), relevantRoles, req.kind(), asOf);
            var outcome = experience(item, referenced, policy);
            boolean required = req.strength() == REQUIRED;
            experience.add(new Rated(outcome, required ? 2 : 1, required,
                    required && outcome.state() != State.SUPPORTED && !outcome.reason().equals("EXPERIENCE_SHORTFALL_TOLERATED"), false));
        }
        for (var item : requirements.languages()) {
            var result = language(item, approved);
            boolean required = item.strength() == REQUIRED;
            skills.add(new Rated(result, required ? 2 : 1, required, required && result.state() != State.SUPPORTED,
                    required && result.state() == State.CONTRADICTED));
        }
        for (var item : requirements.degrees()) {
            var result = degree(item, approved, requirements, policy, asOf);
            boolean required = item.requirement().strength() == REQUIRED;
            skills.add(new Rated(result, required ? 2 : 1, required, required && result.state() != State.SUPPORTED, false));
        }

        var role = role(relevantRoles, approved);
        var seniority = seniority(eligibility, requirements);
        var consumed = new HashSet<Integer>();
        for (var item : skills) consumed.addAll(item.finding().candidateEntries());
        for (var item : experience) consumed.addAll(item.finding().candidateEntries());
        role.forEach(item -> consumed.addAll(item.finding().candidateEntries()));
        var transfers = transferable(requirements.transfers(), approved, consumed);

        var all = new ArrayList<Rated>();
        all.addAll(skills);
        all.addAll(experience);
        all.addAll(role);
        all.addAll(seniority);
        all.addAll(transfers);
        boolean uncertain = all.stream().anyMatch(a -> a.mandatory() && a.material()) || !requirements.ambiguous().isEmpty();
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
        if (items.isEmpty()) return new Component(50, 0, 0, 0, false, false, 0);
        int supported = 0;
        int contradicted = 0;
        int unknown = 0;
        int weight = 0;
        double score = 0;
        for (var value : items) {
            switch (value.finding().state()) {
                case SUPPORTED -> supported++;
                case CONTRADICTED -> contradicted++;
                case UNKNOWN -> unknown++;
            }
            weight += value.weight();
            score += value.finding().score() * value.weight();
        }
        int known = supported + contradicted;
        return new Component(score / weight, supported, contradicted, unknown, true, known > 0, 100.0 * known / items.size());
    }

    private static Finding matchSkill(OfferRequirements.Skill item, ApprovedEvidence approved) {
        var alternatives = new ArrayList<Finding>();
        for (String needed : item.alternatives()) {
            var exact = approved.skills().stream().filter(skill -> exactSkill(needed, skill.technology())).toList();
            var negatives = exact.stream().filter(skill -> skill.context() == ApprovedEvidence.SkillContext.NEGATIVE).toList();
            if (!negatives.isEmpty()) {
                boolean contradictory = exact.size() != negatives.size();
                alternatives.add(finding(item.id(), contradictory ? "SKILL_EVIDENCE_CONFLICT" : "SKILL_INCOMPATIBLE",
                        contradictory ? State.UNKNOWN : State.CONTRADICTED, contradictory ? 50 : 0,
                        negatives.stream().map(ApprovedEvidence.Skill::entry).distinct().limit(8).toList()));
                continue;
            }
            var evidence = exact.stream().map(skill -> exact(item, skill)).max(order());
            if (evidence.isPresent() && evidence.get().state() != State.UNKNOWN) {
                alternatives.add(evidence.orElseThrow());
                continue;
            }
            var related = approved.skills().stream().filter(skill -> skill.context() != ApprovedEvidence.SkillContext.NEGATIVE
                            && skill.context() != ApprovedEvidence.SkillContext.UNKNOWN && relatedSkill(needed, skill.technology()))
                    .findFirst();
            alternatives.add(evidence.orElseGet(() -> related.map(skill -> finding(item.id(), "RELATED_SKILL",
                            item.strength() == REQUIRED ? State.UNKNOWN : State.SUPPORTED, 50, List.of(skill.entry())))
                    .orElseGet(() -> finding(item.id(), "SKILL_UNKNOWN", State.UNKNOWN, 50, List.of()))));
        }
        return alternatives.stream().max(order()).orElseThrow();
    }

    private static Comparator<Finding> order() {
        return Comparator.comparingDouble(Finding::score).thenComparingInt(finding -> finding.state() == State.SUPPORTED ? 1 : 0);
    }

    private static Finding exact(OfferRequirements.Skill item, ApprovedEvidence.Skill entry) {
        var context = entry.context();
        if (item.commercial() && context != ApprovedEvidence.SkillContext.COMMERCIAL)
            return finding(item.id(), "COMMERCIAL_CONTEXT_MISSING", State.UNKNOWN, 50, List.of(entry.entry()));
        var state = context == ApprovedEvidence.SkillContext.UNKNOWN ? State.UNKNOWN : State.SUPPORTED;
        return finding(item.id(), "SKILL_" + context.name(), state, switch (context) {
            case COMMERCIAL, PROFESSIONAL -> 100;
            case PRACTICAL -> 90;
            case SELF_REPORTED -> 70;
            case COURSE, EDUCATIONAL -> 60;
            case UNKNOWN -> 50;
            case NEGATIVE -> 0;
        }, List.of(entry.entry()));
    }

    private static Finding experience(OfferRequirements.Experience item, ApprovedEvidence.Duration actual,
                                      Preferences.Experience policy) {
        int wanted = item.requirement().minimumMonths();
        if (Boolean.TRUE.equals(item.requirement().equivalentExperienceAccepted())
                && (actual.minimum() == null || actual.minimum() < wanted))
            return finding(item.id(), "EXPERIENCE_EQUIVALENCE_UNVERIFIED", State.UNKNOWN, 50, actual.entries());
        if (actual.minimum() == null) return finding(item.id(), "EXPERIENCE_UNKNOWN", State.UNKNOWN, 50, List.of());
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

    private static Finding language(OfferRequirements.Language item, ApprovedEvidence approved) {
        var facts = approved.languages().stream().filter(fact -> fact.value().name().equals(item.language())).toList();
        if (item.minimum() == CandidateFact.Proficiency.UNKNOWN) {
            if (facts.isEmpty()) return finding(item.id(), "LANGUAGE_KNOWLEDGE_UNKNOWN", State.UNKNOWN, 50, List.of());
            return finding(item.id(), "LANGUAGE_KNOWLEDGE_CONFIRMED", State.SUPPORTED, 100, List.of(facts.getFirst().entry()));
        }
        var evidence = facts.stream().filter(fact -> fact.value().proficiency() != CandidateFact.Proficiency.UNKNOWN).toList();
        if (evidence.isEmpty() || evidence.stream().map(fact -> fact.value().proficiency()).distinct().count() > 1)
            return finding(item.id(), "LANGUAGE_LEVEL_UNKNOWN", State.UNKNOWN, 50,
                    facts.stream().map(ApprovedEvidence.Fact::entry).limit(8).toList());
        var first = evidence.getFirst();
        boolean qualifies = first.value().proficiency().compareTo(item.minimum()) >= 0;
        return finding(item.id(), qualifies ? "LANGUAGE_LEVEL_MET" : "LANGUAGE_LEVEL_INCOMPATIBLE",
                qualifies ? State.SUPPORTED : State.CONTRADICTED, qualifies ? 100 : 0, List.of(first.entry()));
    }

    private static Finding degree(OfferRequirements.Degree item, ApprovedEvidence approved, OfferRequirements requirements,
                                  Preferences.Experience policy, LocalDate asOf) {
        var facts = approved.education().stream().filter(fact -> fact.value().degree() != null
                && fact.value().completion() == CandidateFact.Completion.COMPLETED
                && (item.minimumLevel() == null || degreeRank(fact.value().degree()) >= item.minimumLevel())).toList();
        if (!facts.isEmpty()) return finding(item.id(), "DEGREE_MET", State.SUPPORTED, 100, List.of(facts.getFirst().entry()));
        boolean equivalent = Boolean.TRUE.equals(item.requirement().equivalentExperienceAccepted())
                && (policy == null || policy.degreeSubstitution() != Preferences.DegreeSubstitution.EXCLUDE);
        if (equivalent) {
            var duration = approved.duration(List.of(), requirements.roles(), RequirementEvidence.ExperienceKind.PROFESSIONAL, asOf);
            int required = requirements.experience().stream().filter(value -> value.requirement().strength() == REQUIRED)
                    .mapToInt(value -> value.requirement().minimumMonths()).max().orElse(0);
            if (required > 0 && duration.minimum() != null && duration.minimum() >= required)
                return finding(item.id(), "DEGREE_EQUIVALENT_EXPERIENCE_MET", State.SUPPORTED, 100, duration.entries());
        }
        return finding(item.id(), equivalent ? "DEGREE_EQUIVALENCE_UNVERIFIED" : "DEGREE_UNKNOWN", State.UNKNOWN, 50, List.of());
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
        var exact = approved.roles().stream().filter(entry -> roles.contains(entry.role())).findFirst();
        if (exact.isPresent()) return List.of(new Rated(finding("role", "ROLE_EXACT", State.SUPPORTED, 100, List.of(exact.get().entry())), 1));
        var related = approved.roles().stream().filter(entry -> roles.stream().anyMatch(role -> relatedRole(role, entry.role()))).findFirst();
        if (related.isPresent()) return List.of(new Rated(finding("role", "ROLE_RELATED", State.SUPPORTED, 75, List.of(related.get().entry())), 1));
        var transferable = approved.transfers().stream().filter(entry -> roles.stream().anyMatch(role -> supportsRole(role, entry.tag()))).findFirst();
        if (transferable.isPresent()) return List.of(new Rated(finding("role", "ROLE_TRANSFERABLE", State.SUPPORTED, 50,
                List.of(transferable.get().entry())), 1));
        return List.of(new Rated(finding("role", approved.roles().isEmpty() ? "ROLE_UNKNOWN" : "ROLE_UNRELATED",
                approved.roles().isEmpty() ? State.UNKNOWN : State.CONTRADICTED, approved.roles().isEmpty() ? 50 : 0, List.of()), 1));
    }

    private static boolean supportsRole(Role role, String tag) {
        return switch (role) {
            case INTEGRATION_SPECIALIST -> tag.equals("API_TESTING") || tag.equals("DATA_TRANSFORMATION");
            case DATA_ANALYST -> tag.equals("SQL_REPORTING");
            case QA_TESTER, QA_AUTOMATION -> tag.equals("REGRESSION_TESTING");
            case TECHNICAL_SUPPORT -> tag.equals("APPLICATION_SUPPORT");
            case IMPLEMENTATION_SPECIALIST -> tag.equals("CONFIGURATION");
            default -> false;
        };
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

    private static List<Rated> transferable(List<String> required, ApprovedEvidence approved, Set<Integer> used) {
        var result = new ArrayList<Rated>();
        for (String tag : required) {
            var match = approved.transfers().stream().filter(value -> value.tag().equals(tag) && !used.contains(value.entry())).findFirst();
            if (match.isPresent()) {
                int entry = match.orElseThrow().entry();
                used.add(entry);
                result.add(new Rated(finding("transfer-" + tag, "TRANSFER_SUPPORTED", State.SUPPORTED, 100, List.of(entry)), 1));
                continue;
            }
            var related = approved.transfers().stream().filter(value -> !used.contains(value.entry())
                    && relatedTransfer(tag, value.tag())).findFirst();
            if (related.isPresent()) {
                int entry = related.orElseThrow().entry();
                used.add(entry);
                result.add(new Rated(finding("transfer-" + tag, "TRANSFER_PARTIAL", State.SUPPORTED, 75, List.of(entry)), 1));
                continue;
            }
            result.add(new Rated(finding("transfer-" + tag, "TRANSFER_UNKNOWN", State.UNKNOWN, 50, List.of()), 1));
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
