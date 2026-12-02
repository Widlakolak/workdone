package com.workdone.backend.configuration;

import com.workdone.backend.common.config.WorkDoneProperties;
import com.workdone.backend.common.model.LocationPolicy;
import com.workdone.backend.joboffer.analysis.ScoreThresholds;
import lombok.With;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import static com.workdone.backend.configuration.Preferences.*;

@With
public record LegacySettings(ScoreThresholds thresholds, List<String> mustHaveKeywords, List<LocationPolicy> locationPolicies,
                             Boolean allowRemoteSearch, Boolean bestOfferFallbackEnabled, String preferredSeniority) {
    private static final Set<String> SENIORITY = Set.of("junior", "mid", "senior");

    public LegacySettings {
        mustHaveKeywords = labels(mustHaveKeywords, 32, 80);
        if (thresholds == null || mustHaveKeywords == null || locationPolicies == null || locationPolicies.size() > 24
                || allowRemoteSearch == null || bestOfferFallbackEnabled == null || preferredSeniority == null
                || !SENIORITY.contains(preferredSeniority)) throw invalid();
        locationPolicies = locationPolicies.stream().map(policy -> {
            if (policy == null) throw invalid();
            officeDays(policy.maxDaysInOffice());
            return new LocationPolicy(cityName(policy.city()), policy.allowRemote(), policy.allowHybrid(),
                    policy.allowOnsite(), policy.maxDaysInOffice());
        }).toList();
        unique(locationPolicies.stream().map(policy -> policy.city().toLowerCase(Locale.ROOT)).toList(), 24);
    }

    public static LegacySettings from(WorkDoneProperties properties) {
        var matching = properties.matching();
        var search = properties.search();
        var thresholds = matching == null ? ScoreThresholds.DEFAULTS : new ScoreThresholds(matching.semanticThreshold(),
                matching.instantThreshold(), matching.digestThreshold(), matching.archiveThreshold());
        var keywords = matching == null || matching.mustHaveKeywords() == null ? List.<String>of() : matching.mustHaveKeywords();
        String location = search == null || search.defaultLocation() == null ? "Poland" : search.defaultLocation();
        return new LegacySettings(thresholds, keywords, List.of(new LocationPolicy(location, true, true, true, 5)),
                search == null || search.allowRemote(), true, "junior");
    }

    public LegacySettings patch(String key, String value) {
        if (key == null || key.length() > 32 || value == null || value.length() > 2600) throw invalid();
        return switch (key.toLowerCase(Locale.ROOT)) {
            case "semantic", "instant", "digest", "archive" -> withThresholds(threshold(key.toLowerCase(Locale.ROOT), value));
            case "musthave" -> withMustHaveKeywords(value.isBlank() ? List.of() : Arrays.asList(value.split(",", -1)));
            case "remote" -> withAllowRemoteSearch(booleanValue(value));
            case "best_offer_fallback" -> withBestOfferFallbackEnabled(booleanValue(value));
            case "seniority" -> withPreferredSeniority(value.strip().toLowerCase(Locale.ROOT));
            case "location" -> withLocationPolicies(updateLocation(value));
            case "clear_locations" -> {
                if (!value.isBlank()) throw invalid();
                yield withLocationPolicies(List.of());
            }
            default -> throw invalid();
        };
    }

    private ScoreThresholds threshold(String key, String value) {
        try {
            if (!value.strip().matches("[0-9]{1,3}(\\.[0-9]{1,6})?")) throw invalid();
            double score = Double.parseDouble(value);
            return switch (key) {
                case "semantic" -> new ScoreThresholds(score, thresholds.instant(), thresholds.digest(), thresholds.archive());
                case "instant" -> new ScoreThresholds(thresholds.semantic(), score, thresholds.digest(), thresholds.archive());
                case "digest" -> new ScoreThresholds(thresholds.semantic(), thresholds.instant(), score, thresholds.archive());
                default -> new ScoreThresholds(thresholds.semantic(), thresholds.instant(), thresholds.digest(), score);
            };
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException(ScoreThresholds.VALIDATION_MESSAGE);
        }
    }

    private List<LocationPolicy> updateLocation(String value) {
        String[] parts = value.split(":", -1);
        if (parts.length != 4 && parts.length != 5) throw invalid();
        Integer days = null;
        if (parts.length == 5) {
            if (!parts[4].matches("[0-5]")) throw invalid();
            days = Integer.valueOf(parts[4]);
        }
        String city = cityName(parts[0]);
        var policies = new ArrayList<>(locationPolicies);
        policies.removeIf(policy -> policy.city().equalsIgnoreCase(city));
        policies.add(new LocationPolicy(city, booleanValue(parts[1]), booleanValue(parts[2]), booleanValue(parts[3]), days));
        return policies;
    }

    private static boolean booleanValue(String value) {
        if ("true".equalsIgnoreCase(value)) return true;
        if ("false".equalsIgnoreCase(value)) return false;
        throw invalid();
    }
}
