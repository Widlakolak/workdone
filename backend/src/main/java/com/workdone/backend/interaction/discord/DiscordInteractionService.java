package com.workdone.backend.interaction.discord;

import com.workdone.backend.profile.service.CandidateProfileService;
import com.workdone.backend.joboffer.analysis.DynamicConfigService;
import com.workdone.backend.joboffer.storage.OfferStore.Decision;
import com.workdone.backend.joboffer.notification.OfferNotifications;
import com.workdone.backend.joboffer.orchestration.OfferIngestionOrchestrator;
import com.workdone.backend.joboffer.storage.OfferStore;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Locale;
import java.util.UUID;

/**
 * Serwis obsługujący to, co kliknę w Discordzie. 
 * Jak kliknę "Aplikowano", "Odrzuć" albo przycisk w panelu sterowania - tutaj trafia logika.
 */
@Service
@RequiredArgsConstructor
public class DiscordInteractionService {

    private final OfferStore store;
    private final DynamicConfigService dynamicConfig;
    private final CandidateProfileService profileService;
    private final OfferIngestionOrchestrator orchestrator;
    private final OfferNotifications notifications;

    boolean requiresBackground(String action) {
        return switch (action) {
            case "config|pending", "config|refresh_cv", "config|run_ingestion" -> true;
            default -> false;
        };
    }

    boolean handleBackgroundAction(String action) {
        switch (action) {
            case "config|pending" -> {
                if (!profileService.hasApprovedProfile()) return false;
                notifications.pending();
            }
            case "config|refresh_cv" -> {
                return profileService.refreshProfile();
            }
            case "config|run_ingestion" -> orchestrator.runManualIngestion();
            default -> throw new IllegalArgumentException("Unknown background action");
        }
        return true;
    }

    public String handleCustomId(String customId) {
        if (customId.startsWith("config|")) {
            String[] parts = customId.split("\\|", -1);

            if (parts.length == 2) {
                switch (parts[1]) {
                    case "status" -> { return dynamicConfig.getCurrentStatus(); }
                    case "help" -> { return getHelpMessage(); }
                    case "clear_locations" -> { return dynamicConfig.updateConfig("clear_locations", "").message(); }
                    case "profile_status" -> { return profileService.privateStatus(); }
                    case "use_cv_skills" -> { return "Słowa kluczowe dostawców zmienia się w konfiguracji wyszukiwania."; }
                }
            }
            
            if (parts.length == 3) {
                return dynamicConfig.updateConfig(parts[1], parts[2]).message();
            }
        }

        ParsedAction action = parse(customId);
        if (action == null) return "❌ Coś nie tak z tą akcją (błąd parsowania).";

        Decision decision = switch (action.action()) {
            case "applied" -> Decision.APPLIED;
            case "reject" -> Decision.REJECTED;
            default -> null;
        };

        if (decision == null) return "❌ Nie wiem, co mam zrobić z tą ofertą.";

        boolean updated = decide(action.target(), decision);
        return updated ? "✅ Zapisałem wybór: " + action.action() + "." : "❌ Nie znalazłem tej oferty w bazie (może stara?).";
    }

    private boolean decide(String target, Decision decision) {
        if (target.isBlank()) return false;
        if (!target.startsWith("id:")) return store.decide(target, decision);
        UUID id;
        try {
            id = UUID.fromString(target.substring(3));
        } catch (IllegalArgumentException error) {
            return false;
        }
        return store.decideById(id, decision);
    }

    private String getHelpMessage() {
        return """
                💡 **Dostępne polecenia (przez API/Interakcje):**
                
                🛠 **Panel Sterowania:**
                - `status` - aktualne filtry i miasta
                - `pending` - wyślij oferty czekające na decyzję
                - `refresh_cv` - skan dokumentów do przeglądu
                - `profile_status` - stan skanu i zatwierdzenia
                - `run_ingestion` - natychmiastowe szukanie ofert
                
                ⚙️ **Konfiguracja (Parametry):**
                - `semantic|80` - próg dopasowania lokalnego (0–100)
                - `seniority|level` - junior/mid/senior
                - `best_offer_fallback|true/false` - wyślij najlepszą ofertę po skanie, gdy brak INSTANT
                - `location|city:R:H:O:days` - dodaj miasto
                - `clear_locations` - usuń wszystkie miasta
                """;
    }

    private ParsedAction parse(String customId) {
        String[] parts = customId.split("\\|", 2);
        return parts.length == 2 ? new ParsedAction(parts[0].toLowerCase(Locale.ROOT), parts[1]) : null;
    }

    private record ParsedAction(String action, String target) {}
}
