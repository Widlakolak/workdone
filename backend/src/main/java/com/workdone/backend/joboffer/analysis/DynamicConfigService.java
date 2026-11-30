package com.workdone.backend.joboffer.analysis;

import com.workdone.backend.common.config.WorkDoneProperties;
import com.workdone.backend.common.model.LocationPolicy;
import jakarta.annotation.PostConstruct;
import lombok.Getter;
import lombok.AccessLevel;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

@Slf4j
@Service
@Getter
@Setter
public class DynamicConfigService {

    private final WorkDoneProperties properties;

    @Setter(AccessLevel.NONE)
    private volatile ScoreThresholds thresholds;
    private List<String> mustHaveKeywords;
    private List<LocationPolicy> locationPolicies = new ArrayList<>();
    private boolean allowRemoteSearch;
    private boolean bestOfferFallbackEnabled;
    private String preferredSeniority;

    public DynamicConfigService(WorkDoneProperties properties) {
        this.properties = properties;
    }

    @PostConstruct
    public void init() {
        var matching = properties.matching();
        this.thresholds = matching == null ? ScoreThresholds.DEFAULTS : new ScoreThresholds(
                matching.semanticThreshold(), matching.instantThreshold(), matching.digestThreshold(),
                matching.archiveThreshold());
        this.mustHaveKeywords = matching != null && matching.mustHaveKeywords() != null
                ? List.copyOf(matching.mustHaveKeywords()) : List.of();
        this.preferredSeniority = "junior";
        this.allowRemoteSearch = properties.search() == null || properties.search().allowRemote();
        this.bestOfferFallbackEnabled = true;

        // Domyślna lokalizacja z propertiesów jako pierwsza polityka (akceptujemy wszystko)
        String defaultLoc = properties.search() != null ? properties.search().defaultLocation() : "Poland";
        this.locationPolicies.add(new LocationPolicy(defaultLoc, true, true, true, 5));

        log.info("⚙️ Konfiguracja dynamiczna zainicjalizowana: Semantic={}%, Policies={}, Remote={}, Seniority={}", 
                thresholds.semantic(), locationPolicies.size(), allowRemoteSearch, preferredSeniority);
    }

    public record UpdateResult(boolean accepted, String message) {}

    public synchronized UpdateResult updateConfig(String param, String value) {
        String key = param.toLowerCase(Locale.ROOT);
        if (List.of("semantic", "instant", "digest", "archive").contains(key)) {
            return updateThreshold(key, value);
        }
        try {
            switch (key) {
                case "musthave":
                    this.mustHaveKeywords = List.of(value.split(",")).stream()
                            .map(String::trim)
                            .filter(keyword -> !keyword.isBlank())
                            .toList();
                    break;
                case "location": parseAndAddLocation(value); break;
                case "remote": this.allowRemoteSearch = Boolean.parseBoolean(value); break;
                case "best_offer_fallback": this.bestOfferFallbackEnabled = Boolean.parseBoolean(value); break;
                case "seniority": this.preferredSeniority = value; break;
                case "clear_locations": this.locationPolicies.clear(); break;
                default: return new UpdateResult(false, "❌ Nieznany parametr.");
            }
            log.info("🔄 Parametr {} zaktualizowany dynamicznie.", param);
            return new UpdateResult(true, "✅ Parametr " + key + " zaktualizowany.");
        } catch (Exception e) {
            log.warn("Invalid runtime configuration update ({})", e.getClass().getSimpleName());
            return new UpdateResult(false, "❌ Nieprawidłowa wartość konfiguracji.");
        }
    }

    private UpdateResult updateThreshold(String key, String value) {
        ScoreThresholds current = thresholds;
        try {
            double score = Double.parseDouble(value);
            thresholds = switch (key) {
                case "semantic" -> new ScoreThresholds(score, current.instant(), current.digest(), current.archive());
                case "instant" -> new ScoreThresholds(current.semantic(), score, current.digest(), current.archive());
                case "digest" -> new ScoreThresholds(current.semantic(), current.instant(), score, current.archive());
                case "archive" -> new ScoreThresholds(current.semantic(), current.instant(), current.digest(), score);
                default -> throw new IllegalArgumentException();
            };
            return new UpdateResult(true, "✅ Próg " + key + " zaktualizowany.");
        } catch (IllegalArgumentException e) {
            return new UpdateResult(false, ScoreThresholds.VALIDATION_MESSAGE);
        }
    }

    private void parseAndAddLocation(String value) {
        // Format: city:remote:hybrid:onsite:days (np. Lodz:true:true:true:2)
        String[] parts = value.split(":");
        if (parts.length >= 4) {
            String city = parts[0];
            boolean r = Boolean.parseBoolean(parts[1]);
            boolean h = Boolean.parseBoolean(parts[2]);
            boolean o = Boolean.parseBoolean(parts[3]);
            Integer days = parts.length > 4 ? Integer.parseInt(parts[4]) : null;
            
            // Usuwamy starą politykę dla tego miasta, jeśli istnieje
            locationPolicies.removeIf(p -> p.city().equalsIgnoreCase(city));
            locationPolicies.add(new LocationPolicy(city, r, h, o, days));
        }
    }

    public String getCurrentStatus() {
        ScoreThresholds current = thresholds;
        String policies = locationPolicies.stream()
                .map(p -> "- %s (R:%s, H:%s, O:%s, MaxDays:%s)".formatted(p.city(), p.allowRemote(), p.allowHybrid(), p.allowOnsite(), p.maxDaysInOffice()))
                .collect(Collectors.joining("\n"));

        return """
                ⚙️ **Aktualna Konfiguracja:**
                - Dopasowanie lokalne: %s pkt
                - Instant / Digest / Tracking: %s / %s / %s pkt
                - Must-Have Keywords: %s
                - Allow Remote Search: %s
                - Best Offer Fallback: %s
                - Preferred Seniority: %s
                - Location Policies:
                %s
                """.formatted(
                current.semantic(), current.instant(), current.digest(), current.archive(),
                mustHaveKeywords,
                allowRemoteSearch,
                bestOfferFallbackEnabled,
                preferredSeniority,
                policies
        );
    }
}