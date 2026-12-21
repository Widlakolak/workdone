package com.workdone.backend.joboffer.matching;

import com.workdone.backend.joboffer.eligibility.RequirementEvidence.Strength;
import com.workdone.backend.profile.domain.CandidateFact.Proficiency;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import static com.workdone.backend.joboffer.eligibility.RequirementEvidence.Strength.*;
import static com.workdone.backend.joboffer.matching.MatchingVocabulary.fold;

final class LanguageRequirements {
    private static final String NAME = "english|angielsk\\p{L}*|polish|polsk\\p{L}*|german|niemieck\\p{L}*";
    private static final String LEVEL = "[abc][12]|native|fluent|fluency|biegl\\p{L}*";
    private static final Pattern LANGUAGE = OfferRequirements.pattern(NAME);
    private static final Pattern PROFICIENCY = OfferRequirements.pattern(LEVEL);
    private static final Pattern LABEL = Pattern.compile("(?:jezyk |language )?(?:" + NAME + ")[.:]?");
    private static final Pattern LEVEL_LINE = Pattern.compile("(?:min(?:imum)?[.:]? |(?:level|poziom)[.:]? )?(" + LEVEL + ")[.!]?");
    private static final Pattern CLAUSE = Pattern.compile("\\s*[,;]\\s*|\\s+(?:and|i|oraz)\\s+");
    private static final Pattern ROW = Pattern.compile("(?:jezyk )?(?:" + NAME + ")"
            + "(?:[ :(-]+(?:min(?:imum)?[.:]? |(?:level|poziom)[.:]? )?(?:" + LEVEL + ")\\)?)?[.!]?");
    private static final Pattern LANGUAGE_CONTEXT = OfferRequirements.pattern("language|fluency|fluent|knowledge|command|"
            + "communication|communicative|plynn\\p{L}*|znajomosc|jezyk\\p{L}*|komunikatywn\\p{L}*");

    record Parsed(List<OfferRequirements.Language> values, boolean ambiguous) {}

    private LanguageRequirements() {}

    static boolean label(String text) {
        return LABEL.matcher(text).matches();
    }

    static boolean levelLine(String text) {
        return LEVEL_LINE.matcher(text).matches();
    }

    static boolean listingRow(String text) {
        return ROW.matcher(text).matches();
    }

    static Parsed parse(String part, String ref, Strength strength) {
        var values = new ArrayList<OfferRequirements.Language>();
        boolean ambiguous = false;
        for (String clause : CLAUSE.split(part)) {
            var names = LANGUAGE.matcher(clause);
            if (!names.find()) continue;
            String name = key(names.group());
            if (names.find()) {
                ambiguous = true;
                continue;
            }
            var levels = PROFICIENCY.matcher(clause);
            if (!levels.find()) {
                if (listingRow(clause.strip()) || LANGUAGE_CONTEXT.matcher(clause).find())
                    values.add(new OfferRequirements.Language(ref + "-language-" + name, name, Proficiency.UNKNOWN, strength));
                continue;
            }
            Proficiency level = proficiency(levels.group());
            if (levels.find()) {
                ambiguous = true;
                continue;
            }
            values.add(new OfferRequirements.Language(ref + "-language-" + name, name, level, strength));
        }
        return new Parsed(List.copyOf(values), ambiguous);
    }

    static void add(List<OfferRequirements.Language> values, OfferRequirements.Language item) {
        if (values.stream().anyMatch(existing -> covers(existing, item))) return;
        values.removeIf(existing -> covers(item, existing));
        if (values.size() < 8) values.add(item);
    }

    private static boolean covers(OfferRequirements.Language first, OfferRequirements.Language second) {
        if (!first.language().equals(second.language()) || first.strength().compareTo(second.strength()) > 0) return false;
        return second.minimum() == Proficiency.UNKNOWN
                || first.minimum() != Proficiency.UNKNOWN && first.minimum().compareTo(second.minimum()) >= 0;
    }

    private static String key(String name) {
        if (name.startsWith("angielsk") || name.equals("english")) return "angielski";
        if (name.startsWith("niemieck") || name.equals("german")) return "niemiecki";
        return "polski";
    }

    private static Proficiency proficiency(String level) {
        if (level.equals("native")) return Proficiency.NATIVE;
        if (level.startsWith("fluen") || level.startsWith("biegl")) return Proficiency.C1;
        return Proficiency.valueOf(level.toUpperCase(Locale.ROOT));
    }

    static void listing(List<OfferRequirements.Language> languages,
                        com.workdone.backend.common.model.SourceMetadata.Skill skill, String ref) {
        String name = fold(skill.name());
        if (!listingRow(name)) return;
        String level = fold(skill.level());
        Strength strength = skill.preferred() ? PREFERRED : UNSPECIFIED;
        String statement = label(name) && levelLine(level) ? name.replaceFirst("[:.]$", "") + " " + level : name;
        parse(statement, ref, strength).values().forEach(value -> add(languages, value));
    }
}
