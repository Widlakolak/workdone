package com.workdone.backend.configuration;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static com.workdone.backend.configuration.Preferences.*;

public final class SearchProfile {
    private SearchProfile() {}

    public enum Key {
        JAVA_BACKEND, FULL_STACK, INTEGRATION_AUTOMATION, QA_TESTING, DATA_ANALYST, TECHNICAL_SUPPORT,
        FREELANCE_DEVELOPER, AI_TRAINING_EVALUATION, OTHER_INCOME
    }

    public record Settings(int schemaVersion, String displayName, Boolean enabled, Priority priority, List<Key> roles,
                           Criteria criteria, Preferences preferences,
                           @JsonInclude(JsonInclude.Include.NON_NULL) NotificationSettings notifications) {
        public Settings(int schemaVersion, String displayName, Boolean enabled, Priority priority, List<Key> roles,
                        Criteria criteria, Preferences preferences) {
            this(schemaVersion, displayName, enabled, priority, roles, criteria, preferences, null);
        }

        public Settings {
            if (schemaVersion != 1 || enabled == null || priority == null || roles == null || roles.isEmpty()) throw invalid();
            displayName = label(displayName, 100);
            roles = unique(roles, 9);
            criteria = or(criteria, new Criteria(null, null, null, null));
            preferences = or(preferences, EMPTY);
        }

        public Settings over(SettingsSnapshot global) {
            return new Settings(schemaVersion, displayName, enabled, priority, roles,
                    criteria.over(global.globalCriteria()), preferences.over(global.globalPreferences()), notifications);
        }
    }

    public record Revision(Key key, UUID id, Instant profileCreatedAt, int revision, Instant createdAt, Settings settings) {
        public Settings effective(SettingsSnapshot global) {
            Settings effective;
            try {
                effective = settings.over(global);
            } catch (IllegalArgumentException e) {
                throw new ConfigurationException(ConfigurationException.Reason.INVALID);
            }
            if (key == Key.OTHER_INCOME && effective.enabled() &&
                    ((empty(effective.criteria().required()) && empty(effective.criteria().preferred()))
                            || empty(effective.criteria().exclusions()))) {
                throw new ConfigurationException(ConfigurationException.Reason.INVALID);
            }
            return effective;
        }
    }

    public record NewRevision(int expectedLatestRevision, Settings settings) {
        public NewRevision {
            if (expectedLatestRevision < 1 || settings == null) throw invalid();
        }
    }

    private static boolean empty(List<?> values) { return values == null || values.isEmpty(); }
}
