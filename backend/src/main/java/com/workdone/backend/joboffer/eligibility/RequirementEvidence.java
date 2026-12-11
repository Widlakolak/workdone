package com.workdone.backend.joboffer.eligibility;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.configuration.Preferences.Experience;
import com.workdone.backend.configuration.Preferences.Seniority;

import java.util.ArrayList;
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
                                  List<DegreeRequirement> degrees, List<String> learnableSkillGaps) {

    public enum Strength { REQUIRED, PREFERRED, UNSPECIFIED }
    public enum ExperienceKind { COMMERCIAL, PROFESSIONAL, PROJECT, TRANSFERABLE, EDUCATIONAL, UNSPECIFIED }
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
            Map.entry(JUNIOR, term("junior|jr|mlodsz[ay]")),
            Map.entry(MID, term("mid(?:dle|weight)?|intermediate|regular|sredniozaawansowan[ay]")),
            Map.entry(SENIOR, term("senior|sr|starsz[ay]")),
            Map.entry(LEAD, term("(?:tech(?:nical)?|team|engineering|project|product|design) lead|lead(?: developer| engineer)?|lider(?:ka)?")),
            Map.entry(STAFF, term("staff(?: level| engineer| developer| designer| data scientist)|staff")),
            Map.entry(PRINCIPAL, term("principal|glown[ay] (?:programista|inzynier)")),
            Map.entry(MANAGER, term("manager|menedzer(?:ka)?|kierownik|kierowniczka")),
            Map.entry(HEAD, term("head of|head|szef(?:owa)?")),
            Map.entry(DIRECTOR, term("director|dyrektor(?:ka)?")));
    private static final String KIND = "commercial|professional|project(?:[ -]based)?|hands[ -]on|practical|transferable|"
            + "educational|academic|komercyjn\\p{L}*|zawodow\\p{L}*|projektow\\p{L}*|praktyczn\\p{L}*|"
            + "transferowaln\\p{L}*|edukacyjn\\p{L}*|akademick\\p{L}*";
    private static final Pattern EXP = Pattern.compile("(?U)(?<![\\d.,])\\b(\\d{1,2})(\\+)?(?:\\s*(?:[-–—−]|\\bto\\b|\\bdo\\b)\\s*(\\d{1,2}))?\\s*"
            + "(years?|yrs?|lat|lata|rok|miesiecy|miesiace|miesiac|months?)\\s+(?:of\\s+)?"
            + "(?:(?:relevant|related|demonstrable|udokumentowan\\p{L}*)\\s+)?"
            + "(?:(" + KIND + ")\\s+)?(?:(?:software|application|web|backend|frontend) (?:development|engineering)\\s+)?"
            + "(?:experience|doswiadczeni\\p{L}*)\\b(?:\\s+(" + KIND + ")\\b)?"
            + "(\\s+w projektach\\b)?");
    private static final Pattern DEGREE = term("degree|bachelor(?:'s)?|master(?:'s)?|wyksztalcenie wyzsze|dyplom|licencjat|magister|phd|doctorate|doktor");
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
        var declared = levels(offer.sourceMetadata() == null ? null : offer.sourceMetadata().seniority(), true);
        var title = levels(offer.title(), false);
        boolean conflict = declared.size() > 1 || title.size() > 1 || !declared.isEmpty() && !title.isEmpty() && !declared.equals(title);
        var level = conflict ? UNKNOWN : declared.isEmpty() ? title.stream().findFirst().orElse(UNKNOWN) : declared.iterator().next();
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
        return new RequirementEvidence(level, conflict, List.copyOf(experience), List.copyOf(degrees),
                policy == null || policy.learnableTechnologyGaps() == null ? List.of() : policy.learnableTechnologyGaps());
    }

    public static Statement statement(String text, Strength strength, OfferText.Line next) {
        var bounded = OfferText.fold(text);
        var experience = new ArrayList<ExperienceRequirement>();
        var matcher = EXP.matcher(bounded);
        boolean degree = DEGREE.matcher(bounded).find() && !NO_DEGREE.matcher(bounded).find();
        boolean equivalent = EQUIVALENT.matcher(bounded).find();
        var experienceStrength = strength == Strength.REQUIRED && TYPICAL.matcher(bounded).find() && !explicitlyRequired(bounded)
                ? Strength.UNSPECIFIED : strength;
        while (experience.size() < 8 && matcher.find()) {
            int unit = matcher.group(4).startsWith("m") ? 1 : 12;
            int first = Integer.parseInt(matcher.group(1)) * unit;
            Integer second = matcher.group(3) == null ? null : Integer.parseInt(matcher.group(3)) * unit;
            if (second != null && (matcher.group(2) != null || second < first)) continue;
            String type = matcher.group(5) == null ? matcher.group(6) : matcher.group(5);
            if (type == null && matcher.group(7) != null) type = "project";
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
        return ExperienceKind.TRANSFERABLE;
    }

    static Finding evaluate(RequirementEvidence requirements, Experience policy) {
        var level = requirements.seniority;
        if (requirements.seniorityConflict) {
            return new Finding(SENIORITY, REVIEW_REQUIRED, EvidenceStatus.CONTRADICTORY, SENIORITY_CONFLICT, null);
        }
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

    private static Set<Seniority> levels(String raw, boolean metadata) {
        var result = EnumSet.noneOf(Seniority.class);
        var text = OfferText.fold(OfferText.bounded(raw, 180));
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
