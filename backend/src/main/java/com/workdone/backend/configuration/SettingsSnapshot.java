package com.workdone.backend.configuration;

import static com.workdone.backend.configuration.Preferences.*;

public record SettingsSnapshot(int schemaVersion, LegacySettings legacy, Preferences globalPreferences, Criteria globalCriteria) {
    public SettingsSnapshot {
        if (schemaVersion != 1 || legacy == null || globalPreferences == null) throw invalid();
        globalCriteria = or(globalCriteria, new Criteria(null, null, null, null));
    }

    public SettingsSnapshot withLegacy(LegacySettings replacement) {
        return new SettingsSnapshot(schemaVersion, replacement, globalPreferences, globalCriteria);
    }
}
