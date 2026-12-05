package com.workdone.backend.joboffer.eligibility;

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

public record RequirementEvidence(Seniority seniority, boolean seniorityConflict, List<ExperienceRequirement> experience,
                                  List<DegreeRequirement> degrees, List<String> learnableSkillGaps) {

    public enum Strength { REQUIRED, PREFERRED, UNSPECIFIED }
    public enum ExperienceKind { COMMERCIAL, PROFESSIONAL, TRANSFERABLE, EDUCATIONAL, UNSPECIFIED }
    public record ExperienceRequirement(int minimumMonths, Integer maximumMonths, Strength strength, ExperienceKind kind) {}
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
    private static final Pattern EXP = Pattern.compile("(?iuU)\\b(\\d{1,2})(\\+)?(?:\\s*[-–—]\\s*(\\d{1,2}))?\\s*"
            + "(years?|yrs?|lat|lata|rok|miesiecy|miesiace|months?)\\s+(?:of\\s+)?"
            + "(?:(commercial|professional|transferable|educational|academic|komercyjn\\p{L}*|zawodow\\p{L}*|"
            + "transferowaln\\p{L}*|edukacyjn\\p{L}*|akademick\\p{L}*)\\s+)?(?:experience|doswiadczeni\\p{L}*)\\b"
            + "(?:\\s+(komercyjn\\p{L}*|zawodow\\p{L}*|transferowaln\\p{L}*|edukacyjn\\p{L}*|akademick\\p{L}*))?");
    private static final Pattern DEGREE = term("degree|bachelor(?:'s)?|master(?:'s)?|wyksztalcenie wyzsze|dyplom|licencjat|magister");
    private static final Pattern EQUIVALENT = term("or equivalent (?:professional )?experience|lub rownowazne doswiadczenie");
    private static final Pattern PREFERRED = term("preferred|nice.to.have|desirable|mile widziane|preferowane|atut");
    private static final Pattern REQUIRED = term("required|must have|minimum|at least|wymagane|co najmniej|minimalnie");
    private static final Pattern NO_DEGREE = term("no degree required|degree (?:is )?not required|bez wymaganego dyplomu|wyksztalcenie wyzsze niewymagane");

    public static RequirementEvidence extract(JobOfferRecord offer, String description, Experience policy) {
        var declared = levels(offer.sourceMetadata() == null ? null : offer.sourceMetadata().seniority(), true);
        var title = levels(offer.title(), false);
        boolean conflict = declared.size() > 1 || title.size() > 1 || !declared.isEmpty() && !title.isEmpty() && !declared.equals(title);
        var level = conflict ? UNKNOWN : declared.isEmpty() ? title.stream().findFirst().orElse(UNKNOWN) : declared.iterator().next();
        var experience = new ArrayList<ExperienceRequirement>();
        var degrees = new ArrayList<DegreeRequirement>();
        for (String line : OfferText.fold(description).split("[\\n;]")) {
            for (String statement : line.split("(?<=[.!?])\\s+")) {
                var bounded = OfferText.bounded(statement, 400);
                var strength = PREFERRED.matcher(bounded).find() ? Strength.PREFERRED
                        : REQUIRED.matcher(bounded).find() ? Strength.REQUIRED : Strength.UNSPECIFIED;
                var matcher = EXP.matcher(bounded);
                while (experience.size() < 8 && matcher.find()) {
                    int unit = matcher.group(4).startsWith("m") ? 1 : 12;
                    int first = Integer.parseInt(matcher.group(1)) * unit;
                    Integer second = matcher.group(3) == null ? null : Integer.parseInt(matcher.group(3)) * unit;
                    if (second != null && (matcher.group(2) != null || second < first)) continue;
                    String type = matcher.group(5) == null ? matcher.group(6) : matcher.group(5);
                    ExperienceKind kind = type == null ? ExperienceKind.UNSPECIFIED
                            : type.startsWith("transfer") ? ExperienceKind.TRANSFERABLE
                            : type.startsWith("educ") || type.startsWith("edu") || type.startsWith("acad") || type.startsWith("akad")
                                ? ExperienceKind.EDUCATIONAL : type.startsWith("commercial") || type.startsWith("komerc")
                                ? ExperienceKind.COMMERCIAL : ExperienceKind.PROFESSIONAL;
                    experience.add(new ExperienceRequirement(first, second, strength, kind));
                }
                if (degrees.size() < 4 && DEGREE.matcher(bounded).find() && !NO_DEGREE.matcher(bounded).find()) {
                    degrees.add(new DegreeRequirement(strength, EQUIVALENT.matcher(bounded).find() ? Boolean.TRUE : null));
                }
            }
        }
        return new RequirementEvidence(level, conflict, List.copyOf(experience), List.copyOf(degrees),
                policy == null || policy.learnableTechnologyGaps() == null ? List.of() : policy.learnableTechnologyGaps());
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
