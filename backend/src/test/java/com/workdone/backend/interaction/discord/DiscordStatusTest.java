package com.workdone.backend.interaction.discord;

import com.workdone.backend.ai.model.OfferAiDiagnostics;
import com.workdone.backend.ai.model.OfferAiDiagnostics.AiStatus;
import com.workdone.backend.ai.model.OfferAiDiagnostics.Budgets;
import com.workdone.backend.ai.model.OfferAiDiagnostics.Cache;
import com.workdone.backend.ai.model.OfferAiDiagnostics.Overview;
import com.workdone.backend.ai.model.OfferAiDiagnostics.PersistentCache;
import com.workdone.backend.common.util.OfferContentBuilder;
import com.workdone.backend.common.util.ProviderErrorMetrics;
import com.workdone.backend.common.util.ProviderRunMetrics;
import com.workdone.backend.configuration.SearchProfile.Key;
import com.workdone.backend.interaction.OperationalReporting;
import com.workdone.backend.joboffer.analysis.DynamicConfigService;
import com.workdone.backend.joboffer.notification.NotificationReporting;
import com.workdone.backend.joboffer.notification.NotificationReporting.ProfileDigest;
import com.workdone.backend.joboffer.notification.NotificationReporting.State;
import com.workdone.backend.joboffer.notification.OfferNotifications;
import com.workdone.backend.joboffer.orchestration.IngestionMetrics;
import com.workdone.backend.joboffer.orchestration.OfferIngestionOrchestrator;
import com.workdone.backend.profile.service.CandidateProfileService;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import static com.workdone.backend.common.util.ProviderRunMetrics.Counter.RETURNED_OFFERS;
import static com.workdone.backend.configuration.SettingsSnapshot.MatchingMode.STRUCTURED_V1;
import static com.workdone.backend.joboffer.analysis.AiExecutionPolicy.ScanType.AUTOMATIC;
import static com.workdone.backend.joboffer.analysis.MatchingBand.DIGEST;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class DiscordStatusTest {
    private static final Instant TIME = Instant.parse("2026-03-30T07:00:00Z");
    private static final Overview AI = new Overview(new AiStatus(false, 0, true, List.of(), "UNVERIFIED", List.of()),
            new Budgets(TIME, "UNKNOWN", List.of()), new Cache(Map.of(), new PersistentCache(2, 0, 0, 4, 0)));

    @Test
    void statusUsesReadOperationsAndDistinguishesUnavailableFromZero() {
        var config = mock(DynamicConfigService.class);
        when(config.getCurrentStatus()).thenReturn("Konfiguracja 1.");
        var candidate = mock(CandidateProfileService.class);
        var ingestion = mock(OfferIngestionOrchestrator.class);
        var notifications = mock(OfferNotifications.class);
        var outbox = mock(NotificationReporting.class);
        var ai = mock(OfferAiDiagnostics.class);
        when(outbox.snapshot()).thenReturn(outbox(List.of()));
        when(ai.overview()).thenReturn(AI);
        var reporting = new OperationalReporting(ingestion, new ProviderErrorMetrics(), outbox, ai);
        var service = new DiscordInteractionService(config, candidate, ingestion, notifications, reporting,
                java.util.Optional.empty());

        assertThat(service.requiresBackground(DiscordInteractionService.STATUS_ACTION)).isFalse();
        assertThat(service.handleCustomId(DiscordInteractionService.STATUS_ACTION))
                .contains("Brak danych od startu procesu", "Globalny brak danych", "RETRY_WAIT 0",
                        "UNKNOWN 3", "DEAD_LETTER 0", "6 wiadomości / 8 ofert", "blokady 4", "Cooldown nieaktywny");
        verify(ingestion).lastReport();
        verify(ingestion).lastGlobalDigest();
        verifyNoMoreInteractions(ingestion);
        verify(config).getCurrentStatus();
        verifyNoMoreInteractions(config);
        verifyNoInteractions(candidate, notifications);
        verify(outbox).snapshot();
        verify(ai).overview();
    }

    @Test
    void longReportKeepsWholeRowsAndCoreSectionsWithinTheDiscordLimit() {
        var scan = mock(IngestionMetrics.Report.class);
        var assessments = mock(IngestionMetrics.StructuredReport.class);
        when(scan.assessments()).thenReturn(assessments);
        when(scan.matchingMode()).thenReturn(STRUCTURED_V1);
        when(scan.scanType()).thenReturn(AUTOMATIC);
        when(scan.finishedAt()).thenReturn(TIME);
        when(scan.storedBands()).thenReturn(Map.of(DIGEST, 2));
        when(assessments.evaluatedOffers()).thenReturn(2);
        when(assessments.profiles()).thenReturn(Map.of(Key.JAVA_BACKEND,
                new IngestionMetrics.ProfileReport(2, Map.of(), Map.of(DIGEST, 2))));
        var providers = new ProviderRunMetrics();
        for (int i = 0; i < 80; i++) providers.row("provider-" + i + "-name-" + "x".repeat(90), null).add(RETURNED_OFFERS, 7);
        when(scan.providers()).thenReturn(providers.snapshot());
        var cycles = Arrays.stream(Key.values())
                .map(key -> new ProfileDigest(key, LocalDate.of(2026, 3, 30), TIME, 1, 1, 0, null)).toList();
        var report = new OperationalReporting.Report(scan, null, Map.of(), outbox(cycles), AI);

        var text = DiscordStatus.render(report, "Konfiguracja 1.");

        assertThat(text.length()).isLessThanOrEqualTo(OfferContentBuilder.MESSAGE_LIMIT);
        assertThat(text).contains("nieukończony", "DIGEST 2", "Dostawcy ostatniego skanu", "7 / 0 / 0 / 0",
                "JAVA_BACKEND · 2 / 0 / 0 / 0 / 2", "Ostatnie zapisane cykle według profilu",
                "2026-03-30 07:00 UTC", "0 wiad.").endsWith("Szczegóły w `GET /api/admin/test/status`.");
        assertThat(text).doesNotContain("x".repeat(36));
    }

    private static NotificationReporting.Report outbox(List<ProfileDigest> cycles) {
        var counts = new EnumMap<State, Long>(State.class);
        for (var state : State.values()) counts.put(state, 0L);
        counts.put(State.UNKNOWN, 3L);
        counts.put(State.SENT, 6L);
        return new NotificationReporting.Report(false, null, counts, 8, TIME, List.of(), cycles);
    }
}
