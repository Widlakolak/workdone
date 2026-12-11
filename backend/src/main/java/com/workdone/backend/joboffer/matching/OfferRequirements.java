package com.workdone.backend.joboffer.matching;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.configuration.Preferences.Seniority;
import com.workdone.backend.joboffer.eligibility.OfferText;
import com.workdone.backend.joboffer.eligibility.RequirementEvidence;
import com.workdone.backend.profile.domain.CandidateFact.Proficiency;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static com.workdone.backend.joboffer.eligibility.RequirementEvidence.Strength.*;
import static com.workdone.backend.joboffer.matching.MatchingVocabulary.*;

public record OfferRequirements(List<Role> roles, Seniority seniority, boolean seniorityConflict,
                                List<Skill> skills, List<Experience> experience, List<Degree> degrees,
                                List<Language> languages, List<String> responsibilities, List<String> transfers,
                                List<String> ambiguous) {
    private static final int MAX_ITEMS = 24;
    private static final int MAX_LINES = 180;
    private static final Pattern HEAD = Pattern.compile("^[-*• #]*(requirements|must have|required skills|qualifications|"
            + "wymagania konieczne|wymagania|oczekiwania|nice to have|preferred qualifications|preferred skills|mile widziane|"
            + "dodatkowe atuty|responsibilities|zakres obowiazkow|obowiazki|scope of work|project scope|zakres prac|"
            + "about us|about the company|about the product|o nas|o firmie|o produkcie|benefits|oferujemy|technology stack|technologie|"
            + "other (?:jobs|openings|vacancies|roles|positions|projects)|(?:inne|pozostale) (?:oferty|stanowiska|projekty))\\s*(?::\\s*(.*))?$");
    private static final Pattern ROLE = Pattern.compile("^(?:role|job title|stanowisko)\\s*:\\s*(.+)$");
    private static final Pattern PREFER = pattern("preferred|nice to have|desirable|mile widzian\\p{L}*|preferowan\\p{L}*|atut");
    private static final Pattern REQUIRE = pattern("required|must have|must know|at least|minimum|wymagan\\p{L}*|co najmniej");
    private static final Pattern NEGATION = pattern("not required|no .* required|do not require|not necessary|niewymagan\\p{L}*|nie wymagamy|nie jest wymagan\\p{L}*|bez wymaganego");
    private static final Pattern DEGREE = pattern("degree|bachelor|master|dyplom|wyksztalcenie wyzsze|licencjat|magister");
    private static final Pattern ALTERNATIVE = pattern("or|lub|albo");
    private static final Pattern CONJUNCTION = pattern("and|or|i|lub|albo");
    private static final Pattern COMMERCIAL = pattern("commercial|komercyjn\\p{L}*");
    private static final Pattern LANGUAGE = Pattern.compile("\\b(english|angielski\\p{L}*|polish|polski\\p{L}*|german|niemiecki\\p{L}*)\\b");
    private static final Pattern CEFR = pattern("[abc][12]|native|fluent|biegly|biegla");
    private static final Map<String, Pattern> TRANSFER = Map.of(
            "API_TESTING", pattern("api testing|testy api|testowanie api|integration testing|testy integracyjne"),
            "DATA_TRANSFORMATION", pattern("(?:xml|json|data|danych) (?:transformation|transformacja)|transformacj\\p{L}* (?:xml|json|danych)"),
            "SQL_REPORTING", pattern("sql reporting|raportowani\\p{L}* sql|raport\\p{L}* w sql"),
            "REGRESSION_TESTING", pattern("regression testing|testy regresji|testy regresyjne"),
            "APPLICATION_SUPPORT", pattern("application support|wsparcie aplikacji|deployment|wdrazanie"),
            "CONFIGURATION", pattern("configuration|konfiguracja|configuration management|wdrozenia"));
    private enum Section { NONE, REQUIRED, PREFERRED, RESPONSIBILITIES, IGNORE }

    public record Skill(String id, List<String> alternatives, RequirementEvidence.Strength strength, boolean commercial) {}
    public record Experience(String id, List<String> skills, RequirementEvidence.ExperienceRequirement requirement) {}
    public record Degree(String id, RequirementEvidence.DegreeRequirement requirement, Integer minimumLevel) {}
    public record Language(String id, String language, Proficiency minimum, RequirementEvidence.Strength strength) {}
    record Analysis(OfferRequirements requirements, RoleRecognition.Result recognition) {}

    public static OfferRequirements extract(JobOfferRecord offer) {
        return analyze(offer).requirements();
    }

    static Analysis analyze(JobOfferRecord offer) {
        return extract(offer, null);
    }

    public static List<String> semanticPhrases(JobOfferRecord offer) {
        var phrases = new ArrayList<String>();
        extract(offer, phrase -> addBounded(phrases, List.of(phrase)));
        return List.copyOf(phrases);
    }

    private static Analysis extract(JobOfferRecord offer, java.util.function.Consumer<String> semanticPhrase) {
        var seniority = RequirementEvidence.extract(offer, "", null);
        var skills = new LinkedHashMap<List<String>, Skill>();
        var experience = new ArrayList<Experience>();
        var degrees = new ArrayList<Degree>();
        var languages = new ArrayList<Language>();
        var duties = new ArrayList<String>();
        var transfers = new ArrayList<String>();
        var ambiguous = new ArrayList<String>();
        var excludedSkills = new java.util.HashSet<String>();
        var recognition = new RoleRecognition();
        boolean freelance = RoleRecognition.isFreelance(offer);
        boolean degreeNegated = false;
        Section section = Section.NONE;
        String description = OfferText.text(offer.rawDescription());
        int index = 0;
        for (String line : description.split("\\R|;")) {
            if (++index > MAX_LINES) break;
            String phrase = semanticPhrase == null ? "" : line;
            String normalized = fold(line.substring(0, Math.min(800, line.length())));
            if (normalized.isEmpty()) continue;
            if (ROLE.matcher(normalized).matches()) continue;
            var header = HEAD.matcher(normalized);
            if (header.matches()) {
                section = section(header.group(1));
                normalized = header.group(2) == null ? "" : header.group(2);
                if (normalized.isBlank()) continue;
                int colon = phrase.indexOf(':');
                if (colon >= 0) phrase = phrase.substring(colon + 1);
            }
            if (section == Section.IGNORE) continue;
            if (semanticPhrase != null && (section == Section.RESPONSIBILITIES || section == Section.REQUIRED
                    || section == Section.PREFERRED || REQUIRE.matcher(normalized).find() || PREFER.matcher(normalized).find()))
                semanticPhrase.accept(phrase);
            for (String part : normalized.split("(?<=[.!?])\\s+")) {
                if (RoleRecognition.agentInstruction(part)) continue;
                if (section == Section.RESPONSIBILITIES) {
                    addBounded(duties, List.of("line-" + index));
                    addBounded(duties, MatchingVocabulary.skills(part));
                    addBounded(transfers, transferTags(part));
                    if (!NEGATION.matcher(part).find() && !PREFER.matcher(part).find()) recognition.duty(part);
                    continue;
                }
                var strength = PREFER.matcher(part).find() || section == Section.PREFERRED ? PREFERRED
                        : REQUIRE.matcher(part).find() || section == Section.REQUIRED ? REQUIRED : UNSPECIFIED;
                String ref = "line-" + index;
                if (NEGATION.matcher(part).find()) {
                    excludedSkills.addAll(MatchingVocabulary.skills(part));
                    degreeNegated |= DEGREE.matcher(part).find();
                    if (REQUIRE.matcher(part).find() && (part.contains(" but ") || part.contains(" ale "))) addBounded(ambiguous, List.of(ref));
                    continue;
                }
                if (strength == UNSPECIFIED) {
                    recognition.duty(part);
                    continue;
                }
                if (strength == REQUIRED && !ALTERNATIVE.matcher(part).find()) recognition.requirement(part, freelance);
                var groups = groups(part);
                for (var group : groups) {
                    if (skills.size() >= MAX_ITEMS && !skills.containsKey(group)) break;
                    var item = new Skill(ref + "-skill-" + group.getFirst(), group, strength, COMMERCIAL.matcher(part).find());
                    skills.merge(group, item, (before, next) -> before.strength() == REQUIRED
                            ? (next.commercial() && next.strength() == REQUIRED ? next : before) : next);
                }
                var extracted = RequirementEvidence.extract(offer, (strength == REQUIRED ? "required " : "preferred ") + part, null);
                if (strength == REQUIRED && unresolved(part, groups, extracted)) addBounded(ambiguous, List.of(ref));
                if (experience.size() < 8) for (var req : extracted.experience()) {
                    if (experience.size() >= 8) break;
                    if (groups.size() > 1) {
                        if (strength == REQUIRED) addBounded(ambiguous, List.of(ref));
                        continue;
                    }
                    var linked = groups.isEmpty() ? List.<String>of() : groups.getFirst();
                    experience.add(new Experience(ref + "-experience-" + experience.size(), linked, req));
                }
                if (degrees.size() < 4) for (var req : extracted.degrees()) {
                    if (degrees.size() >= 4) break;
                    degrees.add(new Degree(ref + "-degree-" + degrees.size(), req, degreeLevel(part)));
                }
                var language = LANGUAGE.matcher(part);
                if (ALTERNATIVE.matcher(part).find() && language.results().limit(2).count() > 1) {
                    if (strength == REQUIRED) addBounded(ambiguous, List.of(ref));
                    continue;
                }
                language.reset();
                while (language.find() && languages.size() < 8) {
                    var value = language.group(1);
                    String key = value.startsWith("angielski") || value.equals("english") ? "angielski"
                            : value.startsWith("niemiecki") || value.equals("german") ? "niemiecki" : "polski";
                    var proficiency = CEFR.matcher(part);
                    Proficiency minimum = Proficiency.UNKNOWN;
                    if (proficiency.find()) {
                        var level = proficiency.group();
                        if (!proficiency.find()) minimum = switch (level) {
                            case "native" -> Proficiency.NATIVE;
                            case "fluent", "biegly", "biegla" -> Proficiency.C1;
                            default -> Proficiency.valueOf(level.toUpperCase(java.util.Locale.ROOT));
                        };
                    }
                    languages.add(new Language(ref + "-language-" + key, key, minimum, strength));
                }
                addBounded(transfers, transferTags(part));
            }
        }
        var requiredSingles = skills.values().stream().filter(skill -> skill.strength() == REQUIRED && skill.alternatives().size() == 1)
                .map(skill -> skill.alternatives().getFirst()).collect(java.util.stream.Collectors.toSet());
        skills.values().removeIf(skill -> {
            boolean contradictory = skill.alternatives().stream().anyMatch(excludedSkills::contains);
            if (contradictory && skill.strength() == REQUIRED) addBounded(ambiguous, List.of(skill.id()));
            return contradictory;
        });
        if (degreeNegated && !degrees.isEmpty()) {
            degrees.stream().filter(degree -> degree.requirement().strength() == REQUIRED)
                    .forEach(degree -> addBounded(ambiguous, List.of(degree.id())));
            degrees.clear();
        }
        var distinctSkills = skills.values().stream().filter(skill -> skill.alternatives().size() != 1
                || !skill.alternatives().getFirst().equals("JAVA")
                || !requiredSingles.stream().anyMatch(value -> value.startsWith("JAVA_"))).toList();
        recognition.projectScope(offer);
        var recognized = recognition.recognize(offer);
        var requirements = new OfferRequirements(recognized.roles(), seniority.seniority(), seniority.seniorityConflict(),
                distinctSkills, List.copyOf(experience), List.copyOf(degrees), List.copyOf(languages),
                List.copyOf(duties), List.copyOf(transfers), List.copyOf(ambiguous));
        return new Analysis(requirements, recognized);
    }

    static List<String> transferTags(String text) {
        String normalized = fold(text);
        return TRANSFER.entrySet().stream().filter(entry -> entry.getValue().matcher(normalized).find())
                .map(Map.Entry::getKey).sorted().toList();
    }

    private static boolean unresolved(String part, List<List<String>> groups, RequirementEvidence evidence) {
        if (part.codePoints().noneMatch(Character::isLetterOrDigit)
                || !evidence.experience().isEmpty() || !evidence.degrees().isEmpty()
                || LANGUAGE.matcher(part).find() || !transferTags(part).isEmpty()) return false;
        if (groups.isEmpty()) return MatchingVocabulary.roles(part).isEmpty();
        return CONJUNCTION.splitAsStream(part).map(String::strip).filter(value -> value.length() > 2)
                .anyMatch(value -> MatchingVocabulary.skills(value).isEmpty() && MatchingVocabulary.roles(value).isEmpty());
    }

    private static List<List<String>> groups(String part) {
        var hits = skillHits(part);
        var result = new ArrayList<List<String>>();
        for (int i = 0; i < hits.size() && result.size() < MAX_ITEMS; i++) {
            var group = new ArrayList<String>();
            var current = hits.get(i);
            group.add(current.value());
            while (i + 1 < hits.size()) {
                var next = hits.get(i + 1);
                var connector = part.substring(current.end(), next.start()).strip();
                if (!ALTERNATIVE.matcher(connector).matches()) break;
                group.add(next.value());
                current = next;
                i++;
            }
            result.add(group.stream().distinct().sorted().toList());
        }
        return result;
    }

    private static Integer degreeLevel(String value) {
        if (pattern("master(?:'s)?|magister").matcher(value).find()) return 2;
        if (pattern("bachelor(?:'s)?|licencjat").matcher(value).find()) return 1;
        if (pattern("phd|doctorate|doktor").matcher(value).find()) return 3;
        return null;
    }

    private static Section section(String header) {
        return switch (header) {
            case "requirements", "must have", "required skills", "qualifications", "wymagania konieczne",
                 "wymagania", "oczekiwania" -> Section.REQUIRED;
            case "nice to have", "preferred qualifications", "preferred skills", "mile widziane", "dodatkowe atuty" -> Section.PREFERRED;
            case "responsibilities", "zakres obowiazkow", "obowiazki", "scope of work", "project scope", "zakres prac" -> Section.RESPONSIBILITIES;
            default -> Section.IGNORE;
        };
    }

    private static void addBounded(List<String> list, List<String> values) {
        for (String value : values) if (list.size() < MAX_ITEMS && !list.contains(value)) list.add(value);
    }

    private static Pattern pattern(String value) {
        return Pattern.compile("(?<![\\p{L}\\p{N}_])(?:" + value + ")(?![\\p{L}\\p{N}_])");
    }
}
