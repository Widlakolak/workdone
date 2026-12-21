package com.workdone.backend.joboffer.matching;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

public final class MatchingVocabulary {
    public static final String VERSION = "pl-en-v8";

    public enum Role {
        SOFTWARE_DEVELOPER, BACKEND_DEVELOPER, FULL_STACK_DEVELOPER, FRONTEND_DEVELOPER,
        INTEGRATION_SPECIALIST, AUTOMATION_SPECIALIST, QA_TESTER, QA_AUTOMATION, DATA_ANALYST,
        TECHNICAL_SUPPORT, IMPLEMENTATION_SPECIALIST, AI_EVALUATION
    }

    private record Alias<T>(T key, String text, Pattern pattern) {}
    record Hit<T>(T value, int start, int end) {}

    private static final Pattern MARKS = Pattern.compile("\\p{M}+");
    private static final Pattern SPACES = Pattern.compile("[\\s\\p{Z}\\p{Pd}]+");
    private static final Pattern OTHER_ROLE = Pattern.compile(
            "\\b(?:engineering manager|software development manager|kierownik (?:zespolu|inzynierii)|"
                    + "property developer|real estate developer|deweloper nieruchomosci|industrial automation|automatyki przemyslowej|"
                    + "data scien(?:ce|tist)|data engineer|inzynier danych|business analyst|analityk biznesowy|customer service|obsluga klienta|"
                    + "mlops|ml engineer|machine learning engineer|model training engineer|"
                    + "graphic design(?:er)?|grafik komputerowy|sales (?:representative|manager|executive|specialist|associate|engineer)|"
                    + "head of sales|account (?:executive|manager)|specjalista ds[.]? sprzedazy|sprzedawca|handlowiec|"
                    + "(?:android|ios|mobile) (?:(?:application|software|java|kotlin|swift) )?(?:developer|engineer|programmer)|"
                    + "(?:developer|programista|software engineer) (?:android|ios)\\b|"
                    + "(?:hardware|mechanical|electrical|manufacturing|vehicle|materials) (?:qa|test|quality)|"
                    + "(?:qa|test|quality) (?:engineer|analyst) (?:for |of )?(?:hardware|manufacturing)|"
                    + "testow (?:sprzetu|materialow)|kontroli jakosci produkcji)\\b");
    static final int HIT_LIMIT = 96;
    private static final Pattern VERSION_LIST = Pattern.compile(
            "\\b(?:java|jdk) (?:se )?[1-9]\\d?(?:(?:\\s*/\\s*| (?:or|lub|albo) )[1-9]\\d?)+(?![\\p{L}\\p{N}_])");
    private static final Pattern VERSION_SEPARATOR = Pattern.compile("\\s*/\\s*| (?:or|lub|albo) ");
    static final Pattern UNCERTAIN_VERSION = Pattern.compile(
            "\\b(?:java|jdk) (?:se )?\\d+(?:\\+|[.]\\d|\\s*(?:−|to |do |\\.\\.)\\s*\\d| +\\d|\\s*/)");

    // Only offers express a choice. A candidate label must never certify every branch.
    static String expandVersions(String clause) {
        return VERSION_LIST.matcher(clause).replaceAll(match ->
                VERSION_SEPARATOR.matcher(match.group()).replaceAll(" or java "));
    }

    private static final Pattern JAVA_VERSION = Pattern.compile(
            "(?<![\\p{L}\\p{N}_])(?:java|jdk) (?:se )?([1-9][0-9]?)(?:\\+)?(?![\\p{L}\\p{N}_])");

    private static final List<Alias<Role>> ROLES = roleAliases();
    private static final List<Alias<String>> TECHNOLOGIES = technologies();
    private static final Set<Role> DEVELOPMENT = Set.of(Role.BACKEND_DEVELOPER, Role.FRONTEND_DEVELOPER,
            Role.FULL_STACK_DEVELOPER, Role.SOFTWARE_DEVELOPER);
    private static final List<Set<String>> TECHNOLOGY_RELATIONS = List.of(
            Set.of("SPRING_FRAMEWORK", "SPRING_BOOT"), Set.of("JPA", "SPRING_DATA_JPA", "HIBERNATE"),
            Set.of("SQL", "POSTGRESQL", "MYSQL", "H2"), Set.of("REST_API", "SOAP"),
            Set.of("DOCKER", "DOCKER_COMPOSE"), Set.of("JAVASCRIPT", "TYPESCRIPT"),
            Set.of("SELENIUM", "PLAYWRIGHT"), Set.of("KAFKA", "RABBITMQ"));

    private MatchingVocabulary() {}

    public static List<Role> roles(String title) {
        String normalized = fold(title);
        if (otherRole(normalized)) return List.of();
        var values = new ArrayList<>(hits(normalized, ROLES).stream().map(Hit::value).distinct().toList());
        if (values.stream().anyMatch(role -> role != Role.SOFTWARE_DEVELOPER)) values.remove(Role.SOFTWARE_DEVELOPER);
        return List.copyOf(values);
    }

    public static List<Role> cvHeadlineRoles(String headline) {
        var roles = new java.util.LinkedHashSet<>(RoleRecognition.recognizeTitle(headline).roles());
        String title = fold(headline);
        if (contains(title, "technical analyst") && contains(title, "sql")
                || contains(title, "analityk techniczny") && contains(title, "sql")) roles.add(Role.DATA_ANALYST);
        if (contains(title, "application support")) roles.add(Role.TECHNICAL_SUPPORT);
        if (contains(title, "integration engineer")) roles.add(Role.INTEGRATION_SPECIALIST);
        if (contains(title, "java backend") && roles.contains(Role.FULL_STACK_DEVELOPER)) roles.add(Role.BACKEND_DEVELOPER);
        return List.copyOf(roles);
    }

    static boolean explicitRoleLabel(String title) {
        String label = title.replaceFirst("^(?:(?:junior|mid|medior|senior|regular|mlodszy|starszy) )", "")
                .replaceFirst("[.!]$", "");
        return !otherRole(label) && ROLES.stream().anyMatch(alias -> alias.text().equals(label));
    }

    static boolean otherRole(String title) {
        return OTHER_ROLE.matcher(title).find();
    }

    public static List<String> skills(String text) {
        String normalized = fold(text);
        // Ambiguous labels in CVs, titles and approved facts do not attest a particular release.
        normalized = VERSION_LIST.matcher(normalized).replaceAll(" ");
        normalized = UNCERTAIN_VERSION.matcher(normalized).replaceAll(" ");
        return skillHits(normalized).stream().map(Hit::value).distinct().toList();
    }

    static List<Hit<String>> skillHits(String normalized) {
        var ranges = new ArrayList<>(hits(normalized, TECHNOLOGIES));
        var versions = JAVA_VERSION.matcher(normalized);
        while (versions.find() && ranges.size() < HIT_LIMIT) {
            int start = versions.start();
            int end = versions.end();
            ranges.removeIf(hit -> hit.value().equals("JAVA") && hit.start() >= start && hit.end() <= end);
            ranges.add(new Hit<>("JAVA_" + versions.group(1), start, end));
        }
        ranges.sort(Comparator.comparingInt(Hit::start));
        return List.copyOf(ranges);
    }

    static boolean exactSkill(String requested, String observed) {
        return requested.equals(observed) || requested.equals("JAVA") && observed.startsWith("JAVA_");
    }

    static boolean relatedSkill(String requested, String observed) {
        return TECHNOLOGY_RELATIONS.stream().anyMatch(group -> group.contains(requested) && group.contains(observed));
    }

    static boolean relatedRole(Role requested, Role observed) {
        // A neighbouring job title alone cannot attest to a different discipline.
        return requested == Role.QA_TESTER && observed == Role.QA_AUTOMATION
                || DEVELOPMENT.contains(requested) && DEVELOPMENT.contains(observed)
                && (requested == Role.SOFTWARE_DEVELOPER || observed == Role.SOFTWARE_DEVELOPER
                || requested == Role.FULL_STACK_DEVELOPER || observed == Role.FULL_STACK_DEVELOPER);
    }

    public static String fold(String value) {
        if (value == null) return "";
        String bounded = value.substring(0, Math.min(24_000, value.length()));
        String normalized = Normalizer.normalize(bounded, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT).replace('ł', 'l');
        return SPACES.matcher(MARKS.matcher(Normalizer.normalize(normalized, Normalizer.Form.NFD)).replaceAll("")).replaceAll(" ").strip();
    }

    static boolean contains(String haystack, String phrase) {
        return !phrase.isBlank() && words(phrase).matcher(haystack).find();
    }

    private static Pattern words(String phrase) {
        return Pattern.compile("(?<![\\p{L}\\p{N}_])" + Pattern.quote(phrase) + "(?![\\p{L}\\p{N}_])");
    }

    private static <T> List<Hit<T>> hits(String normalized, List<Alias<T>> aliases) {
        var found = new ArrayList<Hit<T>>();
        for (var alias : aliases) {
            var matcher = alias.pattern().matcher(normalized);
            while (matcher.find()) {
                int start = matcher.start();
                int end = matcher.end();
                if ((alias.text().equals("js") || alias.text().equals("ts"))
                        && start > 0 && normalized.charAt(start - 1) == '.') continue;
                if (found.stream().noneMatch(prior -> start < prior.end() && end > prior.start()))
                    found.add(new Hit<>(alias.key(), start, end));
                if (found.size() >= HIT_LIMIT) break;
            }
            if (found.size() >= HIT_LIMIT) break;
        }
        found.sort(Comparator.comparingInt(Hit::start));
        return found;
    }

    private static <T> List<Alias<T>> aliases(Map<T, String> groups) {
        return groups.entrySet().stream().flatMap(entry -> java.util.Arrays.stream(entry.getValue().split("\\|"))
                        .map(MatchingVocabulary::fold).distinct().map(label -> new Alias<>(entry.getKey(), label, words(label))))
                .sorted(Comparator.<Alias<T>>comparingInt(a -> a.text().length()).reversed().thenComparing(Alias::text))
                .toList();
    }

    private static List<Alias<Role>> roleAliases() {
        return aliases(Map.ofEntries(
                Map.entry(Role.SOFTWARE_DEVELOPER, "developer|software developer|software engineer|application developer|application engineer|programmer|programista|programistka|inżynier oprogramowania|specjalista ds. rozwoju oprogramowania"),
                Map.entry(Role.BACKEND_DEVELOPER, "backend developer|back-end developer|backend engineer|backend programmer|programista backend|programista back-end|inżynier backend|backend software engineer"),
                Map.entry(Role.FULL_STACK_DEVELOPER, "full stack developer|fullstack developer|full stack engineer|fullstack engineer|full stack software engineer|fullstack software engineer|full stack software developer|fullstack software developer|programista full stack"),
                Map.entry(Role.FRONTEND_DEVELOPER, "frontend developer|front-end developer|frontend engineer|front-end engineer|frontend software engineer|front-end software engineer|programista frontend"),
                Map.entry(Role.INTEGRATION_SPECIALIST, "integration specialist|integration engineer|integration developer|API integration developer|API integration engineer|AI integration engineer|integration software engineer|specjalista ds. integracji|specjalista ds. integracji systemów|specjalisty ds. integracji|specjalistę ds. integracji|programista integracji|inżynier integracji"),
                Map.entry(Role.AUTOMATION_SPECIALIST, "automation specialist|automation engineer|AI automation engineer|AI automation specialist|workflow automation engineer|process automation developer|workflow automation specialist|specjalista ds. automatyzacji|programista automatyzacji|specjalista ds. automatyzacji procesów|specjalisty ds. automatyzacji|specjalistę ds. automatyzacji|specjalistki ds. automatyzacji|specjalistkę ds. automatyzacji|specjalista ds automatyzacji|specjalisty ds automatyzacji"),
                Map.entry(Role.QA_TESTER, "QA tester|QA engineer|general QA engineer|manual QA engineer|quality assurance engineer|software QA engineer|QA analyst|software test engineer|software tester|quality assurance tester|manual tester|tester oprogramowania|tester manualny|tester aplikacji"),
                Map.entry(Role.QA_AUTOMATION, "QA automation engineer|test automation engineer|automation QA engineer|software QA automation engineer|automation tester|SDET|software developer in test|software development engineer in test|tester automatyzujący|inżynier automatyzacji testów"),
                Map.entry(Role.DATA_ANALYST, "data analyst|reporting analyst|BI analyst|business intelligence analyst|analityk danych|analityk raportowania|analityk BI"),
                Map.entry(Role.TECHNICAL_SUPPORT, "technical support|technical support specialist|technical support engineer|application support specialist|application support engineer|software support engineer|IT support engineer|support engineer|IT support specialist|wsparcie techniczne|specjalista wsparcia technicznego|specjalista wsparcia aplikacji"),
                Map.entry(Role.IMPLEMENTATION_SPECIALIST, "implementation specialist|implementation consultant|implementation engineer|software implementation specialist|specjalista ds. wdrożeń|konsultant wdrożeniowy|specjalista wdrożeniowy"),
                Map.entry(Role.AI_EVALUATION, "AI trainer|AI evaluator|AI training specialist|AI response evaluator|trener AI|specjalista ds. oceny AI")
        ));
    }

    private static List<Alias<String>> technologies() {
        var groups = new LinkedHashMap<String, String>();
        for (var name : List.of("JAVA", "KOTLIN", "HIBERNATE", "JPA", "JDBC", "SOAP", "SQL", "MYSQL", "H2", "REDIS",
                "KAFKA", "RABBITMQ", "MAVEN", "GRADLE", "JUNIT", "MOCKITO", "SELENIUM", "PLAYWRIGHT", "TESTCONTAINERS",
                "GIT", "JENKINS", "DOCKER", "LINUX", "REACT", "HTML", "CSS", "XML", "JSON", "PYTHON", "EXCEL", "TABLEAU",
                "SALESFORCE", "KUBERNETES", "GRAPHQL", "GITLAB", "N8N")) groups.put(name, name);
        for (var name : List.of("VAADIN", "NX", "NGRX", "BITBUCKET", "ELK", "LIQUIBASE", "FEIGN"))
            groups.put(name, name);
        groups.put("ANGULAR", "angular|angulara|angularem|angularze");
        groups.put("MICROFRONTENDS", "microfrontend|microfrontends|micro frontends|mikrofrontendy|mikrofrontendow");
        groups.put("SONARQUBE", "sonarqube|sonar");
        groups.put("PL_SQL", "pl/sql");
        groups.put("IBM_MQ", "ibm mq");
        groups.put("REACT_NATIVE", "react native");
        groups.put("PYTHON", "python|pythona|pythonem|pythonie");
        groups.put("REACT", "react|react.js|reacta|reactem|reacie");
        groups.put("C_SHARP", "c#|c sharp|csharp");
        groups.put("POSTGRESQL", "postgresql|postgres sql|postgres|psql");
        groups.put("SPRING_BOOT", "spring boot|springboot");
        groups.put("SPRING_FRAMEWORK", "spring framework|spring");
        groups.put("SPRING_SECURITY", "spring security");
        groups.put("SPRING_DATA_JPA", "spring data jpa");
        groups.put("REST_API", "rest|rest api|api rest|restful");
        groups.put("OPENAPI", "openapi|open api|swagger");
        groups.put("GITHUB_ACTIONS", "github actions");
        groups.put("CI_CD", "ci/cd|ci cd|continuous integration");
        groups.put("DOCKER_COMPOSE", "docker compose");
        groups.put("JAVASCRIPT", "javascript|java script|js");
        groups.put("TYPESCRIPT", "typescript|type script|ts");
        groups.put("POWER_BI", "power bi|powerbi");
        groups.put("POWER_AUTOMATE", "power automate");
        return aliases(groups);
    }
}
