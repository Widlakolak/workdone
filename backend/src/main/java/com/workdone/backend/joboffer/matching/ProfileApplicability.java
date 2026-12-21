package com.workdone.backend.joboffer.matching;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.configuration.SearchProfile;
import com.workdone.backend.joboffer.ingestion.SearchContext;
import com.workdone.backend.joboffer.ingestion.SearchPlanner;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static com.workdone.backend.joboffer.matching.MatchingVocabulary.*;
import static com.workdone.backend.joboffer.matching.MatchingVocabulary.Role.*;

final class ProfileApplicability {
    private static final Map<SearchProfile.Key, Set<Role>> PROFILE_ROLES = Map.of(
            SearchProfile.Key.JAVA_BACKEND, Set.of(BACKEND_DEVELOPER),
            SearchProfile.Key.FULL_STACK, Set.of(FULL_STACK_DEVELOPER, FRONTEND_DEVELOPER),
            SearchProfile.Key.INTEGRATION_AUTOMATION, Set.of(INTEGRATION_SPECIALIST, AUTOMATION_SPECIALIST, IMPLEMENTATION_SPECIALIST),
            SearchProfile.Key.QA_TESTING, Set.of(QA_TESTER, QA_AUTOMATION),
            SearchProfile.Key.DATA_ANALYST, Set.of(DATA_ANALYST),
            SearchProfile.Key.TECHNICAL_SUPPORT, Set.of(TECHNICAL_SUPPORT, IMPLEMENTATION_SPECIALIST),
            SearchProfile.Key.FREELANCE_DEVELOPER, Set.of(BACKEND_DEVELOPER, FULL_STACK_DEVELOPER, SOFTWARE_DEVELOPER,
                    INTEGRATION_SPECIALIST, FRONTEND_DEVELOPER, AUTOMATION_SPECIALIST),
            SearchProfile.Key.AI_TRAINING_EVALUATION, Set.of(AI_EVALUATION));

    private ProfileApplicability() {}

    static Optional<List<Role>> match(JobOfferRecord offer, OfferRequirements.Analysis analysis, AssessmentEngine.Profile profile) {
        var settings = profile.settings();
        if (!settings.enabled()) return Optional.empty();
        var key = profile.revision().key();
        var target = SearchPlanner.target(key, settings);
        boolean freelance = RoleRecognition.isFreelance(offer);
        if (target == null || freelance && target == SearchContext.Target.EMPLOYMENT
                || !freelance && target == SearchContext.Target.FREELANCE) return Optional.empty();

        var recognition = analysis.recognition();
        var roles = recognition.roles();
        var selectedRoles = selectedRoles(recognition, settings);
        if (!selectedRoles.isEmpty() && key != SearchProfile.Key.OTHER_INCOME) return Optional.of(selectedRoles);

        if (!canUseCriteria(key, recognition)) return Optional.empty();

        String title = fold(offer.title());
        var skills = analysis.requirements().skills().stream().flatMap(req -> req.alternatives().stream()).distinct().toList();
        return matchesCriteria(key, settings, title, skills)
                ? Optional.of(selectedRoles.isEmpty() ? roles : selectedRoles) : Optional.empty();
    }

    static List<Role> selectedRoles(RoleRecognition.Result recognition, SearchProfile.Settings settings) {
        return recognition.roles().stream().filter(role -> settings.roles().stream().anyMatch(selected ->
                PROFILE_ROLES.getOrDefault(selected, Set.of()).contains(role)
                        && (selected != SearchProfile.Key.JAVA_BACKEND || !recognition.otherBackend()))).toList();
    }

    static boolean canUseCriteria(SearchProfile.Key key, RoleRecognition.Result recognition) {
        return key == SearchProfile.Key.OTHER_INCOME || recognition.allowsCriteriaFallback()
                && key != SearchProfile.Key.JAVA_BACKEND && key != SearchProfile.Key.FULL_STACK
                && key != SearchProfile.Key.FREELANCE_DEVELOPER;
    }

    static boolean matchesCriteria(SearchProfile.Key key, SearchProfile.Settings settings, String title, List<String> skills) {
        var criteria = settings.criteria();
        if (key != SearchProfile.Key.OTHER_INCOME) {
            // Only a configured job title can substitute for an unrecognised role.
            return criteria.keywords() != null && criteria.keywords().stream().map(MatchingVocabulary::fold)
                    .anyMatch(label -> label.contains(" ") && label.equals(title) && skills(label).isEmpty());
        }
        return criteria.required() != null && !criteria.required().isEmpty()
                ? criteria.required().stream().allMatch(label -> matches(List.of(label), title, skills))
                : matches(criteria.preferred(), title, skills);
    }

    private static boolean matches(List<String> labels, String title, List<String> requirements) {
        return labels != null && labels.stream().anyMatch(label -> contains(title, fold(label))
                || skills(label).stream().anyMatch(requirements::contains));
    }
}
