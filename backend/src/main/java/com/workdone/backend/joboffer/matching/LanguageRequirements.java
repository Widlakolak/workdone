package com.workdone.backend.joboffer.matching;

import com.workdone.backend.joboffer.eligibility.RequirementEvidence.Strength;
import com.workdone.backend.profile.domain.CandidateFact.Proficiency;
import com.workdone.backend.joboffer.matching.OfferRequirements.Language;
import com.workdone.backend.joboffer.matching.OfferRequirements.LevelDescription;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import static com.workdone.backend.joboffer.eligibility.RequirementEvidence.Strength.*;
import static com.workdone.backend.joboffer.matching.MatchingVocabulary.fold;

final class LanguageRequirements {
    private static final String NAME = "english|angielsk\\p{L}*|polish|polsk\\p{L}*|german|niemieck\\p{L}*|"
            + "french|francusk\\p{L}*|spanish|hiszpansk\\p{L}*|italian|wlosk\\p{L}*|ukrainian|ukrainsk\\p{L}*|"
            + "portuguese|portugalsk\\p{L}*|dutch|niderlandzk\\p{L}*|russian|rosyjsk\\p{L}*";
    private static final String LEVEL = "[abc][12]|native|ojczyst\\p{L}*|mother tongue";
    private static final String DESCRIPTION = "fluent|fluency|biegl\\p{L}*|plynn\\p{L}*|communicative|komunikatywn\\p{L}*|advanced|intermediate|basic";
    private static final Pattern DESCRIPTIVE = OfferRequirements.pattern(DESCRIPTION);
    private static final Pattern OR = OfferRequirements.pattern("or|lub|albo|badz");
    private static final Pattern START = Pattern.compile("^(?:(?:jezyk|language|" + DESCRIPTION + "|" + LEVEL + ") )?(?:" + NAME + ")\\b");
    private static final Pattern LANGUAGE = OfferRequirements.pattern(NAME);
    private static final Pattern PROFICIENCY = OfferRequirements.pattern(LEVEL);
    private static final Pattern LABEL = Pattern.compile("(?:jezyk |language )?(?:" + NAME + ")[.:]?");
    private static final Pattern LEVEL_LINE = Pattern.compile("(?:min(?:imum)?[.:]? |(?:level|poziom)[.:]? )?(" + LEVEL + "|" + DESCRIPTION + ")[.!]?");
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

    static boolean startsWithLanguage(String text) {
        return START.matcher(text).find();
    }

    static Parsed parse(String part, String ref, Strength strength) {
        if (!LANGUAGE.matcher(part).find()) return new Parsed(List.of(), false);
        var values = new ArrayList<Language>();
        boolean ambiguous = false;
        for (String clause : CLAUSE.split(part)) {
            var branches = OR.split(clause, -1);
            var options = new ArrayList<Language>();
            for (String branch : branches) {
                var names = LANGUAGE.matcher(branch);
                if (!names.find()) continue;
                String name = key(names.group());
                if (names.find()) {
                    ambiguous = true;
                    continue;
                }
                var levels = PROFICIENCY.matcher(branch);
                Proficiency level = Proficiency.UNKNOWN;
                LevelDescription description = null;
                if (levels.find()) {
                    level = proficiency(levels.group());
                    if (levels.find()) {
                        description = LevelDescription.RANGE;
                        level = Proficiency.UNKNOWN;
                        ambiguous = true;
                    }
                } else if (DESCRIPTIVE.matcher(branch).find()) {
                    description = LevelDescription.DESCRIPTIVE;
                } else if (!listingRow(branch.strip()) && !branch.strip().matches("(?:" + NAME + ") (?:required|preferred|optional)[.!]?")) {
                    if (!startsWithLanguage(branch.strip()) && !LANGUAGE_CONTEXT.matcher(branch).find()) continue;
                    description = LevelDescription.UNRECOGNIZED;
                }
                options.add(new Language(ref + "-language-" + name, name, level, strength, description, null));
            }
            if (branches.length == 1) values.addAll(options);
            else if (options.size() != branches.length || options.size() > 8 || CLAUSE.matcher(part).find()
                    || options.stream().anyMatch(a -> a.minimum() == Proficiency.UNKNOWN && a.description() == null)
                    && options.stream().anyMatch(a -> a.minimum() != Proficiency.UNKNOWN)) {
                return new Parsed(List.of(), true);
            } else {
                var first = options.getFirst();
                values.add(new Language(first.id(), first.language(), first.minimum(), strength, first.description(),
                        options.subList(1, options.size())));
            }
        }
        return new Parsed(List.copyOf(values), ambiguous);
    }

    static boolean add(List<Language> values, Language item) {
        if (values.stream().anyMatch(existing -> covers(existing, item))) return true;
        values.removeIf(existing -> covers(item, existing));
        if (values.stream().mapToInt(v -> 1 + v.alternatives().size()).sum() + item.alternatives().size() >= 8) return false;
        values.add(item);
        return true;
    }

    private static boolean covers(Language first, Language second) {
        if (!first.language().equals(second.language()) || first.strength().compareTo(second.strength()) > 0
                || !first.alternatives().equals(second.alternatives())) return false;
        if (second.minimum() == Proficiency.UNKNOWN)
            return second.description() == null || first.description() == second.description()
                    || second.strength() == UNSPECIFIED && first.minimum() != Proficiency.UNKNOWN;
        if (first.minimum() == Proficiency.NATIVE || second.minimum() == Proficiency.NATIVE) return first.minimum() == second.minimum();
        return first.minimum() != Proficiency.UNKNOWN && first.minimum().compareTo(second.minimum()) >= 0;
    }

    private static String key(String name) {
        if (name.startsWith("angielsk") || name.equals("english")) return "angielski";
        if (name.startsWith("niemieck") || name.equals("german")) return "niemiecki";
        if (name.startsWith("francusk") || name.equals("french")) return "francuski";
        if (name.startsWith("hiszpansk") || name.equals("spanish")) return "hiszpański";
        if (name.startsWith("wlosk") || name.equals("italian")) return "włoski";
        if (name.startsWith("ukrainsk") || name.equals("ukrainian")) return "ukraiński";
        if (name.startsWith("portugalsk") || name.equals("portuguese")) return "portugalski";
        if (name.startsWith("niderlandzk") || name.equals("dutch")) return "niderlandzki";
        if (name.startsWith("rosyjsk") || name.equals("russian")) return "rosyjski";
        return "polski";
    }

    private static Proficiency proficiency(String level) {
        if (level.length() != 2) return Proficiency.NATIVE;
        return Proficiency.valueOf(level.toUpperCase(Locale.ROOT));
    }

    static void listing(List<OfferRequirements.Language> languages,
                        com.workdone.backend.common.model.SourceMetadata.Skill skill, String ref) {
        String name = fold(skill.name());
        if (!listingRow(name)) return;
        String level = fold(skill.level());
        Strength strength = skill.preferred() ? PREFERRED : UNSPECIFIED;
        String statement = label(name) && !level.isBlank()
                ? name.replaceFirst("[:.]$", "") + " " + (levelLine(level) ? level : "level unknown") : name;
        parse(statement, ref, strength).values().forEach(value -> add(languages, value));
    }
}
