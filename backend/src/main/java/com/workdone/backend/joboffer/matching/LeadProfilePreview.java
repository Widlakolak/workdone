package com.workdone.backend.joboffer.matching;

import com.workdone.backend.configuration.SearchProfile;
import com.workdone.backend.joboffer.eligibility.OfferText;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static com.workdone.backend.joboffer.matching.MatchingVocabulary.Role.BACKEND_DEVELOPER;
import static com.workdone.backend.joboffer.matching.MatchingVocabulary.Role.SOFTWARE_DEVELOPER;

public final class LeadProfilePreview {
    private static final Pattern PROJECT_WORK = Pattern.compile(
            "\\b(?:freelanc(?:e|er|ing)|project based|praca projektowa|wspolpraca projektowa|zlece)\\b");
    private static final Pattern NEGATED_WORK = Pattern.compile(
            "\\b(?:no|not|non|bez|nie) (?:freelanc\\w*|project based)\\b");
    private static final Pattern OTHER_STACK = Pattern.compile(
            "\\b(?:next[.]?js|javascript|typescript|python|go|rust)\\b");

    private LeadProfilePreview() {}

    enum Group { PRELIMINARY_INTEREST, OTHER, NEEDS_INFORMATION }
    enum Reason { TITLE_SIGNAL, NO_ENABLED_PROFILE, TITLE_EXCLUDED, DIFFERENT_ROLE, INSUFFICIENT_TITLE_EVIDENCE }

    record Result(Group group, Reason reason, List<MatchingVocabulary.Role> roles, List<SearchProfile.Key> profiles) {}

    public static Map<SearchProfile.Key, SearchProfile.Settings> active(
            com.workdone.backend.configuration.ConfigurationStore store,
            com.workdone.backend.configuration.ConfigurationStore.Revision revision) {
        var profiles = new java.util.EnumMap<SearchProfile.Key, SearchProfile.Settings>(SearchProfile.Key.class);
        var selection = revision.configuration();
        selection.profiles().forEach((key, number) -> {
            var profile = store.profile(key, number);
            if (profile.settings().enabled()) profiles.put(key, profile.effective(selection.settings()));
        });
        return profiles;
    }

    public static List<SearchProfile.Key> interested(String title, Map<SearchProfile.Key, SearchProfile.Settings> profiles) {
        return reviewGmail(title, profiles).profiles();
    }

    static Result review(String title, Map<SearchProfile.Key, SearchProfile.Settings> profiles) {
        return review(title, profiles, RoleRecognition.recognizeTitle(title), true);
    }

    static Result reviewGmail(String title, Map<SearchProfile.Key, SearchProfile.Settings> profiles) {
        String normalized = MatchingVocabulary.fold(title);
        var recognition = RoleRecognition.recognizeTitle(title);
        boolean java = MatchingVocabulary.contains(normalized, "java");
        if (java && !recognition.otherBackend() && recognition.roles().equals(List.of(SOFTWARE_DEVELOPER))) {
            recognition = new RoleRecognition.Result(List.of(BACKEND_DEVELOPER), false, false);
        } else if (!java && recognition.roles().contains(BACKEND_DEVELOPER) && OTHER_STACK.matcher(normalized).find()) {
            recognition = new RoleRecognition.Result(recognition.roles(), true, recognition.allowsCriteriaFallback());
        }
        boolean freelance = PROJECT_WORK.matcher(normalized).find() && !NEGATED_WORK.matcher(normalized).find();
        return review(title, profiles, recognition, freelance);
    }

    private static Result review(String title, Map<SearchProfile.Key, SearchProfile.Settings> profiles,
                                 RoleRecognition.Result recognition, boolean allowFreelance) {
        var roles = recognition.roles();
        String normalized = MatchingVocabulary.fold(title);
        boolean ambiguousRole = roles.isEmpty() && !MatchingVocabulary.otherRole(normalized)
                || roles.equals(List.of(SOFTWARE_DEVELOPER));
        var matches = new ArrayList<SearchProfile.Key>();
        boolean enabled = false;
        boolean nonExcluded = false;
        boolean needsInformation = false;
        for (var key : SearchProfile.Key.values()) {
            var settings = profiles.get(key);
            if (settings == null || !settings.enabled()) continue;
            enabled = true;
            if (OfferText.matchedTitleExclusion(title, settings.criteria().exclusions()).isPresent()) continue;
            nonExcluded = true;
            if ((key != SearchProfile.Key.OTHER_INCOME && !ProfileApplicability.selectedRoles(recognition, settings).isEmpty())
                    || (ProfileApplicability.canUseCriteria(key, recognition)
                    && ProfileApplicability.matchesCriteria(key, settings, normalized, List.of()))) {
                if (key == SearchProfile.Key.FREELANCE_DEVELOPER && !allowFreelance) needsInformation = true;
                else matches.add(key);
            } else if (ambiguousRole || key == SearchProfile.Key.OTHER_INCOME) {
                needsInformation = true;
            }
        }
        if (!matches.isEmpty()) return new Result(Group.PRELIMINARY_INTEREST, Reason.TITLE_SIGNAL, roles, List.copyOf(matches));
        if (!enabled) return new Result(Group.NEEDS_INFORMATION, Reason.NO_ENABLED_PROFILE, roles, List.of());
        if (needsInformation) return new Result(Group.NEEDS_INFORMATION, Reason.INSUFFICIENT_TITLE_EVIDENCE, roles, List.of());
        return new Result(Group.OTHER, nonExcluded ? Reason.DIFFERENT_ROLE : Reason.TITLE_EXCLUDED, roles, List.of());
    }
}
