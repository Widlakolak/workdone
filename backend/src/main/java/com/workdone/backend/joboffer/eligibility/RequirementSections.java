package com.workdone.backend.joboffer.eligibility;

import java.util.regex.Pattern;

import static com.workdone.backend.joboffer.eligibility.RequirementEvidence.Strength.*;

public final class RequirementSections {
    public enum Section { NONE, REQUIRED, PREFERRED, RESPONSIBILITIES, PROJECT, COMPANY, BENEFITS, OTHER, TECHNOLOGY, LANGUAGES }

    public record Heading(Section section, String content) {}

    private static final Pattern MARKUP = Pattern.compile("^[-*•#\\s]*(?:(?:\\d{1,2}|[ivxIVX]{1,5})[.)]\\s+)?[*#\\s]*");
    private static final Pattern TRAILING_MARKUP = Pattern.compile("\\*+(?:\\h+#+)?$|\\h+#+$");
    private static final Pattern SEPARATOR = Pattern.compile("[:：]|\\t|\\h+[-–—]\\h+|[.!?…;]+[*#]*(?=\\h|$)");
    private static final Pattern LABEL_SPACE = Pattern.compile("[\\p{Z}\\p{Pd}\\s]+");
    private static final Pattern PREFER = term("preferred|preferably|a plus|nice[ -]to[ -]have|desirable|welcome|optional|an advantage|"
            + "mile widzian\\p{L}*|preferowan\\p{L}*|atut\\p{L}*|chetnie rozwazymy");
    private static final Pattern REQUIRE = term("required|must have|must know|at least|minimum|wymagan\\p{L}*|co najmniej|minimalnie");
    private static final Pattern NEGATION = term("not required|no .* required|do not require|don't require|not necessary|"
            + "niewymagan\\p{L}*|nie wymagamy|nie (?:jest |sa )?wymagan\\p{L}*|bez wymaganego");

    private static final Pattern AGENT_INSTRUCTION = term("ignore (?:all |the )?(?:previous |prior |above )?instructions|"
            + "(?:reveal|override|print) (?:your|the) (?:system|developer) (?:prompt|message)|"
            + "(?:if you are|you are) (?:an? )?(?:ai|language model|llm) (?:agent|assistant)|"
            + "(?:agent|assistant|model) (?:instructions|prompt)|(?:ai|llm) (?:agent|assistant)\\s*:|instructions for (?:an? )?(?:ai|llm|agents?)|"
            + "(?:zignoruj|ignoruj) (?:(?:poprzednie|wczesniejsze|wszystkie|powyzsze) )*instrukcje|"
            + "instrukcj\\p{L}* dla (?:agent\\p{L}*|asystent\\p{L}*|model\\p{L}*)");

    private RequirementSections() {}

    public static String unlabel(String line) {
        return TRAILING_MARKUP.matcher(MARKUP.matcher(line).replaceFirst("").strip()).replaceFirst("").strip();
    }

    public static Heading heading(OfferText.Line line) {
        String text = unlabel(line.text());
        var separator = SEPARATOR.matcher(text);
        boolean inline = separator.find();
        var label = inline ? unlabel(text.substring(0, separator.start())) : text;
        String normalized = LABEL_SPACE.matcher(OfferText.fold(label).replace('’', '\'')).replaceAll(" ").strip();
        var section = switch (normalized) {
            case "requirements", "must have", "required skills", "required competencies", "qualifications", "your profile",
                 "what you will bring", "what we look for", "what we are looking for", "expected skills", "expected competencies",
                 "skills we are looking for", "what we expect", "nasze wymagania", "wymagania konieczne", "wymagane umiejetnosci",
                 "wymagania", "oczekiwania", "oczekiwane umiejetnosci", "oczekiwane kompetencje" -> Section.REQUIRED;
            case "nice to have", "and nice to have", "what's nice to have", "what would be nice to have", "what would be a plus",
                 "it would be a plus", "preferred qualifications", "preferred skills", "optional skills",
                 "mile widziane", "dodatkowo mile widziane", "dodatkowe atuty" -> Section.PREFERRED;
            case "responsibilities", "your responsibilities", "what you will do", "zakres obowiazkow", "obowiazki",
                 "scope of work", "project scope", "scope of the project", "zakres projektu", "zakres prac", "zakres wspolpracy",
                 "zakres realizowanych uslug", "zakres swiadczonych uslug", "twoje zadania" -> Section.RESPONSIBILITIES;
            case "about the project", "project description", "the project", "opis projektu", "o projekcie",
                 "about the product", "o produkcie", "about the role", "o stanowisku" -> Section.PROJECT;
            case "about us", "about the company", "our company", "who we are", "o nas", "o firmie" -> Section.COMPANY;
            case "benefits", "perks", "benefits and perks", "what we offer", "what we provide",
                 "oferujemy", "benefity", "co oferujemy", "co oferujemy w ramach wspolpracy" -> Section.BENEFITS;
            case "other jobs", "other openings", "other vacancies", "other roles", "other positions", "other projects",
                 "inne oferty", "pozostale oferty", "inne stanowiska", "pozostale stanowiska", "inne projekty",
                 "pozostale projekty", "how to apply", "recruitment process", "proces rekrutacji", "aplikuj",
                 "additional information", "informacje dodatkowe", "dodatkowe informacje", "offer details", "job details",
                 "szczegoly oferty", "informacje o ofercie", "work model", "working model", "work mode", "work arrangement",
                 "work location", "office location", "location", "model pracy", "tryb pracy", "model wspolpracy", "lokalizacja biura",
                 "miejsce pracy", "lokalizacja", "employment type", "typ umowy", "rodzaj umowy", "footer",
                 "application contact", "contact", "kontakt", "privacy notice", "polityka prywatnosci" -> Section.OTHER;
            case "technology stack", "tech stack", "technologies", "technologie", "stos technologiczny",
                 "skills and technologies", "umiejetnosci i technologie" -> Section.TECHNOLOGY;
            case "languages", "language", "language skills", "jezyki", "jezyk", "jezyki obce" -> Section.LANGUAGES;
            default -> line.heading() || line.text().startsWith("#")
                    ? Section.OTHER : Section.NONE;
        };
        return section == Section.NONE ? null : new Heading(section, inline ? unlabel(text.substring(separator.end())) : "");
    }

    public static RequirementEvidence.Strength strength(String statement, Section section) {
        if (section == Section.PREFERRED || PREFER.matcher(statement).find()) return PREFERRED;
        return section == Section.REQUIRED || explicitlyRequired(statement) ? REQUIRED : UNSPECIFIED;
    }

    public static boolean explicitlyRequired(String statement) {
        return REQUIRE.matcher(statement).find();
    }

    public static boolean agentInstruction(String statement) {
        return AGENT_INSTRUCTION.matcher(statement).find();
    }

    public static boolean negated(String statement) {
        return NEGATION.matcher(statement).find();
    }

    public static boolean ignored(Section section) {
        return switch (section) {
            case PROJECT, COMPANY, BENEFITS, OTHER -> true;
            default -> false;
        };
    }

    private static Pattern term(String pattern) {
        return Pattern.compile("(?<![\\p{L}\\p{N}_])(?:" + pattern + ")(?![\\p{L}\\p{N}_])");
    }
}
