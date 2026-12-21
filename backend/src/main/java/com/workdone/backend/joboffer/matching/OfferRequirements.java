package com.workdone.backend.joboffer.matching;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.configuration.Preferences.Seniority;
import com.workdone.backend.joboffer.eligibility.OfferText;
import com.workdone.backend.joboffer.eligibility.RequirementEvidence;
import com.workdone.backend.joboffer.eligibility.RequirementEvidence.ExperienceKind;
import com.workdone.backend.joboffer.eligibility.RequirementSections.Section;
import com.workdone.backend.profile.domain.CandidateFact.Proficiency;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;
import java.util.regex.Pattern;
import java.util.function.Consumer;

import static com.workdone.backend.joboffer.eligibility.RequirementEvidence.Strength.*;
import static com.workdone.backend.joboffer.eligibility.RequirementSections.*;
import static com.workdone.backend.joboffer.matching.MatchingVocabulary.*;

public record OfferRequirements(List<Role> roles, Seniority seniority, boolean seniorityConflict,
                                List<Skill> skills, List<Experience> experience, List<Degree> degrees,
                                List<Language> languages, List<String> responsibilities, List<String> transfers,
                                List<String> ambiguous, @JsonInclude(JsonInclude.Include.NON_EMPTY) Map<String, ExperienceKind> requiredTransfers) {
    public OfferRequirements {
        requiredTransfers = requiredTransfers == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(requiredTransfers));
    }
    private static final int MAX_ITEMS = 24;
    private static final Pattern DEGREE = pattern("degree|bachelor|beng|master|dyplom|tytul inzyniera|higher education|"
            + "wyzsze wyksztalcenie|wyksztalcenie wyzsze|licencjat|magister|phd|doctorate|doktor");
    private static final String OR = "and\\s*/\\s*or|i\\s*/\\s*lub|or|lub|albo|badz";
    private static final Pattern ALTERNATIVE = pattern(OR);
    private static final Pattern CONJUNCTION = pattern("and|i|oraz");
    private static final Pattern SLASH = Pattern.compile("(?<=[\\p{L}\\p{N}])\\s*/\\s*(?=[\\p{L}\\p{N}])");
    private static final Pattern TECHNOLOGY_LEVEL = Pattern.compile(
            "(?:(?:level|poziom)\\s*:?\\s*)?(?:beginner|basic|junior|regular|middle|mid|medior|intermediate|senior|lead|"
            + "advanced|expert|podstawowy|sredniozaawansowany|zaawansowany|ekspert)");
    private static final Pattern LIST_SEPARATOR = Pattern.compile("[,|]\\s*$");
    private static final Pattern ROW_PUNCTUATION = Pattern.compile("^[\\s:.(\\[]+|[\\s.!?…\\])]+$");
    private static final Pattern COMMERCIAL = pattern("commercial|komercyjn\\p{L}*");
    private static final Pattern PERSONAL_PROJECT = pattern("(?:in|on) (?:a )?(?:personal|own) projects?|w projektach wlasnych|w projekcie wlasnym");
    private static final Pattern DEVELOPMENT = pattern("software (?:development|engineering)|tworzeni\\p{L}* oprogramowania");
    private static final Pattern BACKEND_AREA = pattern("backend");
    private static final Pattern FRONTEND_AREA = pattern("frontend");
    private static final Pattern SUPPORT = pattern("it support|wsparci\\p{L}* it");
    private static final Pattern DURATION_WITH_EXPERIENCE = pattern("\\d+\\+? (?:years?|yrs?|months?|lat|lata|rok|miesiecy|miesiace)"
            + " .{0,80}(?:experience|doswiadczeni\\p{L}*)");
    private static final Pattern YEAR_RANGE = Pattern.compile("(?<=\\d)[\\h]*[-–—−][\\h]*(?=\\d)");
    private static final Map<String, Pattern> TRANSFER = Map.of(
            "API_TESTING", pattern("api test(?:s|ing)|test(?:ed|ing)? (?:rest )?apis?|testy (?:rest )?api|testowa\\p{L}* (?:rest )?api|integration testing|testy integracyjne"),
            "DATA_TRANSFORMATION", pattern("(?:xml|json|data|danych) (?:transformation|transformacja)|transformacj\\p{L}* (?:xml|json|danych)"),
            "SQL_REPORTING", pattern("sql reporting|raportowani\\p{L}* sql|raport\\p{L}* w sql"),
            "REGRESSION_TESTING", pattern("regression testing|testy regresji|testy regresyjne"),
            "APPLICATION_SUPPORT", pattern("application support|wsparcie aplikacji"),
            "CONFIGURATION", pattern("configuration|konfiguracja|configuration management"));

    public enum Demand {
        PROFESSIONAL("professional|zawodow\\p{L}*"),
        PRACTICAL("practical|hands on|praktyczn\\p{L}*"),
        PRODUCTION("production|produkcyjn\\p{L}*|na produkcji"),
        ADVANCED("advanced|expert|zaawansowan\\p{L}*|eksperck\\p{L}*");

        private final Pattern marker;
        Demand(String words) { marker = pattern(words); }
        boolean matches(String text) { return marker.matcher(text).find(); }
    }

    public record Skill(String id, List<String> alternatives, RequirementEvidence.Strength strength, boolean commercial,
                        @JsonInclude(JsonInclude.Include.NON_EMPTY) List<Demand> demands) {
        public Skill {
            demands = demands == null ? List.of() : List.copyOf(demands);
        }

        boolean implies(Skill other) {
            return strength == REQUIRED && alternatives.size() == 1
                    && other.alternatives().stream().anyMatch(arm -> exactSkill(arm, alternatives.getFirst()))
                    && (!other.commercial() || commercial) && demands.containsAll(other.demands());
        }
    }

    public record Experience(String id, List<String> skills, RequirementEvidence.ExperienceRequirement requirement,
                             @JsonInclude(JsonInclude.Include.NON_EMPTY) List<Role> roles,
                             @JsonInclude(JsonInclude.Include.NON_NULL) Boolean alternative) {
        public Experience {
            roles = roles == null ? List.of() : List.copyOf(roles);
        }
    }

    public record Degree(String id, RequirementEvidence.DegreeRequirement requirement, Integer minimumLevel,
                         @JsonInclude(JsonInclude.Include.NON_NULL) Experience substitute,
                         @JsonInclude(JsonInclude.Include.NON_NULL) String field,
                         @JsonInclude(JsonInclude.Include.NON_NULL) Boolean engineer) {}

    public enum LevelDescription { DESCRIPTIVE, UNRECOGNIZED, RANGE }
    public record Language(String id, String language, Proficiency minimum, RequirementEvidence.Strength strength,
                           @JsonInclude(JsonInclude.Include.NON_NULL) LevelDescription description,
                           @JsonInclude(JsonInclude.Include.NON_EMPTY) List<Language> alternatives) {
        public Language {
            alternatives = alternatives == null ? List.of() : List.copyOf(alternatives);
        }

        String label() {
            String level = description == null ? (minimum == Proficiency.UNKNOWN ? "" : " " + minimum)
                    : switch (description) {
                        case DESCRIPTIVE -> " (poziom opisowy)";
                        case UNRECOGNIZED -> " (nieznany poziom)";
                        case RANGE -> " (zakres poziomów)";
                    };
            if (alternatives.isEmpty()) return language + level;
            return language + level + " / " + String.join(" / ", alternatives.stream().map(Language::label).toList());
        }
    }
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
        var requiredTransfers = new LinkedHashMap<String, ExperienceKind>();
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
                addBounded(ambiguous, List.of(ref));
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
                else if (roleField && !RequirementEvidence.positionLevel(part)) allowBodyRole = false;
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
            var lineStrength = strength(part, section);
            if (section == Section.RESPONSIBILITIES) {
                if (semanticPhrase != null) semanticPhrase.accept(phrase);
                addBounded(duties, List.of(ref));
                addBounded(duties, MatchingVocabulary.skills(part));
                if (!negated(part)) addBounded(transfers, transferTags(part));
                if (!negated(part) && lineStrength != PREFERRED) recognition.duty(part);
                continue;
            }
            if (section == Section.TECHNOLOGY) {
                if (!negated(part) && lineStrength != PREFERRED) recognition.listingTechnology(part);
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
            if (semanticPhrase != null && lineStrength != UNSPECIFIED && !negated(part)) semanticPhrase.accept(phrase);
            if (lineStrength == UNSPECIFIED && section == Section.NONE && !negated(part)) recognition.duty(part);
            var expanded = expandVersions(part);
            if (!balanced(expanded) || skillHits(expanded).size() >= HIT_LIMIT) {
                if (lineStrength == REQUIRED) addBounded(ambiguous, List.of(ref));
                continue;
            }
            var clauses = requirementClauses(expanded);
            var next = clauses.size() == 1 && index + 1 < lines.size() ? lines.get(index + 1) : null;
            for (String clause : clauses) {
                var strength = strength(clause, section);
                if (negated(clause)) {
                    excludedSkills.addAll(MatchingVocabulary.skills(clause));
                    degreeNegated |= DEGREE.matcher(clause).find();
                    if (strength == REQUIRED && ALTERNATIVE.matcher(clause).find()) addBounded(ambiguous, List.of(ref));
                    continue;
                }
                var hits = skillHits(clause);
                if (UNCERTAIN_VERSION.matcher(clause).find() || clause.endsWith("...")) {
                    if (strength == REQUIRED) addBounded(ambiguous, List.of(ref));
                    continue;
                }
                var extracted = RequirementEvidence.statement(durationText(clause, hits), strength, next);
                boolean alternative = ALTERNATIVE.matcher(clause).find();
                boolean slash = !hits.isEmpty() && hasSlashOutsideAlias(clause, hits) && !alternative;
                if (strength == REQUIRED && (alternative || slash)) {
                    recognition.backendOptions(clause);
                    hits.forEach(hit -> alternativeSkills.add(hit.value()));
                }
                var language = LanguageRequirements.parse(clause, ref, strength);
                if (section == Section.LANGUAGES || strength != UNSPECIFIED || LanguageRequirements.listingRow(clause)
                        || LanguageRequirements.startsWithLanguage(clause) && language.values().stream().anyMatch(value ->
                        value.minimum() != Proficiency.UNKNOWN || value.description() == LevelDescription.DESCRIPTIVE)) {
                    boolean mixed = alternative && (!hits.isEmpty() || !extracted.degrees().isEmpty()
                            || !extracted.experience().isEmpty());
                    if (language.ambiguous() && strength == REQUIRED) addBounded(ambiguous, List.of(ref));
                    if (!language.values().isEmpty() && mixed) {
                        if (strength == REQUIRED) addBounded(ambiguous, List.of(ref));
                        continue;
                    }
                    for (var value : language.values()) {
                        if (!LanguageRequirements.add(languages, value) && strength == REQUIRED)
                            addBounded(ambiguous, List.of(ref));
                    }
                    if (alternative && (!language.values().isEmpty() || language.ambiguous())) continue;
                }
                if (section == Section.LANGUAGES) continue;

                var substitute = degreeSubstitute(clause, extracted, ref);
                if (substitute != null) {
                    var degree = new RequirementEvidence.DegreeRequirement(strength, true);
                    if (degrees.size() < 4) degrees.add(new Degree(ref + "-degree-" + degrees.size(),
                            degree, degreeLevel(clause), substitute, degreeField(clause), engineer(clause)));
                    else if (strength == REQUIRED) addBounded(ambiguous, List.of(ref));
                    continue;
                }
                var groups = groups(clause, hits, extracted, slash);
                if (groups == null) {
                    if (strength == REQUIRED) addBounded(ambiguous, List.of(ref));
                    continue;
                }
                boolean flatListing = clauses.size() == 1 && strength == REQUIRED && !alternative && listingRow(clause, hits);
                if (strength == REQUIRED && !alternative && !flatListing) recognition.requirement(clause, freelance);
                if (strength != UNSPECIFIED) {
                    boolean commercial = COMMERCIAL.matcher(clause).find();
                    var demands = Arrays.stream(Demand.values()).filter(d -> d.matches(clause)).toList();
                    // Mixed local modifiers cannot safely apply to the entire list.
                    if (hits.size() > 1 && (!demands.isEmpty() || commercial)
                            && hasLocalModifier(clause.substring(hits.getFirst().end()))) {
                        if (strength == REQUIRED) addBounded(ambiguous, List.of(ref));
                        continue;
                    }
                    for (var group : groups) {
                        String label = flatListing ? hits.stream().filter(hit -> hit.value().equals(group.getFirst()))
                                .findFirst().map(hit -> clause.substring(hit.start(), hit.end())).orElseThrow() : null;
                        mentions.add(new SkillMention(skill(group, strength, commercial, demands, ref), label));
                    }
                    if (!alternative) {
                        var tags = transferTags(clause);
                        addBounded(transfers, tags);
                        if (strength == REQUIRED && !tags.isEmpty()) {
                            var kind = commercial ? ExperienceKind.COMMERCIAL
                                    : demands.contains(Demand.PROFESSIONAL) ? ExperienceKind.PROFESSIONAL : ExperienceKind.UNSPECIFIED;
                            for (String tag : tags) requiredTransfers.merge(tag, kind, OfferRequirements::stricter);
                            // The flat task tag does not carry an advanced level or proof of production use.
                            if (demands.contains(Demand.ADVANCED) || demands.contains(Demand.PRODUCTION))
                                addBounded(ambiguous, List.of(ref));
                        }
                    }
                }
                if (strength == REQUIRED && (unresolved(clause, groups, extracted, !language.values().isEmpty())
                        || extracted.experience().isEmpty() && DURATION_WITH_EXPERIENCE.matcher(clause).find())) {
                    addBounded(ambiguous, List.of(ref));
                }
                if (extracted.usedContinuation()) index++;
                for (var duration : extracted.experience()) {
                    var req = scopeDuration(duration, clause);
                    if (extracted.experience().size() > 1 || groups.size() > 1 && !sharedDuration(clause, hits)
                            || groups.isEmpty() && !transferTags(clause).isEmpty()) {
                        if (strength == REQUIRED) addBounded(ambiguous, List.of(ref));
                        continue;
                    }
                    var linked = groups.stream().flatMap(List::stream).distinct().toList();
                    var scope = experienceRoles(clause);
                    Boolean any = alternative && linked.size() > 1 || secondArea(clause) ? Boolean.TRUE : null;
                    if (secondArea(clause) && strength == REQUIRED) addBounded(ambiguous, List.of(ref));
                    if (experience.size() >= 8) {
                        if (strength == REQUIRED) addBounded(ambiguous, List.of(ref));
                    } else if (experience.stream().noneMatch(previous -> previous.skills().equals(linked)
                            && previous.roles().equals(scope) && Objects.equals(previous.alternative(), any)
                            && previous.requirement().equals(req))) {
                        experience.add(new Experience(ref + "-experience-" + experience.size(), linked, req, scope, any));
                    }
                }
                for (var req : extracted.degrees()) {
                    Integer level = degreeLevel(clause);
                    String field = degreeField(clause);
                    Boolean engineer = engineer(clause);
                    if (degrees.stream().anyMatch(previous -> previous.substitute() == null
                            && Objects.equals(previous.field(), field) && Objects.equals(previous.engineer(), engineer)
                            && Objects.equals(previous.minimumLevel(), level) && previous.requirement().equals(req))) continue;
                    if (degrees.size() < 4) degrees.add(new Degree(ref + "-degree-" + degrees.size(), req, level, null, field, engineer));
                    else if (strength == REQUIRED) addBounded(ambiguous, List.of(ref));
                }
            }
        }
        if (document.limits().contains(OfferText.TextLimit.LINE_COUNT)
                || document.limits().contains(OfferText.TextLimit.DESCRIPTION_LENGTH)) {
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
            if (skills.size() >= MAX_ITEMS && !skills.containsKey(skill.alternatives())) {
                addBounded(ambiguous, List.of(skill.id()));
                continue;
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
        var distinctSkills = skills.values().stream().filter(skill -> !skill.alternatives().equals(List.of("JAVA"))
                || skills.values().stream().noneMatch(other -> other != skill && other.implies(skill))).toList();
        recognition.projectScope(offer);
        var recognized = recognition.recognize(offer, allowBodyRole ? statedRoles : List.of());
        var requirements = new OfferRequirements(recognized.roles(), seniority.seniority(), seniority.seniorityConflict(),
                distinctSkills, List.copyOf(experience), List.copyOf(degrees), List.copyOf(languages),
                List.copyOf(duties), List.copyOf(transfers), List.copyOf(ambiguous), requiredTransfers);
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
                    addSkill(skills, skill(List.of(hits.getFirst().value()), PREFERRED, false, List.of(), ref));
                }
            }
        }
    }

    private static Skill skill(List<String> group, RequirementEvidence.Strength strength, boolean commercial, List<Demand> demands, String ref) {
        return new Skill(ref + "-skill-" + group.getFirst(), group, strength, commercial, demands);
    }

    private static void addSkill(Map<List<String>, Skill> skills, Skill item) {
        var group = item.alternatives();
        if (skills.size() >= MAX_ITEMS && !skills.containsKey(group)) return;
        skills.merge(group, item, (before, next) -> {
            if (before.strength() != next.strength()) return before.strength() == REQUIRED ? before : next;
            var demands = Stream.concat(before.demands().stream(), next.demands().stream()).distinct().sorted().toList();
            return new Skill(before.id(), group, before.strength(), before.commercial() || next.commercial(), demands);
        });
    }

    // "2 years of commercial Java experience" has the same duration as "2 years of commercial experience with Java".
    private static String durationText(String clause, List<Hit<String>> hits) {
        if (hits.size() != 1) return clause;
        var hit = hits.getFirst();
        var prefix = clause.substring(0, hit.start());
        if (prefix.matches(".*\\b(?:years?|yrs?|months?|lat|lata|roku?|miesiecy|miesiace) (?:of|with|in|z|w) ")
                && clause.substring(hit.end()).matches("[.!]?"))
            return prefix.replaceFirst("(?:of|with|in|z|w) $", "experience");
        if (!clause.startsWith(" experience", hit.end())) return clause;
        return clause.substring(0, hit.start()) + clause.substring(hit.end() + 1);
    }

    private static ExperienceKind stricter(ExperienceKind first, ExperienceKind second) {
        if (first == ExperienceKind.COMMERCIAL || second == ExperienceKind.COMMERCIAL) return ExperienceKind.COMMERCIAL;
        return first == ExperienceKind.PROFESSIONAL ? first : second;
    }

    private static boolean hasLocalModifier(String text) {
        return COMMERCIAL.matcher(text).find() || Arrays.stream(Demand.values()).anyMatch(d -> d.matches(text));
    }

    private static RequirementEvidence.ExperienceRequirement scopeDuration(RequirementEvidence.ExperienceRequirement duration,
                                                                            String clause) {
        if (duration.kind() != ExperienceKind.UNSPECIFIED || !PERSONAL_PROJECT.matcher(clause).find()) return duration;
        return new RequirementEvidence.ExperienceRequirement(duration.minimumMonths(), duration.maximumMonths(),
                duration.strength(), ExperienceKind.PROJECT, duration.equivalentExperienceAccepted());
    }

    private static List<Role> experienceRoles(String clause) {
        if (secondArea(clause)) return List.of(Role.BACKEND_DEVELOPER, Role.FRONTEND_DEVELOPER);
        if (FULL_STACK.matcher(clause).find()) return List.of(Role.FULL_STACK_DEVELOPER);
        if (DEVELOPMENT.matcher(clause).find())
            return List.of(Role.SOFTWARE_DEVELOPER, Role.BACKEND_DEVELOPER, Role.FRONTEND_DEVELOPER, Role.FULL_STACK_DEVELOPER);
        if (SUPPORT.matcher(clause).find()) return List.of(Role.TECHNICAL_SUPPORT);
        if (BACKEND_AREA.matcher(clause).find()) return List.of(Role.BACKEND_DEVELOPER);
        if (FRONTEND_AREA.matcher(clause).find()) return List.of(Role.FRONTEND_DEVELOPER);
        return MatchingVocabulary.roles(clause);
    }

    private static boolean secondArea(String clause) {
        return clause.matches(".*drugim obszarze.*(?:backend/frontend|frontend/backend).*");
    }

    private static boolean sharedDuration(String clause, List<Hit<String>> hits) {
        // Accept a single leading duration followed by a plain list of technologies.
        int end = hits.getFirst().end();
        for (var hit : hits.subList(1, hits.size())) {
            var gap = clause.substring(end, hit.start());
            if (!CONJUNCTION.matcher(gap).replaceAll("").matches("[\\s,]*")) return false;
            end = hit.end();
        }
        return clause.substring(end).matches("[\\s.]*");
    }

    private static Experience degreeSubstitute(String clause, RequirementEvidence.Statement statement, String ref) {
        if (statement.degrees().isEmpty() || statement.experience().size() != 1) return null;
        var branches = ALTERNATIVE.split(clause, -1);
        if (branches.length != 2 || !DEGREE.matcher(branches[0]).find() || !RequirementEvidence.mentionsDuration(branches[1])
                || CONJUNCTION.matcher(clause).find() || !MatchingVocabulary.skills(branches[0]).isEmpty()) return null;
        var skills = MatchingVocabulary.skills(branches[1]);
        if (skills.size() > 1 || SLASH.matcher(branches[1]).find() || !transferTags(branches[1]).isEmpty()
                || Demand.PRODUCTION.matches(branches[1]) || Demand.ADVANCED.matches(branches[1])) return null;
        return new Experience(ref + "-substitute", skills, scopeDuration(statement.experience().getFirst(), branches[1]),
                experienceRoles(branches[1]), null);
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

    private static final Pattern CONTRAST = Pattern.compile("\\(|\\)|,? +(?:but|ale|natomiast|lecz) +");
    private static final Pattern BOUNDARY = Pattern.compile(
            "\\(|\\)|,? +(?:plus|do tego|dodatkowo|\\+) +|, *(?:(?:and|oraz) +)?| +(?:and|oraz|i) +");
    private static final Pattern FULL_STACK = pattern("full ?stack(?: development| engineering)?");

    // Split only at the outer level. An unmarked "A or B and C" has no safe flat interpretation.
    private static List<String> requirementClauses(String part) {
        // A modifier after "but" cannot decide the scope of a preceding list.
        var clauses = new ArrayList<String>();
        for (String segment : splitOuter(part, CONTRAST)) {
            for (String clause : splitOuter(segment, BOUNDARY)) clauses.add(unwrap(clause));
        }
        return clauses;
    }

    private static List<String> splitOuter(String part, Pattern separators) {
        var clauses = new ArrayList<String>();
        int depth = 0;
        int start = 0;
        var boundary = separators.matcher(part);
        while (boundary.find()) {
            String token = boundary.group();
            if (token.equals("(")) { depth++; continue; }
            if (token.equals(")")) { depth--; continue; }
            if (depth != 0) continue;
            if (token.equals(",") && boundary.start() > 0 && boundary.end() < part.length()
                    && Character.isDigit(part.charAt(boundary.start() - 1)) && Character.isDigit(part.charAt(boundary.end()))) continue;
            String left = part.substring(start, boundary.start()).strip();
            String right = part.substring(boundary.end()).strip();
            if (left.isEmpty() || right.isEmpty() || right.matches("^(?:or|lub|albo)\\b.*")) continue;
            if (separators == CONTRAST || independent(left, right, token.strip())) {
                clauses.add(left);
                start = boundary.end();
            }
        }
        clauses.add(part.substring(start).strip());
        return clauses;
    }

    private static boolean balanced(String text) {
        int depth = 0;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '(') depth++;
            if (text.charAt(i) == ')' && --depth < 0) return false;
        }
        return depth == 0;
    }

    private static boolean independent(String left, String right, String separator) {
        // A trailing modifier applies to the whole language list unless the first
        // language already has its own modifier.
        if (LanguageRequirements.startsWithLanguage(left) && LanguageRequirements.startsWithLanguage(right)
                && strength(left, Section.NONE) == UNSPECIFIED && !negated(left)
                && (strength(right, Section.NONE) == PREFERRED || negated(right))) return false;
        boolean comma = separator.startsWith(",");
        boolean leftOr = ALTERNATIVE.matcher(left).find();
        boolean rightOr = ALTERNATIVE.matcher(right).find();
        if (separator.matches(",? *(?:plus|do tego|dodatkowo|\\+)"))
            return !rightOr && (!leftOr || comma || left.startsWith("(") && left.endsWith(")"));
        if (left.matches(".*\\b(?:one|two|three|four|five|six|seven|eight|nine|ten|jeden|dwa|trzy|\\d+)") && right.matches("(?:a half|pol) .*")) return false;
        if (comma && !leftOr && RequirementEvidence.mentionsDuration(left) && skillHits(left).isEmpty()) return true;
        if (!leftOr && !rightOr || comma) {
            String next = right.split(",", 2)[0];
            if (LanguageRequirements.startsWithLanguage(next) || DEGREE.matcher(next).find()
                    || RequirementEvidence.mentionsDuration(next) && !leftOr) return true;
            if (LanguageRequirements.startsWithLanguage(left) || DEGREE.matcher(left).find()) return true;
        }
        if (leftOr || rightOr) {
            if (!leftOr && wrapped(right) || !rightOr && wrapped(left)) return true;
            if (leftOr && !rightOr && comma) {
                if (separator.length() > 1) return true;
                if (right.matches("(?:english|angielski|polski|german) [abc][12]\\b.*")) return true;
                // Version choices end before the next technology in a comma-separated stack.
                return left.matches(".*\\b(?:java|jdk) \\d+(?: (?:or|lub|albo) java \\d+)+")
                        && !skillHits(right).isEmpty();
            }
            return false;
        }
        // "not required" also matches the positive keyword. Only an independent
        // positive marker on the other side can override a list-wide modifier.
        boolean requiredLeft = !negated(left) && explicitlyRequired(left);
        boolean requiredRight = !negated(right) && explicitlyRequired(right);
        if (negated(left) || negated(right)) return requiredLeft || requiredRight;
        if (negated(left + " " + right)) return false;
        if (strength(left, Section.NONE) == PREFERRED || strength(right, Section.NONE) == PREFERRED)
            return requiredLeft || requiredRight || right.startsWith("optional ");
        if (UNCERTAIN_VERSION.matcher(left).find() || UNCERTAIN_VERSION.matcher(right).find())
            return true;
        if (comma && (left.contains("/") && hasSlashOutsideAlias(left, skillHits(left))
                || right.contains("/") && hasSlashOutsideAlias(right, skillHits(right)))) return true;
        if (requiredLeft != requiredRight) return true;
        return hasLocalModifier(right) && !skillHits(left).isEmpty();
    }

    private static boolean wrapped(String value) {
        return value.matches("\\([^()]+\\)[.!?]?");
    }

    private static String unwrap(String value) {
        if (wrapped(value))
            return value.substring(1, value.lastIndexOf(')')).strip();
        return value;
    }

    // The existing model can represent conjunctions of flat alternatives. A mixed or
    // incomplete clause stays unresolved so individual branches cannot become hard gates.
    private static List<List<String>> groups(String part, List<Hit<String>> hits, RequirementEvidence.Statement evidence, boolean slash) {
        var alternatives = ALTERNATIVE.matcher(part);
        if (alternatives.find()) {
            boolean equivalence = evidence.degrees().stream().anyMatch(value -> Boolean.TRUE.equals(value.equivalentExperienceAccepted()))
                    || evidence.experience().stream().anyMatch(value -> Boolean.TRUE.equals(value.equivalentExperienceAccepted()));
            if (equivalence && !alternatives.find()) {
                if (hits.isEmpty()) return List.of();
                // An unspecified substitute must not turn a technology on the primary path into a hard gate.
                return null;
            }
            if (!evidence.degrees().isEmpty()) return null;
            if (!evidence.experience().isEmpty() && (evidence.experience().size() != 1 || hits.isEmpty()
                    || !clauseStartsWithDuration(part, hits.getFirst().start()))) return null;
            var group = flatAlternative(part, hits);
            return group == null ? null : List.of(group);
        }
        if (slash) return null;
        return hits.stream().map(Hit::value).distinct().map(List::of).toList();
    }

    private static boolean clauseStartsWithDuration(String part, int end) {
        var prefix = part.substring(0, end);
        return !ALTERNATIVE.matcher(prefix).find() && RequirementEvidence.mentionsDuration(prefix);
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
            if (start > 0 && part.startsWith("1/2 ", start - 1) && RequirementEvidence.mentionsDuration(part)) continue;
            if (hits.stream().noneMatch(hit -> hit.start() < start && start < hit.end())) return true;
        }
        return false;
    }

    private static Boolean engineer(String value) {
        return pattern("tytul inzyniera|engineer'?s degree|bachelor of engineering|beng").matcher(value).find() ? true : null;
    }

    static String fieldKey(String value) {
        String subject = fold(value).replaceFirst("^(?:inzynier|bachelor of engineering|beng)[: ,]+", "");
        return switch (subject) {
            case "computer science", "informatyka", "informatyki", "informatyce" -> "informatyka";
            case "mathematics", "matematyka", "matematyki" -> "matematyka";
            case "software engineering", "inzynieria oprogramowania" -> "inzynieria oprogramowania";
            default -> subject;
        };
    }

    private static String degreeField(String clause) {
        var primary = ALTERNATIVE.split(clause, 2)[0];
        if (primary.contains("related field") || primary.contains("pokrewn")) return "related";
        var suffix = Pattern.compile("(?:degree|education|bachelor'?s?|master'?s?|wyzsze|inzyniera) (?:in|z|na kierunku) ([a-z ]{2,60})").matcher(primary);
        if (suffix.find()) return fieldKey(suffix.group(1).replaceFirst(" (?:required|preferred)$", ""));
        var prefix = Pattern.compile("^(?:(?:required|preferred|a|an) )?([a-z ]{2,60}) degree\\b").matcher(primary);
        if (prefix.find() && !prefix.group(1).matches("bachelor|master|university|college|higher education|engineer"))
            return fieldKey(prefix.group(1));
        var field = pattern("computer science|informatyk[ai]|mathematics|matematyk[ai]|software engineering|inzynieria oprogramowania|physics|economics").matcher(primary);
        return field.find() ? fieldKey(field.group()) : null;
    }

    private static Integer degreeLevel(String value) {
        if (pattern("master(?:'s)?|magister").matcher(value).find()) return 2;
        if (pattern("bachelor(?:'s)?|beng|licencjat|tytul inzyniera|engineer'?s degree").matcher(value).find()) return 1;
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
