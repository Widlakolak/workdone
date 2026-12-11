package com.workdone.backend.joboffer.matching;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.configuration.Preferences.Seniority;
import com.workdone.backend.joboffer.eligibility.OfferText;
import com.workdone.backend.joboffer.eligibility.RequirementEvidence;
import com.workdone.backend.joboffer.eligibility.RequirementSections.Section;
import com.workdone.backend.profile.domain.CandidateFact.Proficiency;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.function.Consumer;

import static com.workdone.backend.joboffer.eligibility.RequirementEvidence.Strength.*;
import static com.workdone.backend.joboffer.eligibility.RequirementSections.*;
import static com.workdone.backend.joboffer.matching.MatchingVocabulary.*;

public record OfferRequirements(List<Role> roles, Seniority seniority, boolean seniorityConflict,
                                List<Skill> skills, List<Experience> experience, List<Degree> degrees,
                                List<Language> languages, List<String> responsibilities, List<String> transfers,
                                List<String> ambiguous) {
    private static final int MAX_ITEMS = 24;
    private static final Pattern DEGREE = pattern("degree|bachelor|master|dyplom|wyksztalcenie wyzsze|licencjat|magister|phd|doctorate|doktor");
    private static final String OR = "and\\s*/\\s*or|i\\s*/\\s*lub|or|lub|albo|badz";
    private static final Pattern ALTERNATIVE = pattern(OR);
    private static final Pattern CONJUNCTION = pattern("and|i|oraz");
    private static final Pattern COORDINATED_REQUIREMENT = Pattern.compile(",\\s*(?:and|oraz)\\s+");
    private static final Pattern PLUS = Pattern.compile("\\s*[,;]?\\s+(?:plus|do tego|dodatkowo)\\s+|\\s+\\+\\s+");
    private static final Pattern SLASH = Pattern.compile("(?<=[\\p{L}\\p{N}])\\s*/\\s*(?=[\\p{L}\\p{N}])");
    private static final Pattern TECHNOLOGY_LEVEL = Pattern.compile(
            "(?:(?:level|poziom)\\s*:?\\s*)?(?:beginner|basic|junior|regular|middle|mid|intermediate|senior|lead|"
            + "advanced|expert|podstawowy|sredniozaawansowany|zaawansowany|ekspert)");
    private static final Pattern LIST_SEPARATOR = Pattern.compile("[,|]\\s*$");
    private static final Pattern ROW_PUNCTUATION = Pattern.compile("^[\\s:.(\\[]+|[\\s.!?…\\])]+$");
    private static final Pattern COMMERCIAL = pattern("commercial|komercyjn\\p{L}*");
    private static final Pattern YEAR_RANGE = Pattern.compile("(?<=\\d)[\\h]*[-–—−][\\h]*(?=\\d)");
    private static final Map<String, Pattern> TRANSFER = Map.of(
            "API_TESTING", pattern("api testing|testy api|testowani[eu] api|integration testing|testy integracyjne"),
            "DATA_TRANSFORMATION", pattern("(?:xml|json|data|danych) (?:transformation|transformacja)|transformacj\\p{L}* (?:xml|json|danych)"),
            "SQL_REPORTING", pattern("sql reporting|raportowani\\p{L}* sql|raport\\p{L}* w sql"),
            "REGRESSION_TESTING", pattern("regression testing|testy regresji|testy regresyjne"),
            "APPLICATION_SUPPORT", pattern("application support|wsparcie aplikacji|deployment|wdrazanie"),
            "CONFIGURATION", pattern("configuration|konfiguracja|configuration management|wdrozenia"));

    public record Skill(String id, List<String> alternatives, RequirementEvidence.Strength strength, boolean commercial) {}
    public record Experience(String id, List<String> skills, RequirementEvidence.ExperienceRequirement requirement) {}
    public record Degree(String id, RequirementEvidence.DegreeRequirement requirement, Integer minimumLevel) {}
    public record Language(String id, String language, Proficiency minimum, RequirementEvidence.Strength strength) {}
    record Analysis(OfferRequirements requirements, RoleRecognition.Result recognition) {}
    private record SkillMention(Skill skill, String listingLabel) {}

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

    private static Analysis extract(JobOfferRecord offer, Consumer<String> semanticPhrase) {
        var seniority = RequirementEvidence.seniority(offer);
        var mentions = new ArrayList<SkillMention>();
        var alternativeSkills = new HashSet<String>();
        var experience = new ArrayList<Experience>();
        var degrees = new ArrayList<Degree>();
        var languages = new ArrayList<Language>();
        var duties = new ArrayList<String>();
        var transfers = new ArrayList<String>();
        var ambiguous = new ArrayList<String>();
        var excludedSkills = new HashSet<String>();
        var recognition = new RoleRecognition();
        boolean freelance = RoleRecognition.isFreelance(offer);
        boolean degreeNegated = false;
        Section section = Section.NONE;
        var document = OfferText.requirements(offer.rawDescription());
        var lines = document.lines();
        var statedRoles = new ArrayList<String>();
        boolean allowBodyRole = document.limits().isEmpty() && !document.footerAgentInstruction()
                && !agentInstruction(lines.stream().map(OfferText.Line::text).map(MatchingVocabulary::fold)
                        .collect(java.util.stream.Collectors.joining(" ")));
        boolean preamble = true;
        for (int index = 0; index < lines.size(); index++) {
            var line = lines.get(index);
            String ref = "line-" + (index + 1);
            if (line.omitted()) {
                if (section == Section.REQUIRED) addBounded(ambiguous, List.of(ref));
                section = Section.OTHER;
                preamble = false;
                continue;
            }
            String part = normalizedPart(unlabel(line.text()));
            boolean roleField = RoleRecognition.roleField(part);
            if (agentInstruction(part)) break;
            if (!allowBodyRole && index + 1 < lines.size()) {
                var next = normalizedPart(lines.get(index + 1).text());
                if (!agentInstruction(next) && agentInstruction(part + " " + next)) break;
            }
            if (preamble && index < 12) {
                var declared = RoleRecognition.statedRole(part);
                if (!declared.isEmpty()) statedRoles.add(declared);
                else if (roleField) allowBodyRole = false;
            }
            if (roleField) continue;

            var heading = heading(line);
            String phrase = heading == null ? line.text() : heading.content();
            if (heading != null) {
                preamble = false;
                section = heading.section();
                part = normalizedPart(phrase);
            }
            if (part.isBlank() || technologyLevel(part)) continue;
            if (section == Section.PROJECT && freelance) recognition.duty(part);
            if (ignored(section)) continue;
            var strength = strength(part, section);
            if (section == Section.RESPONSIBILITIES) {
                if (semanticPhrase != null) semanticPhrase.accept(phrase);
                addBounded(duties, List.of(ref));
                addBounded(duties, MatchingVocabulary.skills(part));
                addBounded(transfers, transferTags(part));
                if (!negated(part) && strength != PREFERRED) recognition.duty(part);
                continue;
            }
            if (section == Section.TECHNOLOGY) {
                if (!negated(part) && strength != PREFERRED) recognition.listingTechnology(part);
                continue;
            }

            // Join only a bare language label and the immediately following standalone level.
            if (LanguageRequirements.label(part) && index + 1 < lines.size()) {
                var next = lines.get(index + 1);
                var level = normalizedPart(unlabel(next.text()));
                if (!next.heading() && !next.omitted() && LanguageRequirements.levelLine(level)) {
                    part = part.replaceFirst("[:.]$", "") + " " + level;
                    phrase += " " + next.text();
                    index++;
                }
            }
            if (negated(part)) {
                excludedSkills.addAll(MatchingVocabulary.skills(part));
                degreeNegated |= DEGREE.matcher(part).find();
                if (explicitlyRequired(part) && (part.contains(" but ") || part.contains(" ale "))) addBounded(ambiguous, List.of(ref));
                continue;
            }
            if (semanticPhrase != null && strength != UNSPECIFIED) semanticPhrase.accept(phrase);
            if (strength == UNSPECIFIED && section == Section.NONE) recognition.duty(part);
            var clauses = requirementClauses(part);
            var next = clauses.size() == 1 && index + 1 < lines.size() ? lines.get(index + 1) : null;
            for (String clause : clauses) {
                var extracted = RequirementEvidence.statement(clause, strength, next);
                var hits = skillHits(clause);
                boolean alternative = ALTERNATIVE.matcher(clause).find();
                boolean slash = !hits.isEmpty() && hasSlashOutsideAlias(clause, hits) && !alternative;
                if (strength == REQUIRED && (alternative || slash)) {
                    hits.forEach(hit -> alternativeSkills.add(hit.value()));
                }
                var language = LanguageRequirements.parse(clause, ref, strength);
                if (section == Section.LANGUAGES || strength == UNSPECIFIED && LanguageRequirements.listingRow(clause)
                        || strength != UNSPECIFIED) {
                    if (language.ambiguous() || alternative && !language.values().isEmpty()) {
                        if (strength == REQUIRED) addBounded(ambiguous, List.of(ref));
                        continue;
                    }
                    language.values().forEach(value -> LanguageRequirements.add(languages, value));
                }
                if (section == Section.LANGUAGES) continue;

                var groups = groups(clause, hits, extracted, slash);
                if (groups == null) {
                    if (strength == REQUIRED) addBounded(ambiguous, List.of(ref));
                    continue;
                }
                boolean flatListing = clauses.size() == 1 && strength == REQUIRED && !alternative && listingRow(clause, hits);
                if (strength == REQUIRED && !alternative && !flatListing) recognition.requirement(clause, freelance);
                if (strength != UNSPECIFIED) {
                    boolean commercial = COMMERCIAL.matcher(clause).find();
                    for (var group : groups) {
                        String label = flatListing ? hits.stream().filter(hit -> hit.value().equals(group.getFirst()))
                                .findFirst().map(hit -> clause.substring(hit.start(), hit.end())).orElseThrow() : null;
                        mentions.add(new SkillMention(skill(group, strength, commercial, ref), label));
                    }
                    addBounded(transfers, transferTags(clause));
                }
                if (strength == REQUIRED && unresolved(clause, groups, extracted, !language.values().isEmpty())) {
                    addBounded(ambiguous, List.of(ref));
                }
                if (extracted.usedContinuation() && groups.size() <= 1) index++;
                for (var req : extracted.experience()) {
                    if (groups.size() > 1 || extracted.experience().size() > 1) {
                        if (strength == REQUIRED) addBounded(ambiguous, List.of(ref));
                        continue;
                    }
                    var linked = groups.isEmpty() ? List.<String>of() : groups.getFirst();
                    if (experience.size() < 8 && experience.stream().noneMatch(previous ->
                            previous.skills().equals(linked) && previous.requirement().equals(req))) {
                        experience.add(new Experience(ref + "-experience-" + experience.size(), linked, req));
                    }
                }
                for (var req : extracted.degrees()) {
                    Integer level = degreeLevel(clause);
                    if (degrees.size() < 4 && degrees.stream().noneMatch(previous ->
                            java.util.Objects.equals(previous.minimumLevel(), level) && previous.requirement().equals(req))) {
                        degrees.add(new Degree(ref + "-degree-" + degrees.size(), req, level));
                    }
                }
            }
        }
        if (section == Section.REQUIRED && (document.limits().contains(OfferText.TextLimit.LINE_COUNT)
                || document.limits().contains(OfferText.TextLimit.DESCRIPTION_LENGTH))) {
            addBounded(ambiguous, List.of("line-" + (lines.size() + 1)));
        }
        // Filter repeated listing rows after reading the alternatives, regardless of section order.
        var skills = new LinkedHashMap<List<String>, Skill>();
        for (var mention : mentions) {
            var skill = mention.skill();
            if (mention.listingLabel() != null) {
                String technology = skill.alternatives().getFirst();
                if (alternativeSkills.stream().anyMatch(arm -> exactSkill(technology, arm))) continue;
                recognition.requirement(mention.listingLabel(), freelance);
            }
            addSkill(skills, skill);
        }
        addListing(offer, skills, languages);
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
        var requiredSingles = skills.values().stream().filter(skill -> skill.strength() == REQUIRED && skill.alternatives().size() == 1)
                .map(skill -> skill.alternatives().getFirst()).collect(java.util.stream.Collectors.toSet());
        var distinctSkills = skills.values().stream().filter(skill -> skill.alternatives().size() != 1
                || !skill.alternatives().getFirst().equals("JAVA")
                || !requiredSingles.stream().anyMatch(value -> value.startsWith("JAVA_"))).toList();
        recognition.projectScope(offer);
        var recognized = recognition.recognize(offer, allowBodyRole ? statedRoles : List.of());
        var requirements = new OfferRequirements(recognized.roles(), seniority.seniority(), seniority.seniorityConflict(),
                distinctSkills, List.copyOf(experience), List.copyOf(degrees), List.copyOf(languages),
                List.copyOf(duties), List.copyOf(transfers), List.copyOf(ambiguous));
        return new Analysis(requirements, recognized);
    }

    private static void addListing(JobOfferRecord offer, Map<List<String>, Skill> skills, List<Language> languages) {
        var metadata = offer.sourceMetadata();
        if (metadata == null || Boolean.TRUE.equals(metadata.technologyInferred()) || metadata.listing() == null
                || metadata.listing().skills() == null) return;
        var listed = metadata.listing().skills();
        for (int i = 0; i < Math.min(listed.size(), 40); i++) {
            var entry = listed.get(i);
            String ref = "listing-" + (i + 1);
            LanguageRequirements.listing(languages, entry, ref);
            // Listing proficiency labels describe the technology. Only an explicit preference sets strength.
            if (entry.preferred()) {
                String name = fold(entry.name());
                var hits = skillHits(name);
                if (hits.size() == 1 && hits.getFirst().start() == 0 && hits.getFirst().end() == name.length()) {
                    addSkill(skills, skill(List.of(hits.getFirst().value()), PREFERRED, false, ref));
                }
            }
        }
    }

    private static Skill skill(List<String> group, RequirementEvidence.Strength strength, boolean commercial, String ref) {
        return new Skill(ref + "-skill-" + group.getFirst(), group, strength, commercial);
    }

    private static void addSkill(Map<List<String>, Skill> skills, Skill item) {
        var group = item.alternatives();
        if (skills.size() >= MAX_ITEMS && !skills.containsKey(group)) return;
        skills.merge(group, item, (before, next) -> before.strength().compareTo(next.strength()) < 0
                || before.strength() == next.strength() && !next.commercial() ? before : next);
    }

    private static String normalizedPart(String text) {
        return fold(YEAR_RANGE.matcher(text).replaceAll("−"));
    }

    static List<String> transferTags(String text) {
        String normalized = fold(text);
        return TRANSFER.entrySet().stream().filter(entry -> entry.getValue().matcher(normalized).find())
                .map(Map.Entry::getKey).sorted().toList();
    }

    private static boolean unresolved(String part, List<List<String>> groups, RequirementEvidence.Statement evidence, boolean language) {
        if (part.codePoints().noneMatch(Character::isLetterOrDigit) || !evidence.experience().isEmpty()
                || !evidence.degrees().isEmpty() || language || !transferTags(part).isEmpty()) return false;
        if (groups.isEmpty()) return MatchingVocabulary.roles(part).isEmpty();
        return CONJUNCTION.splitAsStream(ALTERNATIVE.matcher(part).replaceAll(" "))
                .map(String::strip).filter(value -> value.length() > 2)
                .anyMatch(value -> MatchingVocabulary.skills(value).isEmpty() && MatchingVocabulary.roles(value).isEmpty());
    }

    private static List<String> requirementClauses(String part) {
        var clauses = new ArrayList<String>();
        for (String clause : PLUS.split(part)) {
            var conjunction = COORDINATED_REQUIREMENT.matcher(clause);
            if (conjunction.find()) {
                String prefix = clause.substring(0, conjunction.start()).stripTrailing();
                String suffix = clause.substring(conjunction.end());
                if (endsWithFlatAlternative(prefix) && !ALTERNATIVE.matcher(suffix).find()) {
                    clauses.add(prefix);
                    clauses.add(suffix);
                    continue;
                }
            }
            clauses.add(clause);
        }
        return clauses;
    }

    // Only a completed, unparenthesized alternative can precede an independent comma-and clause.
    private static boolean endsWithFlatAlternative(String prefix) {
        if (!ALTERNATIVE.matcher(prefix).find() || prefix.contains("(") || prefix.contains(")")) return false;
        var hits = skillHits(prefix);
        return !hits.isEmpty() && hits.getLast().end() == prefix.length() && flatAlternative(prefix, hits) != null;
    }

    // The existing model can represent conjunctions of flat alternatives. A mixed or
    // incomplete clause stays unresolved so individual branches cannot become hard gates.
    private static List<List<String>> groups(String part, List<Hit<String>> hits, RequirementEvidence.Statement evidence, boolean slash) {
        var alternatives = ALTERNATIVE.matcher(part);
        if (alternatives.find()) {
            boolean equivalence = evidence.degrees().stream().anyMatch(value -> Boolean.TRUE.equals(value.equivalentExperienceAccepted()))
                    || evidence.experience().stream().anyMatch(value -> Boolean.TRUE.equals(value.equivalentExperienceAccepted()));
            if (equivalence && hits.isEmpty() && !alternatives.find()) return List.of();
            if (!evidence.degrees().isEmpty() || !evidence.experience().isEmpty()) return null;
            var group = flatAlternative(part, hits);
            return group == null ? null : List.of(group);
        }
        if (slash) return null;
        return hits.stream().map(Hit::value).distinct().limit(MAX_ITEMS).map(List::of).toList();
    }

    private static List<String> flatAlternative(String part, List<Hit<String>> hits) {
        var branches = ALTERNATIVE.split(part, -1);
        if (hits.size() != branches.length || CONJUNCTION.matcher(ALTERNATIVE.matcher(part).replaceAll(" ")).find()
                || branches[0].contains(",") || part.contains("(") || part.contains(")")) return null;
        var values = new ArrayList<String>();
        for (String branch : branches) {
            var hit = skillHits(branch);
            if (hit.size() != 1 || hasSlashOutsideAlias(branch, hit)) return null;
            values.add(hit.getFirst().value());
        }
        return values.stream().distinct().sorted().toList();
    }

    private static boolean technologyLevel(String text) {
        return TECHNOLOGY_LEVEL.matcher(ROW_PUNCTUATION.matcher(text).replaceAll("")).matches();
    }

    // A row is made of technology labels, optionally followed by levels, and list punctuation.
    private static boolean listingRow(String text, List<Hit<String>> hits) {
        if (hits.isEmpty() || hits.getFirst().start() != 0) return false;
        int end = hits.getFirst().end();
        for (var hit : hits.subList(1, hits.size())) {
            String gap = text.substring(end, hit.start());
            var separator = LIST_SEPARATOR.matcher(gap);
            if (!separator.find() || !listingSuffix(gap.substring(0, separator.start()))) return false;
            end = hit.end();
        }
        return listingSuffix(text.substring(end));
    }

    private static boolean listingSuffix(String text) {
        String suffix = ROW_PUNCTUATION.matcher(text).replaceAll("");
        return suffix.isEmpty() || TECHNOLOGY_LEVEL.matcher(suffix).matches();
    }

    private static boolean hasSlashOutsideAlias(String part, List<Hit<String>> hits) {
        var separators = SLASH.matcher(part);
        while (separators.find()) {
            int start = separators.start();
            if (hits.stream().noneMatch(hit -> hit.start() < start && start < hit.end())) return true;
        }
        return false;
    }

    private static Integer degreeLevel(String value) {
        if (pattern("master(?:'s)?|magister").matcher(value).find()) return 2;
        if (pattern("bachelor(?:'s)?|licencjat").matcher(value).find()) return 1;
        if (pattern("phd|doctorate|doktor").matcher(value).find()) return 3;
        return null;
    }

    private static void addBounded(List<String> list, List<String> values) {
        for (String value : values) if (list.size() < MAX_ITEMS && !list.contains(value)) list.add(value);
    }

    static Pattern pattern(String value) {
        return Pattern.compile("(?<![\\p{L}\\p{N}_])(?:" + value + ")(?![\\p{L}\\p{N}_])");
    }
}
