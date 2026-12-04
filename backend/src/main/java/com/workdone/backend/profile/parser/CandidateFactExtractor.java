package com.workdone.backend.profile.parser;

import com.workdone.backend.profile.domain.CandidateDocuments.DocumentType;
import com.workdone.backend.profile.domain.CandidateDocuments.Extraction;
import com.workdone.backend.profile.domain.CandidateDocuments.ExtractionState;
import com.workdone.backend.profile.domain.CandidateFact;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static com.workdone.backend.profile.domain.CandidateFact.*;

final class CandidateFactExtractor {
    private static final Pattern DATE = Pattern.compile("[0-9]{4}(?:-[0-9]{2}(?:-[0-9]{2})?)?");
    private static final Pattern RANGE = Pattern.compile("\\s+(?:–|—|-|to|do)\\s+");
    private static final Set<String> LANGUAGES = Set.of("polski", "polish", "angielski", "english", "niemiecki", "german",
            "francuski", "french", "hiszpański", "spanish", "włoski", "italian", "ukraiński", "ukrainian");
    private static final Map<String, SkillCategory> SKILLS = Map.ofEntries(
            Map.entry("java", SkillCategory.LANGUAGE), Map.entry("kotlin", SkillCategory.LANGUAGE),
            Map.entry("python", SkillCategory.LANGUAGE), Map.entry("javascript", SkillCategory.LANGUAGE),
            Map.entry("typescript", SkillCategory.LANGUAGE), Map.entry("spring", SkillCategory.FRAMEWORK),
            Map.entry("spring boot", SkillCategory.FRAMEWORK), Map.entry("postgresql", SkillCategory.DATABASE),
            Map.entry("sql", SkillCategory.DATABASE), Map.entry("git", SkillCategory.TOOL),
            Map.entry("docker", SkillCategory.TOOL), Map.entry("linux", SkillCategory.TOOL));
    private enum Section { NONE, EMPLOYMENT, SKILLS, PROJECT, EDUCATION, COURSE, LANGUAGE }

    Extraction extract(String text) {
        var proposals = new ArrayList<CandidateFact>();
        var section = Section.NONE;
        var known = java.util.EnumSet.noneOf(Section.class);
        boolean unstructured = false;
        for (String line : text.split("\\R")) {
            String content = line.strip().replaceFirst("^[#*•-]+\\s*", "").strip();
            if (content.isEmpty()) continue;
            var header = heading(content);
            if (header != Section.NONE) {
                section = header;
                known.add(header);
                continue;
            }
            try {
                if (section == Section.SKILLS) {
                    for (String label : content.split("[,;]")) {
                        label = label.strip();
                        String skill = CandidateFact.skillName(label);
                        var category = SKILLS.get(skill);
                        if (category == null) unstructured = true;
                        else proposals.add(new Skill(skill, java.util.List.of(label), category, Context.SELF_REPORTED, null, null));
                    }
                } else {
                    CandidateFact fact = parse(section, content.split("\\s*\\|\\s*", -1));
                    if (fact != null) proposals.add(fact);
                    else unstructured = true;
                }
            } catch (IllegalArgumentException e) {
                unstructured = true;
            }
            if (proposals.size() >= 24) {
                if (proposals.size() > 24) proposals.subList(24, proposals.size()).clear();
                unstructured = true;
                break;
            }
        }
        DocumentType type = known.size() > 1 ? DocumentType.CV : switch (known.stream().findFirst().orElse(Section.NONE)) {
            case EMPLOYMENT -> DocumentType.EMPLOYMENT;
            case PROJECT -> DocumentType.PROJECT;
            case EDUCATION -> DocumentType.EDUCATION;
            case COURSE -> DocumentType.CERTIFICATE;
            default -> DocumentType.UNKNOWN;
        };
        return new Extraction(type, proposals.isEmpty() || unstructured ? ExtractionState.REVIEW_REQUIRED : ExtractionState.EXTRACTED, proposals);
    }

    private static Section heading(String text) {
        return switch (text.toLowerCase(Locale.ROOT).replaceFirst(":$", "").strip()) {
            case "work experience", "experience", "employment", "doświadczenie", "doświadczenie zawodowe" -> Section.EMPLOYMENT;
            case "skills", "technologies", "umiejętności", "technologie" -> Section.SKILLS;
            case "projects", "projekty" -> Section.PROJECT;
            case "education", "edukacja", "wykształcenie" -> Section.EDUCATION;
            case "courses", "certificates", "certifications", "kursy", "certyfikaty" -> Section.COURSE;
            case "languages", "języki", "języki obce" -> Section.LANGUAGE;
            default -> Section.NONE;
        };
    }

    private static CandidateFact parse(Section section, String[] fields) {
        String first = field(fields, 0);
        if (first == null) return null;
        String second = field(fields, 1);
        String third = field(fields, 2);
        return switch (section) {
            case EMPLOYMENT -> {
                if (second == null) yield null;
                var range = range(third);
                yield new Employment(first, second, collaboration(field(fields, 3)), range.start(), range.end(), range.ongoing(), null, null);
            }
            case PROJECT -> second == null ? null : new Project(first, second, null,
                    third == null ? null : Arrays.asList(third.split(",")), null);
            case EDUCATION -> {
                if (second == null) yield null;
                var range = range(third);
                var state = completion(field(fields, 3));
                yield new Education(first, second, range.start(), range.end(),
                        state == Completion.UNKNOWN && Boolean.TRUE.equals(range.ongoing()) ? Completion.ONGOING : state);
            }
            case COURSE -> new Course(first, second, date(third), null);
            case LANGUAGE -> LANGUAGES.contains(normalized(first)) ? new Language(first, proficiency(second)) : null;
            default -> null;
        };
    }

    private static Completion completion(String value) {
        if (value == null) return Completion.UNKNOWN;
        return switch (value.toLowerCase(Locale.ROOT)) {
            case "ukończone", "completed" -> Completion.COMPLETED;
            case "nieukończone", "incomplete" -> Completion.INCOMPLETE;
            case "w trakcie", "ongoing" -> Completion.ONGOING;
            default -> Completion.UNKNOWN;
        };
    }

    private static Collaboration collaboration(String value) {
        if (value == null) return Collaboration.UNKNOWN;
        return switch (value.toLowerCase(Locale.ROOT)) {
            case "employment", "umowa o pracę" -> Collaboration.EMPLOYMENT;
            case "contract", "b2b" -> Collaboration.CONTRACT;
            case "internship", "staż", "praktyki" -> Collaboration.INTERNSHIP;
            case "volunteer", "wolontariat" -> Collaboration.VOLUNTEER;
            default -> Collaboration.UNKNOWN;
        };
    }

    private static Proficiency proficiency(String value) {
        if (value == null) return Proficiency.UNKNOWN;
        if ("ojczysty".equalsIgnoreCase(value)) return Proficiency.NATIVE;
        try {
            return Proficiency.valueOf(value.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return Proficiency.UNKNOWN;
        }
    }

    private static String field(String[] fields, int position) {
        return position < fields.length && !fields[position].isBlank() ? fields[position].strip() : null;
    }

    private record Range(DateValue start, DateValue end, Boolean ongoing) {}

    private static Range range(String value) {
        if (value == null) return new Range(null, null, null);
        var parts = RANGE.split(value, 2);
        var start = date(field(parts, 0));
        String last = field(parts, 1);
        if (last == null) return new Range(start, null, null);
        boolean present = last.matches("(?iu)present|ongoing|obecnie|nadal");
        var end = present ? null : date(last);
        return new Range(start, end, present ? Boolean.TRUE : end == null ? null : Boolean.FALSE);
    }

    private static DateValue date(String text) {
        if (text == null || !DATE.matcher(text).matches()) return null;
        return new DateValue(text, switch (text.length()) {
            case 4 -> Precision.YEAR;
            case 7 -> Precision.MONTH;
            default -> Precision.DAY;
        });
    }
}
