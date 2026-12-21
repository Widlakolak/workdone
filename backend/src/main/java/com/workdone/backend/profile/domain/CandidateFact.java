package com.workdone.backend.profile.domain;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.net.URI;
import java.text.Normalizer;
import java.time.LocalDate;
import java.time.Year;
import java.time.YearMonth;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
@JsonSubTypes({
        @JsonSubTypes.Type(value = CandidateFact.Employment.class, name = "EMPLOYMENT"),
        @JsonSubTypes.Type(value = CandidateFact.Skill.class, name = "SKILL"),
        @JsonSubTypes.Type(value = CandidateFact.Project.class, name = "PROJECT"),
        @JsonSubTypes.Type(value = CandidateFact.Education.class, name = "EDUCATION"),
        @JsonSubTypes.Type(value = CandidateFact.Course.class, name = "COURSE"),
        @JsonSubTypes.Type(value = CandidateFact.Language.class, name = "LANGUAGE")
})
public sealed interface CandidateFact {
    enum Precision { YEAR, MONTH, DAY }
    enum Context { COMMERCIAL, PERSONAL_PROJECT, EDUCATION, COURSE, SELF_REPORTED, UNKNOWN }
    enum Collaboration { EMPLOYMENT, CONTRACT, INTERNSHIP, VOLUNTEER, UNKNOWN }
    enum Completion { COMPLETED, INCOMPLETE, ONGOING, UNKNOWN }
    enum Degree { BACHELOR, MASTER, DOCTORATE, OTHER }
    enum SkillCategory { LANGUAGE, FRAMEWORK, DATABASE, TOOL, METHOD, OTHER, UNKNOWN }
    enum Proficiency { A1, A2, B1, B2, C1, C2, NATIVE, UNKNOWN }

    record DateValue(String value, Precision precision) {
        public DateValue {
            if (value == null || precision == null) throw invalid();
            String pattern = switch (precision) {
                case YEAR -> "[0-9]{4}";
                case MONTH -> "[0-9]{4}-[0-9]{2}";
                case DAY -> "[0-9]{4}-[0-9]{2}-[0-9]{2}";
            };
            if (!value.matches(pattern)) throw invalid();
            try {
                firstDay(value, precision);
            } catch (java.time.DateTimeException e) {
                throw invalid();
            }
        }

        public LocalDate firstDay() { return firstDay(value, precision); }

        public LocalDate lastDay() {
            return switch (precision) {
                case YEAR -> firstDay().withDayOfYear(firstDay().lengthOfYear());
                case MONTH -> firstDay().withDayOfMonth(firstDay().lengthOfMonth());
                case DAY -> firstDay();
            };
        }

        private static LocalDate firstDay(String date, Precision precision) {
            return switch (precision) {
                case YEAR -> Year.parse(date).atDay(1);
                case MONTH -> YearMonth.parse(date).atDay(1);
                case DAY -> LocalDate.parse(date);
            };
        }
    }

    record Employment(String organization, String position, Collaboration collaboration, DateValue start, DateValue end,
                      Boolean ongoing, List<String> responsibilities, List<String> skills) implements CandidateFact {
        public Employment {
            organization = text(organization, 100);
            position = text(position, 100);
            collaboration = required(collaboration);
            dates(start, end);
            if (Boolean.TRUE.equals(ongoing) && end != null) throw invalid();
            responsibilities = texts(responsibilities, 5, 180);
            skills = skillNames(skills);
        }
    }

    record Skill(String name, List<String> sourceLabels, SkillCategory category, Context context, Integer documentedMonths,
                 String documentedProficiency) implements CandidateFact {
        public Skill {
            name = skillName(name);
            sourceLabels = texts(sourceLabels, 8, 70);
            category = required(category);
            context = required(context);
            if (documentedMonths != null && (documentedMonths < 0 || documentedMonths > 720)) throw invalid();
            documentedProficiency = optional(documentedProficiency, 70);
        }
    }

    record Project(String name, String description, List<String> responsibilities, List<String> technologies,
                   String repositoryReference) implements CandidateFact {
        public Project {
            name = text(name, 100);
            description = optional(description, 240);
            responsibilities = texts(responsibilities, 5, 180);
            technologies = skillNames(technologies);
            repositoryReference = publicReference(repositoryReference);
        }
    }

    record Education(String institution, String field, DateValue start, DateValue end, Completion completion,
                     @JsonInclude(JsonInclude.Include.NON_NULL) Degree degree) implements CandidateFact {
        public Education(String institution, String field, DateValue start, DateValue end, Completion completion) {
            this(institution, field, start, end, completion, null);
        }
        public Education {
            institution = text(institution, 100);
            field = optional(field, 100);
            completion = required(completion);
            dates(start, end);
            if (completion == Completion.ONGOING && end != null) throw invalid();
        }
    }

    record Course(String name, String issuer, DateValue completionDate, String credential) implements CandidateFact {
        public Course {
            name = text(name, 100);
            issuer = optional(issuer, 100);
            credential = optional(credential, 70);
        }
    }

    record Language(String name, Proficiency proficiency) implements CandidateFact {
        public Language {
            name = normalizedLanguage(text(name, 60));
            proficiency = required(proficiency);
        }
    }

    static String normalized(String text) {
        return Normalizer.normalize(text.strip(), Normalizer.Form.NFKC).toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }

    static String skillName(String name) {
        String key = normalized(text(name, 70));
        return switch (key) {
            case "postgres", "postgres sql", "psql" -> "postgresql";
            case "springboot", "spring-boot" -> "spring boot";
            case "js" -> "javascript";
            case "ts" -> "typescript";
            default -> key;
        };
    }

    private static String normalizedLanguage(String name) {
        return switch (normalized(name).replaceFirst("^(?:język|jezyk|language) ", "")) {
            case "polski", "polish", "język polski" -> "polski";
            case "angielski", "english", "język angielski" -> "angielski";
            case "niemiecki", "german" -> "niemiecki";
            case "french", "francuski" -> "francuski";
            case "spanish", "hiszpanski", "hiszpański" -> "hiszpański";
            case "italian", "wloski", "włoski" -> "włoski";
            case "ukrainian", "ukrainski", "ukraiński" -> "ukraiński";
            case "portuguese", "portugalski" -> "portugalski";
            case "dutch", "niderlandzki" -> "niderlandzki";
            case "russian", "rosyjski" -> "rosyjski";
            default -> normalized(name);
        };
    }

    private static void dates(DateValue start, DateValue end) {
        if (start != null && end != null && start.firstDay().isAfter(end.lastDay())) throw invalid();
    }

    private static List<String> skillNames(List<String> values) {
        return texts(values, 10, 70).stream().map(CandidateFact::skillName).distinct().sorted().toList();
    }

    private static List<String> texts(List<String> values, int count, int length) {
        if (values == null) return List.of();
        if (values.size() > count) throw invalid();
        return values.stream().map(value -> text(value, length)).distinct().sorted().toList();
    }

    private static String optional(String value, int length) { return value == null ? null : text(value, length); }

    Pattern SENSITIVE = Pattern.compile("(?iu)@|(?:https?://|www\\.)|\\b(?:pesel|ssn|telefon|phone|e-mail|adres domowy|home address)\\b"
            + "|\\b(?:ul\\.|ulica|street|avenue)\\s+[^,]{1,60}\\d|(?<![\\p{L}\\d])(?:\\+?\\d[ .()-]*){9,}(?![\\p{L}\\d])");

    private static String text(String value, int length) {
        if (value == null || value.isBlank() || value.length() > length || value.codePoints().anyMatch(Character::isISOControl)
                || SENSITIVE.matcher(Normalizer.normalize(value, Normalizer.Form.NFKC)).find()) throw invalid();
        return value.strip();
    }

    private static String publicReference(String value) {
        if (value == null) return null;
        if (value.length() > 200) throw invalid();
        URI uri = URI.create(value);
        if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
                || uri.getQuery() != null || uri.getFragment() != null || SENSITIVE.matcher(uri.getPath()).find()) throw invalid();
        return value;
    }

    private static <T> T required(T value) {
        if (Objects.isNull(value)) throw invalid();
        return value;
    }

    static IllegalArgumentException invalid() { return new IllegalArgumentException("Invalid candidate fact"); }
}
