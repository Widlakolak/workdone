package com.workdone.backend.interaction.discord;

import com.workdone.backend.profile.service.CandidateProfileService;
import com.workdone.backend.joboffer.analysis.DynamicConfigService;
import com.workdone.backend.common.model.OfferStatus;
import com.workdone.backend.joboffer.notification.DiscordNotifier;
import com.workdone.backend.joboffer.orchestration.OfferIngestionOrchestrator;
import com.workdone.backend.joboffer.storage.OfferStore;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Locale;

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
    private final DiscordNotifier discordNotifier;

    boolean requiresBackground(String action) {
        return switch (action) {
            case "config|pending", "config|refresh_cv", "config|run_ingestion" -> true;
            default -> false;
        };
    }

    boolean handleBackgroundAction(String action) {
        switch (action) {
            case "config|pending" -> store.findByStatus(OfferStatus.ANALYZED)
                    .forEach(discordNotifier::sendInstant);
            case "config|refresh_cv" -> {
                return profileService.refreshProfile();
            }
            case "config|run_ingestion" -> orchestrator.runIngestion();
            default -> throw new IllegalArgumentException("Unknown background action");
        }
        return true;
    }

    public String handleCustomId(String customId) {
        if (customId.startsWith("config|")) {
            String[] parts = customId.split("\\|");

            if (parts.length == 2) {
                switch (parts[1]) {
                    case "status" -> { return dynamicConfig.getCurrentStatus(); }
                    case "help" -> { return getHelpMessage(); }
                    case "use_cv_skills" -> {
                        var keywords = profileService.getSuggestedKeywords();
                        if (keywords == null || keywords.isEmpty()) {
                            return "❌ Brak słów kluczowych z CV. Ekstrakcja z CV jest wyłączona.";
                        }
                        var skills = String.join(",", keywords);
                        dynamicConfig.updateConfig("musthave", skills);
                        return "✅ Aktywowano słowa kluczowe z CV jako Must-Have: " + skills;
                    }
                }
            }
            
            if (parts.length == 3) {
                return dynamicConfig.updateConfig(parts[1], parts[2]).message();
            }
        }

        ParsedAction action = parse(customId);
        if (action == null) return "❌ Coś nie tak z tą akcją (błąd parsowania).";

        OfferStatus newStatus = switch (action.action()) {
            case "applied" -> OfferStatus.APPLIED;
            case "reject" -> OfferStatus.REJECTED;
            default -> null;
        };

        if (newStatus == null) return "❌ Nie wiem, co mam zrobić z tą ofertą.";

        boolean updated = store.updateStatusBySourceUrl(action.sourceUrl(), newStatus);
        return updated ? "✅ Zapisałem wybór: " + action.action() + "." : "❌ Nie znalazłem tej oferty w bazie (może stara?).";
    }

    private String getHelpMessage() {
        return """
                💡 **Dostępne polecenia (przez API/Interakcje):**
                
                🛠 **Panel Sterowania:**
                - `status` - aktualne filtry i miasta
                - `pending` - wyślij oferty czekające na decyzję
                - `refresh_cv` - lokalne odświeżenie profilu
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

    private record ParsedAction(String action, String sourceUrl) {}
}
