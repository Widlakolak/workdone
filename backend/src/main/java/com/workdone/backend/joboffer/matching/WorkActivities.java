package com.workdone.backend.joboffer.matching;

import com.workdone.backend.joboffer.eligibility.RequirementSections;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import static com.workdone.backend.joboffer.matching.MatchingVocabulary.*;
import static com.workdone.backend.joboffer.matching.MatchingVocabulary.Role.*;
import static com.workdone.backend.joboffer.matching.OfferRequirements.pattern;

/** Signals are combined only within one approved project or employment entry. */
record WorkActivities(Set<Role> projectRoles, Set<Role> transferable, List<String> tags) {
    private static final Pattern UNCONFIRMED = pattern("no|not|never|without|planned|planning|learning|tutorial|"
            + "nie|bez|brak|planowan\\p{L}*|nauka|kurs|in progress|to do");
    private static final String BUILD = "(?:built|build(?:ing)?|created?|develop(?:ed|ing|ment)?|implement(?:ed|ing|ation)?|"
            + "(?:zaimplement|implement|utworz|tworz|stworz|zbudow|budow|rozwij|opracow)\\p{L}*) "
            + "(?:(?:a|an|the|of|new|web|java|spring boot|react|python|restful|rest|graphql|wlasn\\p{L}*) ){0,4}";
    private static final Pattern SERVER = pattern(BUILD + "(?:apis?|endpoints?|back ?end|server side|microservices?|"
            + "mikroserwis\\p{L}*|uslug\\p{L}* backendow\\p{L}*|backend\\p{L}*)"
            + "(?! (?:tests?|testing|client|integrations?|testow|klient\\p{L}*))");
    private static final Pattern CLIENT = pattern(BUILD + "(?:front ?end\\p{L}*|user interface|ui|interfejs\\p{L}* uzytkownika)"
            + "(?! (?:tests?|testing|testow))");
    private static final Pattern BOTH = pattern("(?:and|oraz|i) (?:react )?front ?end\\p{L}*");
    private static final Pattern API_PROJECT = pattern("(?:rest(?:ful)? api|api rest)(?: (?:for|do|dla|w|in|z|with) .*)?[.]?");
    private static final Pattern FULL_STACK = pattern(BUILD + "full ?stack (?:applications?|apps?)");
    private static final Pattern APPLICATION = pattern(BUILD + "(?:applications?|apps?|software|aplikacj\\p{L}*|oprogramowani\\p{L}*)"
            + "(?! (?:tests?|testing|support))");
    private static final Pattern AUTOMATED_TESTS = pattern("automat(?:e|ed|ing) (?:rest |api |regression |software ){0,2}tests?"
            + "|(?:api )?test automation|automatyzacj\\p{L}* testow|zautomatyzow\\p{L}* testy|testy automatyczne");
    private static final Pattern INTEGRATION = pattern("(?:integrat(?:e|ed|ing|ion of)|(?:z?integracj|zintegrow)\\p{L}*) "
            + "(?:(?:an?|the|with|z|external|partner|zewnetrzn\\p{L}*|rest|llm|crm|system\\p{L}*) ){0,4}"
            + "(?:apis?|system\\p{L}*|crm|erp|webhooks?|llm)|(?:apis?|system|crm) integrations?"
            + "|(?:praca z|obsluga|utrzymanie) integracj\\p{L}*|(?:built|maintained) integrations?");
    private static final Pattern PROCESS = pattern("(?:automat\\p{L}*|zautomat\\p{L}*) (?:of )?(?:business |data |procesow )?"
            + "(?:workflows?|process(?:es|ing)?|proces\\p{L}*|przetwarzani\\p{L}* danych|obieg\\p{L}* dokumentow)"
            + "|(?:workflow|process|data processing) automation");
    private static final Pattern SEARCH = pattern(BUILD + "(?:semantic search|wyszukiwani\\p{L}* semantyczn\\p{L}*)");
    private static final Pattern MODEL = pattern("llms?|language models?|model\\p{L}* jezykow\\p{L}*");
    private static final Pattern EMBEDDINGS = pattern("embeddings?|embedding\\p{L}*|wektor\\p{L}*");
    private static final Pattern ANALYSIS = pattern("data analysis|analy[sz](?:e|ed|ing) (?:data|trends|metrics)|"
            + "analiz\\p{L}* (?:danych|dane|trend\\p{L}*|wskaznik\\p{L}*)");
    private static final Pattern REPORTS = pattern("reports?|reporting|dashboards?|raport\\p{L}*");
    private static final Pattern CONFIGURE = pattern("configur(?:ation|ed|ing|e)|(?:s?konfigur|skonfigurow)\\p{L}*");
    private static final Pattern DEPLOY = pattern("deploy(?:ed|ing|ment)?|rollout|wdroz\\p{L}*|wdraz\\p{L}*");
    private static final Pattern SYSTEM = pattern("systems?|software|applications?|crm|erp|system\\p{L}*|aplikacj\\p{L}*");
    private static final Pattern DIAGNOSIS = pattern("troubleshoot\\p{L}*|diagnos\\p{L}* (?:bugs?|errors?|defects?|issues?|bled\\p{L}*)"
            + "|debugging|analiz\\p{L}* bled\\p{L}*");

    static WorkActivities from(List<String> responsibilities, String description, List<String> technologies) {
        var statements = new ArrayList<>(responsibilities);
        if (description != null) statements.add(description);
        var tasks = statements.stream().map(MatchingVocabulary::fold)
                .filter(s -> !UNCONFIRMED.matcher(s).find() && !RequirementSections.agentInstruction(s)).toList();
        var tags = tasks.stream().flatMap(task -> OfferRequirements.transferTags(task).stream()).distinct().sorted().toList();
        var project = EnumSet.noneOf(Role.class);
        var transfer = EnumSet.noneOf(Role.class);
        String stack = fold(String.join(" ", technologies));
        String text = String.join(". ", tasks);
        String context = text + ". " + stack;

        // An explicitly described API with its implementation stack is also a deliverable.
        boolean apiProject = description != null && tasks.contains(fold(description))
                && API_PROJECT.matcher(fold(description)).matches() && !tags.contains("API_TESTING")
                && javaService(stack);
        boolean server = SERVER.matcher(text).find() || apiProject || FULL_STACK.matcher(text).find();
        boolean client = CLIENT.matcher(text).find() || FULL_STACK.matcher(text).find()
                || tasks.stream().anyMatch(t -> SERVER.matcher(t).find() && BOTH.matcher(t).find());
        boolean application = APPLICATION.matcher(text).find();
        if (server) project.add(BACKEND_DEVELOPER);
        if (client) project.add(FRONTEND_DEVELOPER);
        if (server && client) project.add(FULL_STACK_DEVELOPER);
        if (server || client || application) project.add(SOFTWARE_DEVELOPER);
        if (AUTOMATED_TESTS.matcher(text).find()) project.add(QA_AUTOMATION);
        if (tasks.stream().anyMatch(task -> INTEGRATION.matcher(task).find()
                && !OfferRequirements.transferTags(task).contains("API_TESTING"))
                || SEARCH.matcher(text).find() && MODEL.matcher(context).find() && EMBEDDINGS.matcher(context).find())
            project.add(INTEGRATION_SPECIALIST);
        if (PROCESS.matcher(text).find()) project.add(AUTOMATION_SPECIALIST);

        transfer.addAll(project);
        if (tags.contains("API_TESTING") || tags.contains("REGRESSION_TESTING")) transfer.add(QA_TESTER);
        if (tags.contains("APPLICATION_SUPPORT") || DIAGNOSIS.matcher(text).find()) transfer.add(TECHNICAL_SUPPORT);
        if (CONFIGURE.matcher(text).find() && DEPLOY.matcher(text).find() && SYSTEM.matcher(text).find())
            transfer.add(IMPLEMENTATION_SPECIALIST);
        if (contains(context, "sql") && REPORTS.matcher(text).find() && ANALYSIS.matcher(text).find())
            transfer.add(DATA_ANALYST);
        return new WorkActivities(project, transfer, tags);
    }

    private static boolean javaService(String stack) {
        var technologies = skills(stack);
        return technologies.contains("SPRING_BOOT") && technologies.stream().anyMatch(skill -> exactSkill("JAVA", skill));
    }
}
