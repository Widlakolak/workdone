package com.workdone.backend.joboffer.analysis;

import com.workdone.backend.common.config.WorkDoneProperties;
import com.workdone.backend.common.model.LocationPolicy;
import com.workdone.backend.configuration.ConfigurationException;
import com.workdone.backend.configuration.ConfigurationStore;
import com.workdone.backend.configuration.LegacySettings;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class DynamicConfigService {
    private final WorkDoneProperties properties;
    private final ConfigurationStore store;
    private final ThreadLocal<LegacySettings> ingestionSettings = new ThreadLocal<>();

    public DynamicConfigService(WorkDoneProperties properties, ConfigurationStore store) {
        this.properties = properties;
        this.store = store;
    }

    @PostConstruct
    public void init() {
        try {
            store.bootstrap(() -> LegacySettings.from(properties));
        } catch (RuntimeException e) {
            throw new IllegalStateException("Cannot initialize persisted runtime configuration (" + e.getClass().getSimpleName() + ")");
        }
    }

    public LegacySettings snapshot() {
        var pinned = ingestionSettings.get();
        return pinned != null ? pinned : active().revision().configuration().settings().legacy();
    }

    public ConfigurationStore.Active active() {
        return store.active();
    }

    public SettingsScope pinLegacySettings() {
        return pinLegacySettings(snapshot());
    }

    public SettingsScope pinLegacySettings(LegacySettings selected) {
        var previous = ingestionSettings.get();
        ingestionSettings.set(selected);
        return () -> {
            if (previous == null) ingestionSettings.remove();
            else ingestionSettings.set(previous);
        };
    }

    @FunctionalInterface
    public interface SettingsScope extends AutoCloseable {
        @Override void close();
    }

    public ScoreThresholds getThresholds() { return snapshot().thresholds(); }
    public List<String> getMustHaveKeywords() { return snapshot().mustHaveKeywords(); }
    public List<LocationPolicy> getLocationPolicies() { return snapshot().locationPolicies(); }
    public boolean isAllowRemoteSearch() { return snapshot().allowRemoteSearch(); }
    public boolean isBestOfferFallbackEnabled() { return snapshot().bestOfferFallbackEnabled(); }

    public record UpdateResult(boolean accepted, String message) {}

    public UpdateResult updateConfig(String key, String value) {
        return updateConfig(key, value, null);
    }

    public UpdateResult updateConfig(String key, String value, Long expectedActivationVersion) {
        if (expectedActivationVersion != null && expectedActivationVersion < 1)
            return new UpdateResult(false, "Nieprawidłowa wersja aktywacji.");
        try {
            var saved = store.updateLegacy(current -> current.patch(key, value), expectedActivationVersion);
            return new UpdateResult(true, "Zapisano rewizję konfiguracji %d.".formatted(saved.revision().revision()));
        } catch (ConfigurationException e) {
            if (e.reason() != ConfigurationException.Reason.INVALID) throw e;
            return new UpdateResult(false, e.getMessage());
        }
    }

    public String getCurrentStatus() {
        var active = active();
        var legacy = active.revision().configuration().settings().legacy();
        var thresholds = legacy.thresholds();
        return "Konfiguracja %d. Progi lokalny / instant / digest / tracking: %s / %s / %s / %s pkt. Polityki lokalizacji: %d."
                .formatted(active.revision().revision(), thresholds.semantic(), thresholds.instant(), thresholds.digest(),
                        thresholds.archive(), legacy.locationPolicies().size());
    }
}
