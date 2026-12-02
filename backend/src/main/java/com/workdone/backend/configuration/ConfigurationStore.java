package com.workdone.backend.configuration;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

import static com.workdone.backend.configuration.Preferences.invalid;

public interface ConfigurationStore {
    void bootstrap(Supplier<LegacySettings> defaults);
    Active active();
    Active updateLegacy(UnaryOperator<LegacySettings> patch, Long expectedActivationVersion);
    Revision create(Draft draft);
    Active activate(int revision, long expectedActivationVersion);
    Revision revision(int revision);
    List<RevisionSummary> history(int limit, int before);
    List<SearchProfile.Revision> profiles();
    SearchProfile.Revision profile(SearchProfile.Key key, int revision);
    SearchProfile.Revision createProfile(SearchProfile.Key key, SearchProfile.NewRevision draft);

    record Draft(SettingsSnapshot settings, Map<SearchProfile.Key, Integer> profiles) {
        public Draft {
            if (settings == null || profiles == null || profiles.size() != SearchProfile.Key.values().length
                    || profiles.entrySet().stream().anyMatch(entry -> entry.getKey() == null
                        || entry.getValue() == null || entry.getValue() < 1)) throw invalid();
            profiles = Map.copyOf(profiles);
        }
    }

    record Revision(int revision, Instant createdAt, Draft configuration) {}
    record RevisionSummary(int revision, Instant createdAt) {}
    record Active(long activationVersion, Revision revision) {}

    record Activation(long expectedActivationVersion) {
        public Activation {
            if (expectedActivationVersion < 1) throw invalid();
        }
    }
}
