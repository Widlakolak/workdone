package com.workdone.backend.joboffer.matching;

import com.workdone.backend.profile.domain.CandidateFact;
import com.workdone.backend.profile.domain.CandidateReview;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

import static com.workdone.backend.joboffer.eligibility.RequirementEvidence.ExperienceKind;
import static com.workdone.backend.joboffer.matching.MatchingVocabulary.*;
import static com.workdone.backend.profile.domain.CandidateFact.*;

final class ApprovedEvidence {
    enum SkillContext { PROFESSIONAL, COMMERCIAL, PRACTICAL, EDUCATIONAL, COURSE, SELF_REPORTED, UNKNOWN, NEGATIVE }
    enum RoleSource { PROFESSIONAL, PROJECT, OTHER_WORK, TRANSFER }
    record Skill(String technology, SkillContext context, Integer months, int entry, String proficiency) {
        boolean relevantTo(String requested) {
            // A denial about one version is narrower than a denial about the whole technology.
            return context == SkillContext.NEGATIVE ? exactSkill(technology, requested) : exactSkill(requested, technology);
        }

        boolean practice() {
            return context == SkillContext.COMMERCIAL || context == SkillContext.PROFESSIONAL || context == SkillContext.PRACTICAL;
        }
    }
    record RoleEvidence(Role role, RoleSource source, int entry) {}
    record Dates(LocalDate start, LocalDate end) {}
    record Duration(Integer minimum, Integer maximum, List<Integer> entries) {}
    record Fact<T extends CandidateFact>(T value, int entry) {}
    record Transfer(String tag, int entry, SkillContext context) {
        boolean supports(ExperienceKind kind) {
            if (kind == ExperienceKind.COMMERCIAL) return context == SkillContext.COMMERCIAL;
            if (kind == ExperienceKind.PROFESSIONAL)
                return context == SkillContext.COMMERCIAL || context == SkillContext.PROFESSIONAL;
            return true;
        }
    }
    record Work(Employment value, List<Role> roles, List<String> skills, boolean professional, boolean commercial, int entry) {}

    private final List<Skill> skills = new ArrayList<>();
    private final List<RoleEvidence> roles = new ArrayList<>();
    private final List<Fact<Language>> languages = new ArrayList<>();
    private final List<Fact<Education>> education = new ArrayList<>();
    private final List<Transfer> transfers = new ArrayList<>();
    private final List<Work> work = new ArrayList<>();

    ApprovedEvidence(List<CandidateReview.Entry> entries) {
        for (int i = 0; i < entries.size(); i++) {
            var entry = entries.get(i);
            if (entry.decision() != CandidateReview.Decision.ACCEPTED) continue;
            int index = i + 1;
            switch (entry.fact()) {
                case Employment value -> employment(value, entry.evidence(), index);
                case CandidateFact.Skill value -> {
                    var context = explicitNegative(value.documentedProficiency()) ? SkillContext.NEGATIVE : switch (value.context()) {
                        case COMMERCIAL -> value.documentedMonths() != null
                                || entry.evidence().stream().anyMatch(reason -> reason.origin() == CandidateReview.Origin.DOCUMENT)
                                ? SkillContext.COMMERCIAL : SkillContext.SELF_REPORTED;
                        case PERSONAL_PROJECT -> SkillContext.PRACTICAL;
                        case EDUCATION -> SkillContext.EDUCATIONAL;
                        case COURSE -> SkillContext.COURSE;
                        case SELF_REPORTED -> SkillContext.SELF_REPORTED;
                        case UNKNOWN -> SkillContext.UNKNOWN;
                    };
                    String proficiency = fold(value.documentedProficiency());
                    addSkills(List.of(value.name()), context, value.documentedMonths(), index, proficiency);
                    if (MatchingVocabulary.skills(value.name()).contains("JAVA")) {
                        value.sourceLabels().stream().flatMap(label -> MatchingVocabulary.skills(label).stream())
                                .filter(skill -> skill.startsWith("JAVA_")).distinct()
                                .forEach(skill -> skills.add(new Skill(skill, context, null, index, proficiency)));
                    }
                    if (context == SkillContext.PRACTICAL || context == SkillContext.COMMERCIAL)
                        activities(WorkActivities.from(List.of(value.name()), null, List.of()), false, context, index);
                }
                case Project value -> {
                    addSkills(value.technologies(), SkillContext.PRACTICAL, null, index);
                    activities(WorkActivities.from(value.responsibilities(), value.description(), value.technologies()),
                            true, SkillContext.PRACTICAL, index);
                }
                case Course value -> addSkills(List.of(value.name()), SkillContext.COURSE, null, index);
                case Education value -> {
                    education.add(new Fact<>(value, index));
                    if (value.field() != null) addSkills(List.of(value.field()), SkillContext.EDUCATIONAL, null, index);
                }
                case Language value -> languages.add(new Fact<>(value, index));
            }
        }
    }

    private void employment(Employment value, List<CandidateReview.Evidence> evidence, int index) {
        boolean professional = value.collaboration() == Collaboration.EMPLOYMENT
                || value.collaboration() == Collaboration.CONTRACT || value.collaboration() == Collaboration.INTERNSHIP;
        boolean commercial = (value.collaboration() == Collaboration.EMPLOYMENT || value.collaboration() == Collaboration.CONTRACT)
                && evidence.stream().anyMatch(reason -> reason.origin() == CandidateReview.Origin.DOCUMENT);
        var titleRoles = MatchingVocabulary.roles(value.position());
        var linked = value.skills().stream().flatMap(skill -> MatchingVocabulary.skills(skill).stream()).distinct().toList();
        work.add(new Work(value, titleRoles, linked, professional, commercial, index));
        var source = professional ? RoleSource.PROFESSIONAL : RoleSource.OTHER_WORK;
        RoleRecognition.approvedRoles(value, titleRoles).forEach(role -> roles.add(new RoleEvidence(role, source, index)));
        var context = commercial ? SkillContext.COMMERCIAL : professional ? SkillContext.PROFESSIONAL : SkillContext.PRACTICAL;
        addSkills(value.skills(), context, null, index);
        activities(WorkActivities.from(value.responsibilities(), null, value.skills()), false, context, index);
    }

    private void addSkills(List<String> labels, SkillContext context, Integer months, int index) {
        addSkills(labels, context, months, index, "");
    }

    private void addSkills(List<String> labels, SkillContext context, Integer months, int index, String proficiency) {
        labels.stream().flatMap(label -> MatchingVocabulary.skills(label).stream()).distinct()
                .forEach(skill -> skills.add(new Skill(skill, context, months, index, proficiency)));
    }

    private void activities(WorkActivities activities, boolean project, SkillContext context, int index) {
        for (var role : activities.transferable()) {
            var source = project && activities.projectRoles().contains(role) ? RoleSource.PROJECT : RoleSource.TRANSFER;
            roles.add(new RoleEvidence(role, source, index));
        }
        activities.tags().forEach(tag -> transfers.add(new Transfer(tag, index, context)));
    }

    List<Skill> skills() { return skills; }
    List<Skill> evidenceFor(String technology) {
        return skills.stream().filter(skill -> skill.relevantTo(technology)).toList();
    }
    List<RoleEvidence> roles() { return roles; }
    List<Fact<Language>> languages() { return languages; }
    List<Fact<Education>> education() { return education; }
    List<Transfer> transfers() { return transfers; }

    Duration duration(List<String> technologies, List<Role> requestedRoles, ExperienceKind kind, LocalDate asOf) {
        return duration(technologies, requestedRoles, kind, asOf, !requestedRoles.isEmpty());
    }

    Duration duration(List<String> technologies, List<Role> requestedRoles, ExperienceKind kind, LocalDate asOf,
                      boolean explicitRole) {
        if (technologies.isEmpty()) return employmentDuration(null, requestedRoles, kind, asOf);
        // A list means "each". Only an explicitly parsed alternative can choose a single branch.
        // A standalone skill count does not document the role in which it was used.
        var durations = technologies.stream().distinct().map(technology -> explicitRole
                ? employmentDuration(technology, requestedRoles, kind, asOf)
                : technologyDuration(technology, requestedRoles, kind, asOf)).toList();
        return new Duration(shortest(durations.stream().map(Duration::minimum).toList()),
                shortest(durations.stream().map(Duration::maximum).toList()),
                durations.stream().flatMap(d -> d.entries().stream()).distinct().sorted().toList());
    }

    private static Integer shortest(List<Integer> months) {
        if (months.contains(null)) return null;
        return months.stream().min(Integer::compareTo).orElseThrow();
    }

    private Duration technologyDuration(String technology, List<Role> requestedRoles, ExperienceKind kind, LocalDate asOf) {
        var period = employmentDuration(technology, requestedRoles, kind, asOf);
        var exact = evidenceFor(technology);
        if (exact.stream().anyMatch(s -> s.context() == SkillContext.NEGATIVE))
            return new Duration(null, null, exact.stream().map(Skill::entry).distinct().toList());
        var explicit = exact.stream().filter(skill -> skill.months() != null)
                .filter(skill -> switch (kind) {
                    case COMMERCIAL -> skill.context() == SkillContext.COMMERCIAL;
                    case PROFESSIONAL -> skill.context() == SkillContext.PROFESSIONAL || skill.context() == SkillContext.COMMERCIAL;
                    case PROJECT -> skill.context() == SkillContext.PRACTICAL;
                    case EDUCATIONAL -> skill.context() == SkillContext.EDUCATIONAL || skill.context() == SkillContext.COURSE;
                    case PRACTICAL, TRANSFERABLE, UNSPECIFIED -> skill.practice();
                }).max(Comparator.comparingInt(Skill::months));
        if (explicit.isEmpty()) return period;
        var skill = explicit.orElseThrow();
        // An undated count can overlap any dated period. Never add the two.
        if (period.maximum() == null || period.maximum() <= skill.months())
            return new Duration(skill.months(), skill.months(), List.of(skill.entry()));
        var entries = new ArrayList<>(period.entries());
        entries.add(skill.entry());
        return new Duration(skill.months(), period.maximum(), entries.stream().distinct().sorted().toList());
    }

    private Duration employmentDuration(String technology, List<Role> requestedRoles, ExperienceKind kind, LocalDate asOf) {
        if (kind == ExperienceKind.EDUCATIONAL || kind == ExperienceKind.PROJECT)
            return new Duration(null, null, List.of());
        var lower = new ArrayList<Dates>();
        var upper = new ArrayList<Dates>();
        var refs = new ArrayList<Integer>();
        for (var period : work) {
            if (kind == ExperienceKind.COMMERCIAL && !period.commercial()) continue;
            if (kind == ExperienceKind.PROFESSIONAL && !period.professional()) continue;
            if (technology == null && requestedRoles.isEmpty()) continue;
            if (!requestedRoles.isEmpty() && period.roles().stream().noneMatch(requestedRoles::contains)) continue;
            if (technology != null && period.skills().stream().noneMatch(skill -> exactSkill(technology, skill))) continue;
            var employed = period.value();
            var start = employed.start();
            var end = employed.end();
            if (start == null || end == null && !Boolean.TRUE.equals(employed.ongoing())) continue;
            var earliestEnd = end == null ? asOf : end.firstDay();
            var latestEnd = end == null ? asOf : end.lastDay();
            if (earliestEnd.isAfter(asOf)) earliestEnd = asOf;
            if (latestEnd.isAfter(asOf)) latestEnd = asOf;
            if (start.firstDay().isAfter(latestEnd)) continue;
            refs.add(period.entry());
            lower.add(new Dates(start.lastDay(), earliestEnd));
            upper.add(new Dates(start.firstDay(), latestEnd));
        }
        if (refs.isEmpty()) return new Duration(null, null, List.of());
        // Employment dates bound possible exposure, not a confirmed period of technology use.
        return new Duration(technology == null ? months(lower) : null, months(upper), List.copyOf(refs));
    }

    private static int months(List<Dates> ranges) {
        LocalDate start = null;
        LocalDate end = null;
        int months = 0;
        for (var dates : ranges.stream().filter(value -> !value.start().isAfter(value.end()))
                .sorted(Comparator.comparing(Dates::start).thenComparing(Dates::end)).toList()) {
            if (start == null || dates.start().isAfter(end.plusDays(1))) {
                if (start != null) months += (int) ChronoUnit.MONTHS.between(start, end.plusDays(1));
                start = dates.start();
                end = dates.end();
            } else if (dates.end().isAfter(end)) end = dates.end();
        }
        return start == null ? 0 : months + (int) ChronoUnit.MONTHS.between(start, end.plusDays(1));
    }

    private static boolean explicitNegative(String value) {
        return Set.of("none", "no experience", "brak", "brak doswiadczenia").contains(fold(value));
    }
}
