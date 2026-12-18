package com.workdone.backend.interaction.discord;

import com.workdone.backend.interaction.OperationalReporting;
import com.workdone.backend.profile.service.CandidateProfileService;
import com.workdone.backend.joboffer.analysis.DynamicConfigService;
import com.workdone.backend.joboffer.ingestion.email.GmailImportScheduler;
import com.workdone.backend.joboffer.notification.OfferNotifications;
import com.workdone.backend.joboffer.orchestration.OfferIngestionOrchestrator;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Optional;

/**
 * Serwis obsługujący to, co kliknę w Discordzie. 
 * Jak kliknę "Aplikowano", "Odrzuć" albo przycisk w panelu sterowania - tutaj trafia logika.
 */
@Service
@RequiredArgsConstructor
public class DiscordInteractionService {

    static final String STATUS_ACTION = "config|status";
    static final String SEARCH_ACTION = "config|run_ingestion";

    private final DynamicConfigService dynamicConfig;
    private final CandidateProfileService profileService;
    private final OfferIngestionOrchestrator orchestrator;
    private final OfferNotifications notifications;
    private final OperationalReporting reporting;
    private final Optional<GmailImportScheduler> gmail;

    boolean requiresBackground(String action) {
        return switch (action) {
            case "config|pending", "config|refresh_cv", SEARCH_ACTION -> true;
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
            case SEARCH_ACTION -> orchestrator.runManualIngestion();
            default -> throw new IllegalArgumentException("Unknown background action");
        }
        return true;
    }

    String acknowledgeSearch() {
        String gmailStatus = gmail.map(scheduler -> switch (scheduler.submit()) {
            case ACCEPTED -> "Zlecenie importu Gmail przyjęte.";
            case RUNNING -> "Import Gmail już trwa.";
            case RETRY_LATER -> "Import Gmail wstrzymany po HTTP 429. Spróbuj ponownie później.";
            case UNAVAILABLE -> "Import Gmail chwilowo niedostępny.";
        }).orElse("Import Gmail jest wyłączony.");
        return "Przyjęto zlecenie cyklu ofert.\n" + gmailStatus;
    }

    public String handleCustomId(String customId) {
        if (customId.startsWith("config|")) {
            String[] parts = customId.split("\\|", -1);

            if (parts.length == 2) {
                switch (parts[1]) {
                    case "status" -> { return DiscordStatus.render(reporting.snapshot(), dynamicConfig.getCurrentStatus()); }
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

        return "Nieznana akcja Discorda.";
    }

    private String getHelpMessage() {
        return """
                💡 **Dostępne polecenia (przez API/Interakcje):**
                
                🛠 **Panel Sterowania:**
                - `status` - ostatni skan, dostawcy, digest, outbox i AI
                - `pending` - dodaj rekomendacje dostawców do kolejki powiadomień
                - `Importuj ofertę` - wklej adres i treść ogłoszenia
                - `Ręczne do decyzji` - otwórz zapisane oferty ręczne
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

}
