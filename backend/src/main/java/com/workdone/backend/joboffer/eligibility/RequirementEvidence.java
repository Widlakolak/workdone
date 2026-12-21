package com.workdone.backend.joboffer.eligibility;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.configuration.Preferences.Experience;
import com.workdone.backend.configuration.Preferences.Seniority;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static com.workdone.backend.configuration.Preferences.Seniority.*;
import static com.workdone.backend.joboffer.eligibility.Eligibility.*;
import static com.workdone.backend.joboffer.eligibility.Eligibility.Dimension.SENIORITY;
import static com.workdone.backend.joboffer.eligibility.Eligibility.Outcome.*;
import static com.workdone.backend.joboffer.eligibility.Eligibility.Reason.*;
import static com.workdone.backend.joboffer.eligibility.RequirementSections.*;

public record RequirementEvidence(Seniority seniority, boolean seniorityConflict, List<ExperienceRequirement> experience,
                                  List<DegreeRequirement> degrees, List<String> learnableSkillGaps,
                                  @JsonInclude(JsonInclude.Include.NON_NULL) List<Seniority> seniorityAlternatives) {

    public enum Strength { REQUIRED, PREFERRED, UNSPECIFIED }
    public enum ExperienceKind { COMMERCIAL, PROFESSIONAL, PROJECT, PRACTICAL, TRANSFERABLE, EDUCATIONAL, UNSPECIFIED }
    public record ExperienceRequirement(int minimumMonths, Integer maximumMonths, Strength strength, ExperienceKind kind,
                                        @JsonInclude(JsonInclude.Include.NON_NULL) Boolean equivalentExperienceAccepted) {
        public ExperienceRequirement(int minimumMonths, Integer maximumMonths, Strength strength, ExperienceKind kind) {
            this(minimumMonths, maximumMonths, strength, kind, null);
        }
    }
    public record Statement(List<ExperienceRequirement> experience, List<DegreeRequirement> degrees, boolean usedContinuation) {}
    public record DegreeRequirement(Strength strength, Boolean equivalentExperienceAccepted) {}

    private static final Map<Seniority, Pattern> TERMS = Map.ofEntries(
            Map.entry(INTERN, term("intern(?:ship)?|staz(?:ysta|ystka)?|praktykant(?:ka)?")),
            Map.entry(TRAINEE, term("trainee|apprentice|praktyki|praktykant w szkoleniu")),
            Map.entry(JUNIOR, term("junior|jr|mlodsz(?:[ay]|ego|ej|emu|ym)")),
            Map.entry(MID, term("medior|mid(?:dle|weight)?|intermediate|regular|sredniozaawansowan[ay]")),
            Map.entry(SENIOR, term("senior|sr|starsz(?:[ay]|ego|ej|emu|ym)")),
            Map.entry(LEAD, term("(?:tech(?:nical)?|team|engineering|project|product|design) lead|lead(?: developer| engineer)?|lider(?:ka)?")),
            Map.entry(STAFF, term("staff(?: level| engineer| developer| designer| data scientist)|staff")),
            Map.entry(PRINCIPAL, term("principal|glown[ay] (?:programista|inzynier)")),
            Map.entry(MANAGER, term("manager|menedzer(?:ka)?|kierownik|kierowniczka")),
            Map.entry(HEAD, term("head of|head|szef(?:owa)?")),
            Map.entry(DIRECTOR, term("director|dyrektor(?:ka)?")));
    private static final Pattern LEVEL_LABEL = Pattern.compile("(?mU)^\\h*(?:seniority(?: level)?|job level|role level|"
            + "poziom stanowiska|poziom seniority)\\h*[:\\t]\\h*(?:\\R\\h*)?([^\\n]{1,100})$");
    private static final Pattern POSITION_LEVEL = Pattern.compile("(?mU)^\\h*stanowisko\\h*:\\h*"
            + "([\\p{L}/|, -]{1,80})[.]?\\h*$");
    private static final Pattern LEVEL_OPTIONS = Pattern.compile("(?mU)^\\h*(?:we (?:also )?(?:accept|consider)|we are open to)"
            + "\\h+([^\\n]{1,80})\\h+(?:candidates|applicants)[.!]?$");
    private record LevelEvidence(Set<Seniority> levels, boolean conflict) {}
    private static final String KIND = "commercial|professional|project(?:[ -]based)?|hands[ -]on|practical|transferable|"
            + "educational|academic|komercyjn\\p{L}*|zawodow\\p{L}*|projektow\\p{L}*|praktyczn\\p{L}*|"
            + "transferowaln\\p{L}*|edukacyjn\\p{L}*|akademick\\p{L}*";
    private static final String NUMBER = "1/2|\\d{1,3}(?:[.,]\\d{1,3})?|one|two|three|four|five|six|seven|eight|nine|ten|"
            + "jeden|jednego|dwa|dwie|dwoch|trzy|trzech|cztery|czterech|piec|pieciu|szesc|szesciu|siedem|osiem|dziewiec|dziesiec|poltora|pol|half";
    private static final String AMOUNT = "(?:" + NUMBER + ")(?: and a half| i pol)?";
    private static final Pattern TIME = Pattern.compile("(?U)(?<![\\d.,/])\\b(?:(" + AMOUNT + ")(\\+)?"
            + "(?:\\s*(?:[-\u2013\u2014\u2212]|\\bto\\b|\\bdo\\b)\\s*(" + AMOUNT + "))?\\s*)?"
            + "(years?|yrs?|lat|lata|roku?|miesiecy|miesiace|miesiac|months?)\\b");
    private static final String EXPERIENCE = "experience|doswiadczeni\\p{L}*|staz\\p{L}*";
    private static final Pattern AFTER_TIME = Pattern.compile("^\\s+(?:of\\s+)?"
            + "(?:(?:relevant|related|demonstrable|udokumentowan\\p{L}*)\\s+)?"
            + "(?:(" + KIND + ")\\s+)?(?:(?:(?:software|application|web|backend|frontend) (?:development|engineering)|full[ -]?stack(?: development| engineering)?)\\s+)?"
            + "(?:" + EXPERIENCE + "|working with|pracy|w drugim obszarze|(?:in )?software development|tworzenia oprogramowania|full[ -]?stack)\\b"
            + "(?:\\s+(" + KIND + ")\\b)?(\\s+w projektach\\b)?");
    private static final Pattern BEFORE_TIME = Pattern.compile("\\b(?:(" + KIND + ") )?(?:" + EXPERIENCE + "|working with)"
            + "(?: (" + KIND + "))?(?: (?:with|in|z|w) [^,;]{1,45}?)?\\s*[:=-]?\\s*(?:minimum|min\\.?|at least|co najmniej|of|for)?\\s*$");
    private static final Pattern DEGREE = term("degree|beng|bachelor(?:'s)?|master(?:'s)?|wyksztalcenie wyzsze|wyzsze wyksztalcenie|higher education|"
            + "tytul inzyniera|dyplom|licencjat|magister|phd|doctorate|doktor");
    private static final String EQUIVALENT_EXPERIENCE = "equivalent (?:(?:professional|practical|hands[ -]on|work) )?experience";
    private static final Pattern EQUIVALENT = term("or " + EQUIVALENT_EXPERIENCE
            + "|lub rownowazne (?:praktyczne )?doswiadczenie|lub rownowazne doswiadczenie praktyczne");
    private static final Pattern TYPICAL = term("typically|usually|normally|generally|zazwyczaj|zwykle|najczesciej|typowo");
    private static final Pattern OTHER_ALTERNATIVE = term("or|lub|albo|badz");
    private static final Pattern EQUIVALENT_CONTINUATION = Pattern.compile(
            "(?:apprenticeships? (?:and|or) )?" + EQUIVALENT_EXPERIENCE
            + " (?:(?:is|are) (?:also )?(?:welcome|accepted|considered)|(?:may|can) (?:also )?be (?:accepted|considered))"
            + "|we (?:also )?(?:welcome|accept|consider) (?:apprenticeships? (?:and|or) )?" + EQUIVALENT_EXPERIENCE
            + "|rownowazne doswiadczenie praktyczne (?:jest )?(?:takze |rowniez )?(?:akceptowane|mile widziane)");
    private static final Pattern SENTENCE_END = Pattern.compile("[.!?…]+$");
    private static final Pattern NO_DEGREE = term("no degree required|degree (?:is )?not required|bez wymaganego dyplomu|wyksztalcenie wyzsze niewymagane");

    public static RequirementEvidence seniority(JobOfferRecord offer) {
        return extract(offer, null, false);
    }

    public static RequirementEvidence extract(JobOfferRecord offer, Experience policy) {
        return extract(offer, policy, true);
    }

    private static RequirementEvidence extract(JobOfferRecord offer, Experience policy, boolean includeDescription) {
        var roleLevel = roleLevel(offer);
        var level = roleLevel.levels.size() == 1 && !roleLevel.conflict ? roleLevel.levels.iterator().next() : UNKNOWN;
        var experience = new ArrayList<ExperienceRequirement>();
        var degrees = new ArrayList<DegreeRequirement>();
        Section section = Section.NONE;
        var lines = includeDescription ? OfferText.requirements(offer.rawDescription()).lines() : List.<OfferText.Line>of();
        for (int i = 0; i < lines.size(); i++) {
            var line = lines.get(i);
            if (line.omitted()) {
                section = Section.OTHER;
                continue;
            }
            var heading = heading(line);
            if (heading != null) section = heading.section();
            if (ignored(section) || section == Section.RESPONSIBILITIES || section == Section.TECHNOLOGY || section == Section.LANGUAGES) continue;
            var content = OfferText.fold(heading == null ? line.text() : heading.content());
            if (agentInstruction(content)) break;
            if (negated(content)) continue;
            var next = i + 1 < lines.size() ? lines.get(i + 1) : null;
            var statement = statement(content, strength(content, section), next);
            if (statement.usedContinuation()) i++;
            for (var value : statement.experience()) if (experience.size() < 8 && !experience.contains(value)) experience.add(value);
            for (var value : statement.degrees()) if (degrees.size() < 4 && !degrees.contains(value)) degrees.add(value);
        }
        return new RequirementEvidence(level, roleLevel.conflict, List.copyOf(experience), List.copyOf(degrees),
                policy == null || policy.learnableTechnologyGaps() == null ? List.of() : policy.learnableTechnologyGaps(),
                roleLevel.conflict || roleLevel.levels.size() < 2 ? null : List.copyOf(roleLevel.levels));
    }

    public static Statement statement(String text, Strength strength, OfferText.Line next) {
        var bounded = OfferText.fold(text);
        var experience = new ArrayList<ExperienceRequirement>();
        var matcher = TIME.matcher(bounded);
        boolean degree = DEGREE.matcher(bounded).find() && !NO_DEGREE.matcher(bounded).find();
        boolean equivalent = EQUIVALENT.matcher(bounded).find();
        var experienceStrength = strength == Strength.REQUIRED && TYPICAL.matcher(bounded).find() && !explicitlyRequired(bounded)
                ? Strength.UNSPECIFIED : strength;
        while (experience.size() < 8 && matcher.find()) {
            if (matcher.group(1) == null && !matcher.group(4).equals("rok")) continue;
            var after = AFTER_TIME.matcher(bounded.substring(matcher.end()));
            var before = BEFORE_TIME.matcher(bounded.substring(0, matcher.start()));
            boolean forward = after.find();
            boolean reversed = !forward && before.find();
            boolean standalone = !forward && !reversed && bounded.substring(0, matcher.start()).matches("(?:minimum |min\\.? |at least |co najmniej )?")
                    && bounded.substring(matcher.end()).matches("(?: required| preferred)?[.!]?");
            if (!forward && !reversed && !standalone) continue;
            String type = null;
            if (forward || reversed) {
                var context = forward ? after : before;
                type = context.group(1) == null ? context.group(2) : context.group(1);
            }
            if (forward && type == null && after.group(3) != null) type = "project";
            int unit = matcher.group(4).startsWith("m") ? 1 : 12;
            int first = months(matcher.group(1), unit, RoundingMode.CEILING);
            Integer second = matcher.group(3) == null ? null : months(matcher.group(3), unit, RoundingMode.FLOOR);
            if (second != null && (matcher.group(2) != null || second < first)) continue;
            experience.add(new ExperienceRequirement(first, second, experienceStrength, kind(type), equivalent && !degree ? Boolean.TRUE : null));
        }
        boolean usedContinuation = experience.size() == 1 && !degree && !equivalent
                && !OTHER_ALTERNATIVE.matcher(bounded).find() && acceptsEquivalentExperience(next);
        if (usedContinuation) {
            var duration = experience.getFirst();
            experience.set(0, new ExperienceRequirement(duration.minimumMonths(), duration.maximumMonths(),
                    duration.strength(), duration.kind(), true));
        }
        return new Statement(List.copyOf(experience),
                degree ? List.of(new DegreeRequirement(strength, equivalent ? Boolean.TRUE : null)) : List.of(), usedContinuation);
    }

    public static boolean mentionsDuration(String text) {
        return TIME.matcher(text).find();
    }

    private static int months(String value, int unit, RoundingMode rounding) {
        if (value == null) return unit;
        String number = value.replaceFirst(" (?:and a half|i pol)$", "");
        String decimal = switch (number) {
            case "1/2", "pol", "half" -> "0.5";
            case "poltora" -> "1.5";
            case "one", "jeden", "jednego" -> "1";
            case "two", "dwa", "dwie", "dwoch" -> "2";
            case "three", "trzy", "trzech" -> "3";
            case "four", "cztery", "czterech" -> "4";
            case "five", "piec", "pieciu" -> "5";
            case "six", "szesc", "szesciu" -> "6";
            case "seven", "siedem" -> "7";
            case "eight", "osiem" -> "8";
            case "nine", "dziewiec" -> "9";
            case "ten", "dziesiec" -> "10";
            default -> number.replace(',', '.');
        };
        var amount = new BigDecimal(decimal);
        if (!number.equals(value)) amount = amount.add(new BigDecimal("0.5"));
        return amount.multiply(BigDecimal.valueOf(unit)).setScale(0, rounding).intValueExact();
    }

    private static boolean acceptsEquivalentExperience(OfferText.Line line) {
        return line != null && !line.omitted() && heading(line) == null
                && EQUIVALENT_CONTINUATION.matcher(SENTENCE_END.matcher(OfferText.fold(unlabel(line.text()))).replaceFirst("")).matches();
    }

    private static ExperienceKind kind(String type) {
        if (type == null) return ExperienceKind.UNSPECIFIED;
        if (type.equals("commercial") || type.startsWith("komerc")) return ExperienceKind.COMMERCIAL;
        if (type.equals("professional") || type.startsWith("zawod")) return ExperienceKind.PROFESSIONAL;
        if (type.startsWith("project") || type.startsWith("projekt")) return ExperienceKind.PROJECT;
        if (type.startsWith("educ") || type.startsWith("acad") || type.startsWith("akad")) return ExperienceKind.EDUCATIONAL;
        if (type.startsWith("transfer")) return ExperienceKind.TRANSFERABLE;
        return ExperienceKind.PRACTICAL;
    }

    static Finding evaluate(RequirementEvidence requirements, Experience policy) {
        if (requirements.seniorityConflict) {
            return new Finding(SENIORITY, REVIEW_REQUIRED, EvidenceStatus.CONTRADICTORY, SENIORITY_CONFLICT, null);
        }
        if (requirements.seniorityAlternatives != null) {
            return requirements.seniorityAlternatives.stream().map(level -> evaluateLevel(level, policy))
                    .min(Comparator.comparing(Finding::outcome).thenComparing(f -> f.reason() != SENIORITY_PREFERRED)).orElseThrow();
        }
        return evaluateLevel(requirements.seniority, policy);
    }

    private static Finding evaluateLevel(Seniority level, Experience policy) {
        if (level == UNKNOWN) {
            return unknown(SENIORITY, SENIORITY_UNKNOWN, null, policy == null ? null : policy.unknown(), ELIGIBLE);
        }
        if (policy != null) {
            if (has(policy.excluded(), level))
                return confirmed(SENIORITY, EXCLUDED, SENIORITY_EXCLUDED, level.name());
            if (has(policy.conditional(), level))
                return confirmed(SENIORITY, REVIEW_REQUIRED, SENIORITY_CONDITIONAL, level.name());
            if (has(policy.preferred(), level))
                return confirmed(SENIORITY, ELIGIBLE, SENIORITY_PREFERRED, level.name());
            if (policy.accepted() != null && !has(policy.accepted(), level))
                return confirmed(SENIORITY, EXCLUDED, SENIORITY_EXCLUDED, level.name());
        }
        return confirmed(SENIORITY, ELIGIBLE, SENIORITY_ACCEPTED, level.name());
    }

    public static boolean positionLevel(String foldedLine) {
        var field = POSITION_LEVEL.matcher(foldedLine);
        return field.matches() && onlyLevels(field.group(1).strip());
    }

    private static boolean onlyLevels(String value) {
        return java.util.Arrays.stream(value.split("\\s*(?:[/|,]|\\b(?:or|lub|albo)\\b)\\s*", -1))
                .allMatch(part -> TERMS.values().stream().anyMatch(pattern -> pattern.matcher(part).matches()));
    }

    private static LevelEvidence roleLevel(JobOfferRecord offer) {
        var declared = offer.sourceMetadata() == null ? null : offer.sourceMetadata().seniority();
        var sources = new ArrayList<LevelEvidence>();
        sources.add(levelEvidence(declared, true));
        sources.add(levelEvidence(offer.title(), false));
        var description = OfferText.fold(OfferText.eligibilityText(offer.rawDescription()));
        for (var pattern : List.of(LEVEL_LABEL, LEVEL_OPTIONS)) {
            pattern.matcher(description).results().limit(5)
                    .map(match -> levelEvidence(match.group(1), true)).forEach(sources::add);
        }
        POSITION_LEVEL.matcher(description).results().limit(5).map(match -> match.group(1).strip())
                .filter(RequirementEvidence::onlyLevels)
                .map(value -> levelEvidence(value, true)).forEach(sources::add);
        Set<Seniority> compatible = EnumSet.noneOf(Seniority.class);
        for (var source : sources) {
            if (source.conflict) return source;
            // A broad range cannot resolve conflicting single levels in two other sources.
            if (sources.stream().anyMatch(other -> !source.levels.containsAll(other.levels)
                    && !other.levels.containsAll(source.levels))) return new LevelEvidence(Set.of(), true);
            if (source.levels.containsAll(compatible)) compatible = source.levels;
        }
        return new LevelEvidence(compatible, false);
    }

    private static LevelEvidence levelEvidence(String text, boolean label) {
        var levels = levels(text, label);
        if (levels.size() < 2) return new LevelEvidence(levels, false);
        var bounded = OfferText.fold(OfferText.bounded(text, 180));
        var alternatives = (label ? "[/,|]|\\b(?:or|lub|albo)\\b" : "[/|]|\\b(?:or|lub|albo)\\b");
        var parts = bounded.split(alternatives, -1);
        boolean explicit = parts.length >= 2 && java.util.Arrays.stream(parts).allMatch(part -> levels(part, label).size() == 1);
        return new LevelEvidence(levels, !explicit);
    }

    private static Set<Seniority> levels(String raw, boolean metadata) {
        var result = EnumSet.noneOf(Seniority.class);
        var text = OfferText.fold(OfferText.bounded(raw, 180));
        text = text.replaceAll("\\b(?:semi[ -]+senior|mid[ -]+market)\\b", "");
        if (metadata && text.matches(".*\\b(?:knowledge of|proficiency in|znajomosc|znajomosci)\\b.*")) return result;
        for (var entry : TERMS.entrySet()) {
            if (entry.getValue().matcher(text).find() && (metadata || entry.getKey() != STAFF || !text.matches(".*\\b(?:support|office|warehouse) staff\\b.*"))) {
                result.add(entry.getKey());
            }
        }
        if (!metadata && text.matches("(?iu).*\\b(?:account|product|project|channel|customer success) manager\\b.*")
                && !text.matches("(?iu).*\\b(?:team|people|engineering) manager\\b.*")) result.remove(MANAGER);
        // Senior is a modifier in an explicit management or staff-level title.
        if (result.contains(MANAGER) || result.contains(HEAD) || result.contains(DIRECTOR)
                || result.contains(STAFF) || result.contains(PRINCIPAL) || result.contains(LEAD)) {
            if (!text.matches(".*(?:/|\\bor\\b|\\blub\\b).*")) result.remove(SENIOR);
        }
        return result;
    }

    private static boolean has(List<Seniority> values, Seniority value) { return values != null && values.contains(value); }

    private static Pattern term(String pattern) { return Pattern.compile("(?iuU)\\b(?:" + pattern + ")\\b"); }
}
