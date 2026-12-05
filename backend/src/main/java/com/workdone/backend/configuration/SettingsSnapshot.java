package com.workdone.backend.configuration;

import com.fasterxml.jackson.annotation.JsonInclude;
import static com.workdone.backend.configuration.Preferences.*;

public record SettingsSnapshot(int schemaVersion, LegacySettings legacy, Preferences globalPreferences, Criteria globalCriteria,
                               @JsonInclude(JsonInclude.Include.NON_NULL) MatchingMode matchingMode) {
    public enum MatchingMode { LEGACY, STRUCTURED_V1 }

    public SettingsSnapshot(int schemaVersion, LegacySettings legacy, Preferences globalPreferences, Criteria globalCriteria) {
        this(schemaVersion, legacy, globalPreferences, globalCriteria, null);
    }

    public SettingsSnapshot {
        if (schemaVersion != 1 || legacy == null || globalPreferences == null) throw invalid();
        globalCriteria = or(globalCriteria, new Criteria(null, null, null, null));
    }

    public SettingsSnapshot withLegacy(LegacySettings replacement) {
        return new SettingsSnapshot(schemaVersion, replacement, globalPreferences, globalCriteria, matchingMode);
    }

    public MatchingMode effectiveMatchingMode() {
        return matchingMode == null ? MatchingMode.LEGACY : matchingMode;
    }
}
