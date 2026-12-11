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
    record Skill(String technology, SkillContext context, Integer months, int entry) {}
    record RoleEvidence(Role role, int entry) {}
    record Dates(LocalDate start, LocalDate end) {}
    record Duration(Integer minimum, Integer maximum, List<Integer> entries) {}
    record Fact<T extends CandidateFact>(T value, int entry) {}
    record Transfer(String tag, int entry) {}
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
                    addSkills(List.of(value.name()), context, value.documentedMonths(), index);
                    if (MatchingVocabulary.skills(value.name()).contains("JAVA")) {
                        value.sourceLabels().stream().flatMap(label -> MatchingVocabulary.skills(label).stream())
                                .filter(skill -> skill.startsWith("JAVA_")).distinct()
                                .forEach(skill -> skills.add(new Skill(skill, context, null, index)));
                    }
                    addTransfer(List.of(value.name()), index);
                }
                case Project value -> {
                    addSkills(value.technologies(), SkillContext.PRACTICAL, null, index);
                    addTransfer(value.responsibilities(), index);
                    if (value.description() != null) addTransfer(List.of(value.description()), index);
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
        RoleRecognition.approvedRoles(value, titleRoles).forEach(role -> roles.add(new RoleEvidence(role, index)));
        addSkills(value.skills(), commercial ? SkillContext.COMMERCIAL : professional ? SkillContext.PROFESSIONAL : SkillContext.PRACTICAL,
                null, index);
        addTransfer(value.responsibilities(), index);
    }

    private void addSkills(List<String> labels, SkillContext context, Integer months, int index) {
        labels.stream().flatMap(label -> MatchingVocabulary.skills(label).stream()).distinct()
                .forEach(skill -> skills.add(new Skill(skill, context, months, index)));
    }

    private void addTransfer(List<String> labels, int index) {
        labels.stream().flatMap(label -> OfferRequirements.transferTags(label).stream()).distinct()
                .forEach(tag -> transfers.add(new Transfer(tag, index)));
    }

    List<Skill> skills() { return skills; }
    List<RoleEvidence> roles() { return roles; }
    List<Fact<Language>> languages() { return languages; }
    List<Fact<Education>> education() { return education; }
    List<Transfer> transfers() { return transfers; }

    Duration duration(List<String> technologies, List<Role> requestedRoles, ExperienceKind kind, LocalDate asOf) {
        if (kind == ExperienceKind.EDUCATIONAL || kind == ExperienceKind.TRANSFERABLE || kind == ExperienceKind.PROJECT)
            return explicitDuration(technologies, kind);
        var lower = new ArrayList<Dates>();
        var upper = new ArrayList<Dates>();
        var refs = new ArrayList<Integer>();
        for (var period : work) {
            if (kind == ExperienceKind.COMMERCIAL && !period.commercial()) continue;
            if (kind == ExperienceKind.PROFESSIONAL && !period.professional()) continue;
            if (technologies.isEmpty()) {
                if (requestedRoles.isEmpty() || period.roles().stream().noneMatch(requestedRoles::contains)) continue;
            } else if (period.skills().stream().noneMatch(skill -> technologies.stream().anyMatch(req -> exactSkill(req, skill)))) continue;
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
        var explicit = explicitDuration(technologies, kind);
        if (refs.isEmpty()) return explicit;
        int confirmed = months(lower);
        int possible = months(upper);
        if (explicit.minimum() != null && explicit.minimum() > confirmed) {
            confirmed = explicit.minimum();
            possible = Math.max(possible, explicit.maximum());
            refs.addAll(explicit.entries());
        }
        return new Duration(confirmed, possible, refs.stream().distinct().sorted().toList());
    }

    private Duration explicitDuration(List<String> technologies, ExperienceKind kind) {
        return skills.stream().filter(skill -> skill.months() != null && skill.context() != SkillContext.NEGATIVE)
                .filter(skill -> technologies.stream().anyMatch(req -> exactSkill(req, skill.technology())))
                .filter(skill -> switch (kind) {
                    case COMMERCIAL -> skill.context() == SkillContext.COMMERCIAL;
                    case PROFESSIONAL -> skill.context() == SkillContext.PROFESSIONAL || skill.context() == SkillContext.COMMERCIAL;
                    case PROJECT -> skill.context() == SkillContext.PRACTICAL;
                    case EDUCATIONAL -> skill.context() == SkillContext.EDUCATIONAL || skill.context() == SkillContext.COURSE;
                    case TRANSFERABLE, UNSPECIFIED -> skill.context() != SkillContext.UNKNOWN;
                }).max(Comparator.comparingInt(Skill::months))
                .map(skill -> new Duration(skill.months(), skill.months(), List.of(skill.entry())))
                .orElseGet(() -> new Duration(null, null, List.of()));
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
