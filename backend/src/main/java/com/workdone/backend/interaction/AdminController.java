package com.workdone.backend.interaction;

import com.workdone.backend.profile.service.CandidateProfileService;
import com.workdone.backend.common.util.ProviderErrorType;
import com.workdone.backend.common.util.ProviderErrorMetrics;
import com.workdone.backend.joboffer.notification.DiscordNotifier;
import com.workdone.backend.joboffer.orchestration.OfferIngestionOrchestrator;
import com.workdone.backend.joboffer.orchestration.IngestionMetrics;
import org.springframework.http.ResponseEntity;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Mój tajny panel administracyjny przez REST.
 * Pozwala mi "kopnąć" bota, żeby zaczął szukać ofert albo przeładował moje CV bez czekania na crona.
 */
@Slf4j
@RestController
@RequestMapping("/api/admin/test")
@RequiredArgsConstructor
public class AdminController {

    private final OfferIngestionOrchestrator orchestrator;
    private final CandidateProfileService profileService;
    private final DiscordNotifier discordNotifier;
    private final ProviderErrorMetrics providerErrorMetrics;

    @PostMapping("/run-ingestion")
    public String runIngestion() {
        log.info("🛠 Odpalam pobieranie ofert ręcznie z API.");
        Thread.ofVirtual().start(orchestrator::runManualIngestion);
        return "🚀 Maszyna ruszyła! Zaglądaj w logi.";
    }

    @PostMapping("/refresh-profile")
    public ResponseEntity<CandidateProfileService.ScanStatus> refreshProfile() {
        try {
            return ResponseEntity.accepted().header("Cache-Control", "no-store").body(profileService.initiateScan());
        } catch (com.workdone.backend.profile.storage.CandidateConflict e) {
            return ResponseEntity.status(409).header("Cache-Control", "no-store").build();
        }
    }

    @PostMapping("/show-panel")
    public String showPanel() {
        log.info("🎮 Wysyłam Master Control Panel na Discorda.");
        return discordNotifier.sendControlPanel()
                ? "✅ Panel wysłany na Discorda."
                : "Panel nie został wysłany. Sprawdź konfigurację Discorda.";
    }

    @GetMapping("/ingestion-metrics")
    public ResponseEntity<IngestionMetrics.Report> ingestionMetrics() {
        var report = orchestrator.lastReport();
        return report == null ? ResponseEntity.noContent().build() : ResponseEntity.ok(report);
    }

    @GetMapping("/provider-metrics")
    public Map<String, Map<ProviderErrorType, Long>> providerMetrics() {
        return providerErrorMetrics.snapshot();
    }
}