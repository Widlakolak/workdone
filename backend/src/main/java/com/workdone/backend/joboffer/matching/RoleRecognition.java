package com.workdone.backend.joboffer.matching;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.model.Opportunity;
import com.workdone.backend.joboffer.eligibility.OfferText;
import com.workdone.backend.profile.domain.CandidateFact.Employment;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import static com.workdone.backend.joboffer.matching.MatchingVocabulary.*;
import static com.workdone.backend.joboffer.matching.MatchingVocabulary.Role.*;

final class RoleRecognition {
    private static final Pattern AI_TITLE = phrase("(?:(?:generative |gen )?ai|genai|llm) (?:software |gtm )?engineer|"
            + "inzynier (?:ai|sztucznej inteligencji)");
    private static final Pattern GENERIC_TEST = phrase("test engineer|inzynier testow|specjalista ds[.]? testowania");
    private static final Pattern SOFTWARE_TEST = phrase("software|oprogramowani\\p{L}*|testy aplikacji|"
            + "testowani\\p{L}* aplikacji|api tests?|testy api|testy regresji|regression tests?|selenium|playwright|junit|cypress");
    private static final Pattern HARDWARE_TEST = phrase("hardware testing|test\\p{L}* (?:electrical|mechanical|hardware) (?:components?|systems?)|"
            + "manufacturing quality|test\\p{L}* (?:sprzetu|materialow)");
    private static final Pattern TEST_AUTOMATION = phrase("automat\\p{L}* (?:software |regression |api )?tests?|"
            + "(?:software |api )?test automation|automatyzacj\\p{L}* testow");
    private static final Pattern APP_SUPPORT = phrase("application support|wsparci\\p{L}* aplikacji");
    private static final Pattern SPRING = phrase("spring boot|springboot|spring framework|spring data(?: jpa)?|spring security");
    private static final Pattern BACKEND = phrase("back ?end|server side|microservices?|mikroserwis\\p{L}*");
    private static final Pattern UI = phrase("front ?end|angular|react|vue(?:[.]js)?|user interface|interfejs\\p{L}* uzytkownika");
    private static final Pattern OTHER_BACKEND = phrase("ruby(?: on rails)?|node[.]?js|nestjs|php|laravel|"
            + "asp[.]net|[.]net|c#|django|flask|fastapi|golang|elixir");
    private static final Pattern TEST_SCOPE = phrase("api test\\p{L}*|test\\p{L}* (?:backend |rest )?apis?|"
            + "test automation|automatyzacj\\p{L}* testow");
    private static final Pattern ACTION = Pattern.compile("^[-*• #]*(?:(?:you will|you'll|responsible for|we need you to|we are looking for someone to|"
            + "bedziesz|zlece|szukam wykonawcy do) )?(?:"
            + "build\\p{L}*|develop\\p{L}*|implement\\p{L}*|maintain\\p{L}*|moderni[sz]\\p{L}*|"
            + "extend\\p{L}*|deliver\\p{L}*|design\\p{L}*|integrat\\p{L}*|automat\\p{L}*|configur\\p{L}*|"
            + "test\\p{L}*|train\\p{L}*|treno\\p{L}*|connect\\p{L}*|wdro\\p{L}*|budow\\p{L}*|zbudu\\p{L}*|tworz\\p{L}*|rozw\\p{L}*|"
            + "rozbud\\p{L}*|moderniz\\p{L}*|utrzym\\p{L}*|integr\\p{L}*|polacz\\p{L}*|konfigur\\p{L}*|skonfigur\\p{L}*)\\b");
    private static final Pattern DELIVERY = phrase("build\\p{L}*|develop\\p{L}*|implement\\p{L}*|maintain\\p{L}*|moderni[sz]\\p{L}*|"
            + "extend\\p{L}*|deliver\\p{L}*|design\\p{L}*|(?:wdro|budow|zbudu|tworz|rozw|rozbud|moderniz|utrzym)\\p{L}*");
    private static final Pattern SOFTWARE = phrase("applications?|software|(?:web |backend )services?|"
            + "aplikacj\\p{L}*|oprogramowani\\p{L}*|mikroserwis\\p{L}*|uslug\\p{L}* webowych");
    private static final Pattern API = phrase("api|webhooks?|llm");
    private static final Pattern INTEGRATE = phrase("integrat\\p{L}*|integracj\\p{L}*|connect\\p{L}*|polacz\\p{L}*");
    private static final Pattern API_DELIVERY = phrase("(?:build|develop|implement|maintain|design) (?:[\\p{L}]+ ){0,3}(?:rest |graphql )?apis?|"
            + "(?:budow|zbudu|tworz|rozwija|wdraza)\\p{L}* (?:rest )?api");
    private static final Pattern CLIENT_REFERENCE = phrase("used by|consumed by|compatible with|used in other|"
            + "for (?:a|the|our) (?:react|angular|vue) (?:client|frontend|app)|"
            + "uzywan\\p{L}* (?:przez|w innych)|dla klienta");
    private static final Pattern SYSTEMS = phrase("system\\p{L}*|apps?|applications?|aplikacj\\p{L}*|erp|crm");
    private static final Pattern AUTOMATE = phrase("automat\\p{L}*|n8n|power automate|zapier");
    private static final Pattern WORKFLOW = phrase("workflows?|business process\\p{L}*|obieg\\p{L}* dokument\\p{L}*|"
            + "proces\\p{L}* biznes\\p{L}*|proces\\p{L}* (?:sprzedazy|operacyjn\\p{L}*)|"
            + "data processing|przetwarzani\\p{L}* danych|n8n|power automate|zapier");
    private static final Pattern MODEL_WORK = phrase("train\\p{L}* (?:ml |our |new |(?:machine learning|foundation) )?models?|"
            + "model training|trening\\p{L}* modeli|trenowani\\p{L}* modeli|mlops|data science");
    private static final Pattern INCIDENTAL = phrase("other (?:jobs|openings|vacancies|roles|teams|positions|projects)|"
            + "(?:inne|pozostale) (?:oferty|stanowiska|projekty)|across (?:the |our )company|company wide|"
            + "our (?:company|organisation|organization) (?:uses|works with)|w calej firmie");
    private static final Pattern GENERIC_LISTING = Pattern.compile(
            "(?:job |new |career |employment )?opportunity|job opening|hiring now|job offer|vacancy|"
            + "project|technical project|software project|oferta(?: pracy)?|ogloszenie(?: o prace)?|"
            + "rekrutacja|stanowisko|projekt|zlecenie|specjalista");
    private static final Pattern ROLE_FIELD = Pattern.compile("^(?:role|job title|stanowisko)\\s*:\\s*(.+)$");
    private static final Pattern RECRUITING = Pattern.compile("^(?:poszukujemy|szukamy|zatrudnimy) "
            + "((?:specjalisty|specjaliste|specjalistki|specjalistke) ds[.]? .+)$");
    private static final Pattern MANUAL = phrase("manual|manualn\\p{L}*");

    record Result(List<Role> roles, boolean otherBackend, boolean allowsCriteriaFallback) {}

    private enum Signal { JAVA, SPRING, SERVER, CLIENT, OTHER_BACKEND, SOFTWARE_TEST, HARDWARE_TEST }

    private final Set<Signal> work = EnumSet.noneOf(Signal.class);
    private final Set<Role> duties = EnumSet.noneOf(Role.class);
    private boolean javaOption;
    private boolean serverDelivery;
    private boolean testAutomation;
    private boolean modelWork;

    void requirement(String part, boolean project) {
        if (unrelatedText(part)) return;
        if (TEST_SCOPE.matcher(part).find()) {
            work.add(Signal.SOFTWARE_TEST);
            return;
        }
        addSignals(work, part);
        if (project) duties.addAll(deliveryRoles(part));
    }

    void duty(String part) {
        if (unrelatedText(part) || !ACTION.matcher(part).find()) return;
        if (DELIVERY.matcher(part).find() && !TEST_SCOPE.matcher(part).find()) {
            var signals = signals(part);
            if (CLIENT_REFERENCE.matcher(part).find()) signals.remove(Signal.CLIENT);
            serverDelivery |= signals.contains(Signal.SERVER) || signals.contains(Signal.SPRING);
            work.addAll(signals);
        } else {
            if (SOFTWARE_TEST.matcher(part).find()) work.add(Signal.SOFTWARE_TEST);
            if (HARDWARE_TEST.matcher(part).find()) work.add(Signal.HARDWARE_TEST);
        }
        if (TEST_AUTOMATION.matcher(part).find()) testAutomation = true;
        if (MODEL_WORK.matcher(part).find()) modelWork = true;
        duties.addAll(deliveryRoles(part));
    }

    Result recognize(JobOfferRecord offer, List<String> statedRoles) {
        addListingSignals(offer);
        String title = fold(offer.title());
        boolean project = isFreelance(offer);
        var original = recognize(title, project);
        if (statedRoles.isEmpty()) return original;
        boolean emptyListing = original.allowsCriteriaFallback() && GENERIC_LISTING.matcher(title).matches();
        boolean genericDeveloper = original.roles().equals(List.of(SOFTWARE_DEVELOPER)) && !original.otherBackend();
        if (!emptyListing && !genericDeveloper) return original;
        var declared = statedRoles.stream().map(field -> recognize(field, project)).distinct().toList();
        if (declared.size() != 1 || declared.getFirst().roles().size() != 1) return original;
        var role = declared.getFirst().roles().getFirst();
        return emptyListing || Set.of(BACKEND_DEVELOPER, FRONTEND_DEVELOPER, FULL_STACK_DEVELOPER).contains(role)
                ? declared.getFirst() : original;
    }

    static Result recognizeTitle(String title) {
        return new RoleRecognition().recognize(fold(title), false);
    }

    static List<String> alternativeBackendTechnologies(String title) {
        return OTHER_BACKEND.matcher(fold(title)).results().map(java.util.regex.MatchResult::group).distinct().toList();
    }

    static boolean roleField(String text) {
        return ROLE_FIELD.matcher(text).matches();
    }

    static String statedRole(String text) {
        var field = ROLE_FIELD.matcher(text);
        var intro = RECRUITING.matcher(text);
        if (field.matches()) {
            String title = field.group(1).replaceFirst("[.!]$", "");
            return explicitRoleLabel(title) ? title : "";
        }
        return intro.matches() && intro.group(1).length() <= 120 ? intro.group(1) : "";
    }

    static List<Role> approvedRoles(Employment employment, List<Role> titleRoles) {
        String title = fold(employment.position());
        if (!generalAiTitle(title) && !GENERIC_TEST.matcher(title).find()) return titleRoles;
        var recognition = new RoleRecognition();
        employment.responsibilities().stream().map(MatchingVocabulary::fold).forEach(recognition::duty);
        employment.skills().stream().map(MatchingVocabulary::fold).forEach(skill -> recognition.requirement(skill, false));
        return recognition.recognize(title, false).roles();
    }

    private Result recognize(String title, boolean project) {
        if (otherRole(title) || unrelatedText(title)) return new Result(List.of(), false, false);
        var roles = new ArrayList<>(MatchingVocabulary.roles(title));
        var titleDuties = roles.isEmpty() ? deliveryRoles(title) : List.<Role>of();
        var titleSignals = signals(title);
        boolean genericAi = generalAiTitle(title);
        boolean genericTest = GENERIC_TEST.matcher(title).find();
        boolean otherBackend = alternativeBackend(titleSignals) || !java(titleSignals) && !javaOption && alternativeBackend(work);

        if (genericAi && (roles.isEmpty() || roles.equals(List.of(SOFTWARE_DEVELOPER)))) {
            roles.clear();
            if (!modelWork) duties.stream().filter(role -> role == INTEGRATION_SPECIALIST || role == AUTOMATION_SPECIALIST).forEach(roles::add);
        } else if (roles.equals(List.of(QA_TESTER)) && work.contains(Signal.HARDWARE_TEST)
                && !titleSignals.contains(Signal.SOFTWARE_TEST) && !work.contains(Signal.SOFTWARE_TEST)) {
            return new Result(List.of(), false, false);
        } else if (genericTest && roles.isEmpty()
                && (titleSignals.contains(Signal.SOFTWARE_TEST) || work.contains(Signal.SOFTWARE_TEST) || testAutomation)) {
            roles.add(testAutomation ? QA_AUTOMATION : QA_TESTER);
        } else if (roles.equals(List.of(QA_TESTER)) && testAutomation && !MANUAL.matcher(title).find()) {
            roles.set(0, QA_AUTOMATION);
        } else if (roles.equals(List.of(SOFTWARE_DEVELOPER)) || roles.isEmpty() && APP_SUPPORT.matcher(title).find()) {
            if (APP_SUPPORT.matcher(title).find() && !serverDelivery)
                return new Result(List.of(TECHNICAL_SUPPORT), otherBackend, false);
            var refined = development(titleSignals, otherBackend);
            if (!refined.isEmpty()) {
                roles.clear();
                roles.addAll(refined);
            } else if (roles.isEmpty()) roles.add(TECHNICAL_SUPPORT);
        } else if (project && roles.isEmpty() && !genericTest) {
            roles.addAll(titleDuties);
            duties.stream().filter(role -> !roles.contains(role)).forEach(roles::add);
            if (roles.contains(SOFTWARE_DEVELOPER)) {
                if (roles.size() > 1) roles.remove(SOFTWARE_DEVELOPER);
                else if (javaBackend(titleSignals, otherBackend)) roles.set(0, BACKEND_DEVELOPER);
            }
        }
        boolean fallback = roles.isEmpty() && titleDuties.isEmpty() && !genericAi && !genericTest;
        return new Result(List.copyOf(roles), otherBackend, fallback);
    }

    private ArrayList<Role> development(Set<Signal> title, boolean otherBackend) {
        var roles = new ArrayList<Role>();
        boolean backend = javaBackend(title, otherBackend);
        if (backend) roles.add(BACKEND_DEVELOPER);
        if ((backend || title.contains(Signal.SERVER) || work.contains(Signal.SERVER))
                && (title.contains(Signal.CLIENT) || work.contains(Signal.CLIENT))) roles.add(FULL_STACK_DEVELOPER);
        return roles;
    }

    private boolean javaBackend(Set<Signal> title, boolean otherBackend) {
        if (otherBackend) return false;
        if (title.contains(Signal.SPRING)) return true;
        boolean java = java(title) || java(work);
        return java && (work.contains(Signal.SPRING) || title.contains(Signal.SERVER)
                || work.contains(Signal.SERVER) || title.containsAll(Set.of(Signal.JAVA, Signal.CLIENT)));
    }

    void backendOptions(String clause) {
        if (unrelatedText(clause) || TEST_SCOPE.matcher(clause).find()) return;
        var options = signals(clause);
        if (!options.contains(Signal.OTHER_BACKEND)) return;
        work.add(Signal.OTHER_BACKEND);
        javaOption |= java(options);
    }

    void listingTechnology(String text) {
        if (!unrelatedText(text)) addSignals(work, text);
    }

    private void addListingSignals(JobOfferRecord offer) {
        var metadata = offer.sourceMetadata();
        if (metadata == null) return;
        if (metadata.listing() != null && metadata.listing().skills() != null && !Boolean.TRUE.equals(metadata.technologyInferred()))
            metadata.listing().skills().stream().limit(40).filter(skill -> !skill.preferred()).forEach(skill -> listingTechnology(fold(skill.name())));
        if (metadata.categories() != null && !Boolean.TRUE.equals(metadata.technologyInferred()))
            metadata.categories().stream().limit(16).map(MatchingVocabulary::fold)
                    .filter(label -> BACKEND.matcher(label).matches()).forEach(label -> work.add(Signal.SERVER));
    }

    static boolean isFreelance(JobOfferRecord offer) {
        var type = offer.opportunityType();
        return type.freelance() || type == Opportunity.Type.UNKNOWN && offer.sourceMetadata() != null
                && offer.sourceMetadata().employmentTypes() != null
                && offer.sourceMetadata().employmentTypes().stream().limit(16).map(MatchingVocabulary::fold).anyMatch("freelance"::equals);
    }

    void projectScope(JobOfferRecord offer) {
        if (!isFreelance(offer) || offer.opportunity() == null || offer.opportunity().project() == null) return;
        for (var line : OfferText.requirements(offer.opportunity().project().scope()).lines()) {
            if (!line.omitted() && !line.heading()) duty(fold(line.text()));
        }
    }

    private static List<Role> deliveryRoles(String text) {
        if (!ACTION.matcher(text).find() || unrelatedText(text) || MODEL_WORK.matcher(text).find() || TEST_SCOPE.matcher(text).find()) return List.of();
        var roles = new ArrayList<Role>();
        if (API_DELIVERY.matcher(text).find() || INTEGRATE.matcher(text).find()
                && (API.matcher(text).find() || SYSTEMS.matcher(text).find())) roles.add(INTEGRATION_SPECIALIST);
        if (AUTOMATE.matcher(text).find() && WORKFLOW.matcher(text).find()) roles.add(AUTOMATION_SPECIALIST);
        if (roles.isEmpty() && DELIVERY.matcher(text).find() && SOFTWARE.matcher(text).find()) roles.add(SOFTWARE_DEVELOPER);
        return roles;
    }

    private static Set<Signal> signals(String text) {
        var target = EnumSet.noneOf(Signal.class);
        addSignals(target, text);
        return target;
    }

    private static void addSignals(Set<Signal> target, String text) {
        var technologies = skills(text);
        if (technologies.stream().anyMatch(skill -> exactSkill("JAVA", skill))) target.add(Signal.JAVA);
        if (SPRING.matcher(text).find()) target.add(Signal.SPRING);
        if (BACKEND.matcher(text).find() || API_DELIVERY.matcher(text).find()) target.add(Signal.SERVER);
        if (UI.matcher(text).find()) target.add(Signal.CLIENT);
        if (OTHER_BACKEND.matcher(text).find() || technologies.contains("PYTHON")) target.add(Signal.OTHER_BACKEND);
        if (SOFTWARE_TEST.matcher(text).find()) target.add(Signal.SOFTWARE_TEST);
        if (HARDWARE_TEST.matcher(text).find()) target.add(Signal.HARDWARE_TEST);
    }

    private static boolean java(Set<Signal> signals) {
        return signals.contains(Signal.JAVA) || signals.contains(Signal.SPRING);
    }

    private static boolean alternativeBackend(Set<Signal> signals) {
        return signals.contains(Signal.OTHER_BACKEND) && !java(signals);
    }

    private static boolean unrelatedText(String text) {
        return INCIDENTAL.matcher(text).find() || com.workdone.backend.joboffer.eligibility.RequirementSections.agentInstruction(text);
    }

    private static boolean generalAiTitle(String title) {
        return AI_TITLE.matcher(title).find();
    }

    private static Pattern phrase(String pattern) {
        return Pattern.compile("(?<![\\p{L}\\p{N}_])(?:" + pattern + ")(?![\\p{L}\\p{N}_])");
    }
}
