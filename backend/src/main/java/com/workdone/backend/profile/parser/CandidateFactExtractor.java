package com.workdone.backend.profile.parser;

import com.workdone.backend.joboffer.matching.MatchingVocabulary;
import com.workdone.backend.joboffer.matching.MatchingVocabulary.Role;
import com.workdone.backend.profile.domain.CandidateDocuments.ApplicationMetadata;
import com.workdone.backend.profile.domain.CandidateDocuments.Diagnostic;
import com.workdone.backend.profile.domain.CandidateDocuments.DocumentType;
import com.workdone.backend.profile.domain.CandidateDocuments.Extraction;
import com.workdone.backend.profile.domain.CandidateDocuments.ExtractionState;
import com.workdone.backend.profile.domain.CandidateDocuments.TextLanguage;
import com.workdone.backend.profile.domain.CandidateFact;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import static com.workdone.backend.profile.domain.CandidateDocuments.Diagnostic.*;
import static com.workdone.backend.profile.domain.CandidateFact.*;

final class CandidateFactExtractor {
    private static final int MAX_PROPOSALS = 96;
    private static final List<String> MONTH_NAMES = List.of(
            "jan|january|sty|styczeń|stycznia", "feb|february|lut|luty|lutego",
            "mar|march|marzec|marca", "apr|april|kwi|kwiecień|kwietnia", "may|maj|maja",
            "jun|june|cze|czerwiec|czerwca", "jul|july|lip|lipiec|lipca",
            "aug|august|sie|sierpień|sierpnia", "sep|sept|september|wrz|wrzesień|września",
            "oct|october|paź|październik|października", "nov|november|lis|listopad|listopada",
            "dec|december|gru|grudzień|grudnia");
    private static final String MONTH_ALIASES = String.join("|", MONTH_NAMES);
    private static final Pattern NAMED_MONTH = Pattern.compile("(?iu)(" + MONTH_ALIASES + ")\\.?\\s+(\\d{4})");
    private static final String DATE_TEXT = "(?:\\d{4}(?:-\\d{2}(?:-\\d{2})?|[./]\\d{1,2})?|\\d{1,2}[./-]\\d{4}|(?:"
            + MONTH_ALIASES + ")\\.?\\s+\\d{4})";
    private static final Pattern DATE = Pattern.compile("(?iu)" + DATE_TEXT);
    private static final String CURRENT = "(?:present|current|ongoing|now|today|obecnie|nadal|do dziś|do teraz)";
    private static final Pattern DATE_RANGE = Pattern.compile(
            "(?iu)^(" + DATE_TEXT + ")\\s*(?:[–—-]|\\b(?:to|do)\\b)\\s*(" + DATE_TEXT + "|" + CURRENT + ")$");
    private static final Pattern INLINE_PERIOD = Pattern.compile(
            "(?iu)^(.+?)\\s+(" + DATE_TEXT + "\\s*(?:[–—-]|\\b(?:to|do)\\b)\\s*(?:" + DATE_TEXT + "|" + CURRENT + "))$");
    private static final Pattern ROLE = Pattern.compile("(?iuU)\\b(?:developer|programmer|engineer|analyst|tester|architect|manager|"
            + "consultant|specialist|designer|administrator|assistant|programista\\p{L}*|inżynier\\p{L}*|analityk\\p{L}*|"
            + "tester\\p{L}*|architekt\\p{L}*|kierownik\\p{L}*|konsultant\\p{L}*|specjalist\\p{L}*)\\b");
    private static final Pattern ROLE_AT_COMPANY = Pattern.compile("(?iu)^(.+?)\\s+(?:at|w|@|[–—-])\\s+(.+)$");
    private static final Pattern LANGUAGES = Pattern.compile("(?iuU)^(?:język\\s+)?(polski|polish|angielski|english|niemiecki|german|"
            + "francuski|french|hiszpański|spanish|włoski|italian|ukraiński|ukrainian|portuguese|portugalski|dutch|niderlandzki|russian|rosyjski)(?=$|[\\s:\u2013\u2014(,-])(.*)$");
    private static final Pattern LEVEL = Pattern.compile("(?iuU)\\b(A[12]|B[12]|C[12]|native|ojczysty|ojczysta|mother tongue)\\b");
    private static final Pattern SCHOOL = Pattern.compile("(?iuU)\\b(?:uczelnia|uniwersytet\\p{L}*|politechnika\\p{L}*|"
            + "akademia\\p{L}*|szkoła|university|college|institute|school|academy)\\b");
    private static final Pattern COMPLETION_NOTE = Pattern.compile("(?iu)^(.+?)\\s*(?:\\(([^()]+)\\)|\\s+[–—-]\\s+(.+))$");
    private static final Pattern CERTIFICATION = Pattern.compile("(?iuU)\\b(?:certified|certification|certyfikat|certyfikowany)\\b");
    private static final Pattern CERTIFICATE_TITLE = Pattern.compile(
            "(?iu)^\\s*(?:certificate of (?:completion|achievement|participation)|certyfikat (?:ukończenia|uczestnictwa))(?:\\s|$)");
    private static final Pattern DEGREE = Pattern.compile("(?iuU)\\b(?:licencjat|magister|inżynier|bachelor|master|phd|degree)\\b");

    private enum Section { NONE, EMPLOYMENT, SKILLS, PROJECT, PERSONAL_PROJECT, EDUCATION, COURSE, LANGUAGE, SUMMARY, OTHER }

    Extraction extract(String text) {
        if (text.isBlank()) return new Extraction(DocumentType.UNKNOWN, ExtractionState.REVIEW_REQUIRED, List.of(),
                List.of(NO_EXTRACTABLE_TEXT));
        var result = new Proposals();
        var section = Section.NONE;
        var known = EnumSet.noneOf(Section.class);
        var focus = new LinkedHashSet<Role>();
        var lines = new ArrayList<String>();
        var language = TextLanguage.detect(text);
        if (text.lines().filter(line -> !line.isBlank()).limit(5).anyMatch(line -> CERTIFICATE_TITLE.matcher(line).find())) {
            text.lines().limit(40).forEach(line -> result.mentions(line, Context.COURSE, false));
            language = MatchingVocabulary.fold(text).contains("certyfikat ukonczenia") ? TextLanguage.PL
                    : MatchingVocabulary.fold(text).contains("certificate of completion") ? TextLanguage.EN : language;
            return result.extraction(DocumentType.CERTIFICATE, new ApplicationMetadata(language, List.of()));
        }
        for (String original : text.split("\\R", -1)) {
            // Tabs delimit fields in Word rows and commonly exported PDF/text layouts.
            for (String part : original.split("\\t", -1)) {
                String line = part.strip().replaceFirst("^[#*•●▪◦‣■✓∙·–—-]+\\s*", "").strip();
                var header = heading(line);
                if (header == Section.NONE && part.stripLeading().matches("#{1,6}\\s+.+")) header = Section.OTHER;
                if (header != Section.NONE) {
                    parse(section, lines, result);
                    lines.clear();
                    section = header;
                    if (header != Section.OTHER) known.add(header);
                } else {
                    if (section == Section.NONE && lines.size() < 8 && line.length() <= 100
                            && !SENSITIVE.matcher(line).find())
                        focus.addAll(MatchingVocabulary.cvHeadlineRoles(line));
                    lines.add(line);
                }
            }
        }
        parse(section, lines, result);
        boolean cv = known.contains(Section.EMPLOYMENT) && (known.contains(Section.SKILLS)
                || known.contains(Section.SUMMARY) && known.contains(Section.EDUCATION))
                || !focus.isEmpty() && known.containsAll(EnumSet.of(Section.SUMMARY, Section.SKILLS))
                && (known.contains(Section.PROJECT) || known.contains(Section.PERSONAL_PROJECT));
        known.remove(Section.SUMMARY);
        DocumentType type = cv ? DocumentType.CV : switch (known.size() == 1 ? known.iterator().next() : Section.NONE) {
            case EMPLOYMENT -> DocumentType.EMPLOYMENT;
            case PROJECT, PERSONAL_PROJECT -> DocumentType.PROJECT;
            case EDUCATION -> DocumentType.EDUCATION;
            case COURSE -> DocumentType.CERTIFICATE;
            default -> DocumentType.UNKNOWN;
        };
        return result.extraction(type, new ApplicationMetadata(language, List.copyOf(focus)));
    }

    private static Section heading(String line) {
        return switch (normalized(line).replace(" & ", " and ").replace(" / ", " and ")
                .replaceFirst("\\s*\\|\\s*\\d{4}$", "").replaceFirst("[\\s:.;!?–—-]+$", "")) {
            case "work experience", "professional experience", "employment history", "career history", "experience", "employment",
                 "doświadczenie", "doświadczenie zawodowe", "historia zatrudnienia", "przebieg zatrudnienia",
                 "przebieg kariery", "kariera zawodowa" -> Section.EMPLOYMENT;
            case "skills", "technologies", "skills and technologies", "technical skills", "core competencies", "tech stack", "tools and technologies",
                 "umiejętności", "technologie", "umiejętności techniczne", "kompetencje", "kompetencje techniczne",
                 "kluczowe kompetencje", "stos technologiczny", "narzędzia i technologie" -> Section.SKILLS;
            case "projects", "portfolio", "projekty", "selected projects", "wybrane projekty" -> Section.PROJECT;
            case "personal projects", "projekty własne", "projekty osobiste", "projekty prywatne",
                 "selected personal projects", "wybrane projekty własne" -> Section.PERSONAL_PROJECT;
            case "education", "education and training", "edukacja", "wykształcenie", "edukacja i szkolenia",
                 "wykształcenie i szkolenia", "education and languages", "wykształcenie, kursy i języki" -> Section.EDUCATION;
            case "courses", "certificates", "certifications", "courses and certifications", "training",
                 "kursy", "certyfikaty", "kursy i certyfikaty", "szkolenia", "szkolenia i certyfikaty" -> Section.COURSE;
            case "languages", "language skills", "języki", "języki obce", "znajomość języków" -> Section.LANGUAGE;
            case "summary", "professional summary", "profile", "about me", "profil zawodowy", "podsumowanie",
                 "podsumowanie zawodowe", "o mnie" -> Section.SUMMARY;
            case "contact", "personal details", "dane kontaktowe", "dane osobowe", "kontakt", "interests",
                 "zainteresowania", "references", "referencje" -> Section.OTHER;
            default -> Section.NONE;
        };
    }

    private static void parse(Section section, List<String> lines, Proposals result) {
        var structured = new ArrayList<String>();
        for (String line : lines) {
            if (line.isBlank()) continue;
            if (line.length() > 1000) {
                result.partial = true;
                continue;
            }
            if (section == Section.EDUCATION || section == Section.LANGUAGE) {
                var inlineLanguages = label(line, "languages?|języki(?: obce)?");
                if (inlineLanguages != null) {
                    for (String item : inlineLanguages.split("\\s*[|;,]\\s*"))
                        result.add(() -> language(item));
                    continue;
                }
            }
            if (section == Section.EDUCATION) {
                var languageRow = Arrays.stream(line.split("\\s*\\|\\s*")).map(CandidateFactExtractor::language).toList();
                if (languageRow.stream().allMatch(item -> item != null && item.proficiency() != Proficiency.UNKNOWN)) {
                    languageRow.forEach(item -> result.add(() -> item));
                    continue;
                }
            }
            if (line.contains("|") && section != Section.SKILLS && section != Section.SUMMARY
                    && section != Section.NONE && section != Section.OTHER) {
                if (section == Section.EMPLOYMENT) structured.add(line);
                else result.add(() -> legacy(section, line.split("\\s*\\|\\s*", -1)));
                continue;
            }
            if (SENSITIVE.matcher(line).find() && !DATE_RANGE.matcher(line).matches()
                    && !line.matches("(?iu).+\\s@\\s[^@]+")) continue;
            switch (section) {
                case EMPLOYMENT, EDUCATION -> structured.add(line);
                case SKILLS -> {
                    for (String item : line.split("[,;|]")) {
                        if (!item.isBlank()) result.mentions(item, Context.SELF_REPORTED, true);
                    }
                }
                case PROJECT, PERSONAL_PROJECT -> {
                    var context = section == Section.PERSONAL_PROJECT ? Context.PERSONAL_PROJECT : Context.UNKNOWN;
                    var skills = result.mentions(line, context, false);
                    String title = label(line, "project|projekt");
                    if (title != null) result.add(() -> new Project(title, null, null, names(skills), null));
                    else if (skills.isEmpty()) result.partial = true;
                }
                case COURSE -> {
                    String name = label(line, "course|certification|certificate|kurs|szkolenie|certyfikat");
                    if (name != null) result.add(() -> new Course(name, null, null, null));
                    else if (CERTIFICATION.matcher(line).find()) result.add(() -> new Course(line, null, null, null));
                    else result.partial = true;
                    result.mentions(line, Context.COURSE, false);
                }
                case SUMMARY -> result.mentions(line, Context.SELF_REPORTED, false);
                case LANGUAGE -> result.add(() -> language(line));
                case NONE -> result.unrecognized = true;
                case OTHER -> result.unrecognized = true;
            }
        }
        if (section == Section.EMPLOYMENT) employment(structured, result);
        if (section == Section.EDUCATION) education(structured, result);
    }

    private static void employment(List<String> lines, Proposals result) {
        var fields = new EmploymentFields();
        for (String line : lines) {
            if (line.contains("|")) {
                var columns = line.split("\\s*\\|\\s*", -1);
                var inline = columns.length == 2 ? INLINE_PERIOD.matcher(columns[1]) : null;
                if (inline != null && inline.matches()) columns = new String[]{columns[0], inline.group(1), inline.group(2)};
                var row = columns;
                fields.flush(result);
                result.add(() -> legacy(Section.EMPLOYMENT, row));
                continue;
            }
            if (DATE_RANGE.matcher(line).matches()) {
                if (fields.period != null) fields.flush(result);
                fields.period = line;
                continue;
            }
            String role = label(line, "role|position|job title|stanowisko|rola");
            String employer = label(line, "company|employer|organization|firma|pracodawca|organizacja");
            var combined = ROLE_AT_COMPANY.matcher(line);
            if (role == null && employer == null && combined.matches() && roleTitle(combined.group(1))) {
                role = combined.group(1);
                employer = combined.group(2);
            }
            if (role == null && employer == null && roleTitle(line)) role = line;
            if (employer == null && role == null && line.length() <= 65
                    && line.matches("(?iu).+\\s+(?:ltd\\.?|inc\\.?|llc|gmbh|sp\\. z o\\.o\\.?)")) employer = line;
            if (role != null) {
                if (fields.position != null) fields.flush(result);
                fields.position = role;
                if (employer == null) continue;
            }
            if (employer != null) {
                if (fields.organization != null) fields.flush(result);
                fields.organization = employer;
            } else if (fields.position != null && fields.organization == null && line.length() <= 65
                    && line.matches("[\\p{Lu}][\\p{L}\\p{N} &.'’-]*(?:,?\\s+(?:Ltd|Inc|LLC|sp\\. z o\\.o\\.))?")
                    && TechnicalVocabulary.mentions(line, Context.UNKNOWN, false).isEmpty()) {
                fields.organization = line;
            } else if (collaboration(line) != Collaboration.UNKNOWN) {
                fields.collaboration = collaboration(line);
            } else {
                result.mentions(line, Context.UNKNOWN, false);
                if (fields.position == null || fields.organization == null) result.partial = true;
            }
        }
        fields.flush(result);
    }

    private static boolean roleTitle(String line) {
        return line.length() <= 65 && ROLE.matcher(line).find() && !line.matches(".*[.!?;].*")
                && !line.matches("(?iu)(?:built|implemented|created|maintained|led|developed|worked|wdrożenie|tworzenie|rozwój|utrzymanie)\\b.*");
    }

    private static final class EmploymentFields {
        String position;
        String organization;
        String period;
        Collaboration collaboration = Collaboration.UNKNOWN;

        void flush(Proposals result) {
            if (position != null && organization != null && period != null) {
                result.add(() -> {
                    var dates = range(period);
                    if (dates.start() == null || dates.ongoing() == null) return null;
                    return new Employment(organization, position, collaboration, dates.start(), dates.end(), dates.ongoing(), null, null);
                });
            } else if (position != null || organization != null || period != null) {
                result.partial = true;
            }
            position = organization = period = null;
            collaboration = Collaboration.UNKNOWN;
        }
    }

    private static void education(List<String> lines, Proposals result) {
        String school = null;
        String field = null;
        String period = null;
        Completion state = Completion.UNKNOWN;
        for (String line : lines) {
            String name = label(line, "university|school|institution|uczelnia|instytucja");
            if (name == null && SCHOOL.matcher(line).find() && line.length() <= 100) name = line;
            if (name != null) {
                addEducation(school, field, period, state, result);
                school = name;
                field = period = null;
                state = Completion.UNKNOWN;
                continue;
            }
            String subject = label(line, "field|field of study|subject|kierunek|kierunek studiów");
            var completion = completion(line.replaceFirst("(?iu)^(?:status|completion|ukończenie)\\s*:\\s*", ""));
            var note = COMPLETION_NOTE.matcher(subject == null ? line : subject);
            if (completion == Completion.UNKNOWN && note.matches()) {
                completion = completion(note.group(2) == null ? note.group(3) : note.group(2));
                if (completion != Completion.UNKNOWN) subject = note.group(1).strip();
            }
            if (completion != Completion.UNKNOWN) state = completion;
            if (subject != null && !DEGREE.matcher(subject).find()) field = subject;
            else if (completion != Completion.UNKNOWN) continue;
            else if (DATE_RANGE.matcher(line).matches()) period = line;
            else {
                result.mentions(line, Context.EDUCATION, false);
                result.partial = true;
            }
        }
        addEducation(school, field, period, state, result);
    }

    private static void addEducation(String school, String field, String period, Completion state, Proposals result) {
        if (school != null) {
            result.add(() -> {
                var dates = range(period);
                return new Education(school, field, dates.start(), dates.end(),
                        state == Completion.UNKNOWN && Boolean.TRUE.equals(dates.ongoing()) ? Completion.ONGOING : state);
            });
        } else if (field != null || period != null || state != Completion.UNKNOWN) {
            result.partial = true;
        }
    }

    private static String label(String line, String labels) {
        String value = line.replaceFirst("(?iu)^(?:" + labels + ")\\s*:\\s*", "");
        return value.equals(line) || value.isBlank() ? null : value;
    }

    private static List<String> names(List<Skill> skills) {
        return skills.stream().map(Skill::name).distinct().limit(10).toList();
    }

    private static Language language(String line) {
        var matcher = LANGUAGES.matcher(line);
        if (!matcher.matches()) return null;
        return new Language(matcher.group(1), proficiency(matcher.group(2)));
    }

    private static CandidateFact legacy(Section section, String[] fields) {
        String first = field(fields, 0);
        if (first == null) return null;
        String second = field(fields, 1);
        String third = field(fields, 2);
        return switch (section) {
            case EMPLOYMENT -> {
                if (second == null) yield null;
                var dates = range(third);
                if (third != null && dates.start() == null) yield null;
                yield new Employment(first, second, collaboration(field(fields, 3)), dates.start(), dates.end(), dates.ongoing(), null, null);
            }
            case PROJECT, PERSONAL_PROJECT -> second == null ? null : new Project(first, second, null,
                    third == null ? null : Arrays.asList(third.split(",")), null);
            case EDUCATION -> {
                if (second == null) yield null;
                var dates = range(third);
                var state = completion(field(fields, 3));
                yield new Education(first, second, dates.start(), dates.end(),
                        state == Completion.UNKNOWN && Boolean.TRUE.equals(dates.ongoing()) ? Completion.ONGOING : state);
            }
            case COURSE -> new Course(first, second, date(third), null);
            case LANGUAGE -> language(first + (second == null ? "" : ": " + second));
            default -> null;
        };
    }

    private static Completion completion(String value) {
        if (value == null) return Completion.UNKNOWN;
        return switch (normalized(value)) {
            case "ukończone", "ukończono", "completed", "graduated" -> Completion.COMPLETED;
            case "nieukończone", "nie ukończono", "studia nieukończone", "incomplete", "not completed", "not graduated", "did not graduate" -> Completion.INCOMPLETE;
            case "w trakcie", "w trakcie studiów", "ongoing", "in progress" -> Completion.ONGOING;
            default -> Completion.UNKNOWN;
        };
    }

    private static Collaboration collaboration(String value) {
        if (value == null) return Collaboration.UNKNOWN;
        return switch (normalized(value)) {
            case "employment", "umowa o pracę", "employment contract" -> Collaboration.EMPLOYMENT;
            case "contract", "b2b" -> Collaboration.CONTRACT;
            case "internship", "staż", "praktyki" -> Collaboration.INTERNSHIP;
            case "volunteer", "wolontariat" -> Collaboration.VOLUNTEER;
            default -> Collaboration.UNKNOWN;
        };
    }

    private static Proficiency proficiency(String value) {
        var matcher = LEVEL.matcher(value);
        if (!matcher.find()) return Proficiency.UNKNOWN;
        String first = matcher.group().toUpperCase(Locale.ROOT);
        if (matcher.find()) return Proficiency.UNKNOWN;
        return first.length() == 2 ? Proficiency.valueOf(first) : Proficiency.NATIVE;
    }

    private static String field(String[] fields, int position) {
        return position < fields.length && !fields[position].isBlank() ? fields[position].strip() : null;
    }

    private record Range(DateValue start, DateValue end, Boolean ongoing) {}

    private static Range range(String value) {
        if (value == null) return new Range(null, null, null);
        var matcher = DATE_RANGE.matcher(value);
        if (!matcher.matches()) return new Range(date(value), null, null);
        var start = date(matcher.group(1));
        String last = matcher.group(2);
        if (last.matches("(?iu)" + CURRENT)) return new Range(start, null, true);
        return new Range(start, date(last), false);
    }

    private static DateValue date(String value) {
        if (value == null || !DATE.matcher(value).matches()) return null;
        var named = NAMED_MONTH.matcher(value);
        if (named.matches()) {
            String name = normalized(named.group(1));
            for (int i = 0; i < MONTH_NAMES.size(); i++) {
                if (List.of(MONTH_NAMES.get(i).split("\\|")).contains(name))
                    return new DateValue(String.format(Locale.ROOT, "%s-%02d", named.group(2), i + 1), Precision.MONTH);
            }
        }
        var parts = value.split(value.matches("[0-9]{1,2}-[0-9]{4}") ? "-" : "[./]");
        if (parts.length == 2) {
            String year = parts[0].length() == 4 ? parts[0] : parts[1];
            String month = parts[0].length() == 4 ? parts[1] : parts[0];
            value = year + "-" + (month.length() == 1 ? "0" : "") + month;
        }
        return new DateValue(value, switch (value.length()) {
            case 4 -> Precision.YEAR;
            case 7 -> Precision.MONTH;
            default -> Precision.DAY;
        });
    }

    private static final class Proposals {
        private record SkillKey(String name, Context context) {}
        private final List<CandidateFact> facts = new ArrayList<>();
        private final LinkedHashMap<SkillKey, Skill> skills = new LinkedHashMap<>();
        boolean partial;
        boolean unrecognized;
        boolean proposalLimit;

        void add(java.util.function.Supplier<CandidateFact> parser) {
            try {
                var fact = parser.get();
                if (fact == null) partial = true;
                else if (facts.size() < MAX_PROPOSALS) facts.add(fact);
                else proposalLimit = true;
            } catch (IllegalArgumentException e) {
                partial = true;
            }
        }

        List<Skill> mentions(String line, Context context, boolean skillList) {
            var found = TechnicalVocabulary.mentions(line, context, skillList);
            if (found.isEmpty() && skillList) partial = true;
            for (Skill skill : found) {
                var key = new SkillKey(skill.name(), skill.context());
                if (skills.size() >= MAX_PROPOSALS && !skills.containsKey(key)) {
                    proposalLimit = true;
                    continue;
                }
                skills.merge(key, skill, (a, b) -> new Skill(a.name(),
                        java.util.stream.Stream.concat(a.sourceLabels().stream(), b.sourceLabels().stream())
                                .distinct().sorted().limit(8).toList(), a.category(), a.context(), null, null));
            }
            return found;
        }

        Extraction extraction(DocumentType type, ApplicationMetadata application) {
            var proposals = java.util.stream.Stream.concat(facts.stream().distinct(), skills.values().stream())
                    .limit(MAX_PROPOSALS + 1L).toList();
            if (proposals.size() > MAX_PROPOSALS) proposalLimit = true;
            var diagnostics = EnumSet.noneOf(Diagnostic.class);
            diagnostics.add(proposals.isEmpty() ? NO_RECOGNIZED_FACTS : FACTS_RECOGNIZED);
            if (partial || proposalLimit) diagnostics.add(PARTIAL_EXTRACTION);
            if (proposalLimit) diagnostics.add(PROPOSAL_LIMIT);
            if (unrecognized) diagnostics.add(UNRECOGNIZED_SECTIONS);
            return new Extraction(type, proposals.isEmpty() || partial || unrecognized || proposalLimit
                    ? ExtractionState.REVIEW_REQUIRED : ExtractionState.EXTRACTED,
                    proposals.stream().limit(MAX_PROPOSALS).toList(), List.copyOf(diagnostics), application);
        }
    }
}
