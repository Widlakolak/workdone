package com.workdone.backend.interaction.discord;

import com.workdone.backend.interaction.OperationalReporting;
import com.workdone.backend.joboffer.orchestration.OfferIngestionOrchestrator;
import com.workdone.backend.profile.service.CandidateProfileService;
import com.workdone.backend.joboffer.analysis.DynamicConfigService;
import com.workdone.backend.joboffer.ingestion.email.GmailImportScheduler;
import com.workdone.backend.joboffer.notification.OfferNotifications;
import org.junit.jupiter.api.Test;
import com.workdone.backend.common.config.WorkDoneProperties;
import com.workdone.backend.configuration.InMemoryConfigurationStore;
import org.mockito.Mockito;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class DiscordInteractionServiceTest {

    @Test
    void discordUsesTheSameThresholdValidationAsRest() {
        var config = new DynamicConfigService(new WorkDoneProperties(null, null, null, null, null, null), new InMemoryConfigurationStore());
        config.init();
        var service = new DiscordInteractionService(config,
                Mockito.mock(CandidateProfileService.class), Mockito.mock(OfferIngestionOrchestrator.class),
                Mockito.mock(OfferNotifications.class), Mockito.mock(OperationalReporting.class), Optional.empty());

        assertThat(service.handleCustomId("config|instant|0.8")).contains("0–100");
        assertThat(service.handleCustomId("config|digest|100")).contains("instant > digest");
        assertThat(config.getThresholds().digest()).isEqualTo(60);
        assertThat(config.getThresholds().instant()).isEqualTo(90);
        service.handleCustomId("config|semantic|0");
        service.handleCustomId("config|instant|100");
        assertThat(config.getThresholds().semantic()).isZero();
        assertThat(config.getThresholds().instant()).isEqualTo(100);
    }

    @Test
    void shouldNotOverrideMustHaveWhenCvKeywordsAreEmpty() {
        DynamicConfigService dynamicConfig = Mockito.mock(DynamicConfigService.class);
        CandidateProfileService profileService = Mockito.mock(CandidateProfileService.class);
        OfferIngestionOrchestrator orchestrator = Mockito.mock(OfferIngestionOrchestrator.class);
        OfferNotifications discordNotifier = Mockito.mock(OfferNotifications.class);

        DiscordInteractionService service = new DiscordInteractionService(dynamicConfig, profileService, orchestrator, discordNotifier,
                Mockito.mock(OperationalReporting.class), Optional.empty());
        String result = service.handleCustomId("config|use_cv_skills");

        assertThat(result).contains("Słowa kluczowe dostawców zmienia się w konfiguracji wyszukiwania");
        Mockito.verify(dynamicConfig, Mockito.never()).updateConfig(Mockito.anyString(), Mockito.anyString());
    }

    @Test
    void shouldReturnErrorWhenCvRefreshFails() {
        DynamicConfigService dynamicConfig = Mockito.mock(DynamicConfigService.class);
        CandidateProfileService profileService = Mockito.mock(CandidateProfileService.class);
        OfferIngestionOrchestrator orchestrator = Mockito.mock(OfferIngestionOrchestrator.class);
        OfferNotifications discordNotifier = Mockito.mock(OfferNotifications.class);
        Mockito.when(profileService.refreshProfile()).thenReturn(false);

        DiscordInteractionService service = new DiscordInteractionService(dynamicConfig, profileService, orchestrator, discordNotifier,
                Mockito.mock(OperationalReporting.class), Optional.empty());
        assertThat(service.requiresBackground("config|refresh_cv")).isTrue();
        assertThat(service.handleBackgroundAction("config|refresh_cv")).isFalse();
    }

    @ParameterizedTest
    @CsvSource({
            ",Import Gmail jest wyłączony.",
            "ACCEPTED,Zlecenie importu Gmail przyjęte.",
            "RUNNING,Import Gmail już trwa.",
            "RETRY_LATER,Import Gmail wstrzymany po HTTP 429. Spróbuj ponownie później."
    })
    void searchReportsGmailAndStillRunsOfferCycle(GmailImportScheduler.Submission result, String status) {
        var scheduler = Mockito.mock(GmailImportScheduler.class);
        var orchestrator = Mockito.mock(OfferIngestionOrchestrator.class);
        if (result != null) Mockito.when(scheduler.submit()).thenReturn(result);
        var service = new DiscordInteractionService(Mockito.mock(DynamicConfigService.class),
                Mockito.mock(CandidateProfileService.class), orchestrator, Mockito.mock(OfferNotifications.class),
                Mockito.mock(OperationalReporting.class), result == null ? Optional.empty() : Optional.of(scheduler));

        assertThat(service.requiresBackground(DiscordInteractionService.SEARCH_ACTION)).isTrue();
        assertThat(service.acknowledgeSearch()).isEqualTo("Przyjęto zlecenie cyklu ofert.\n" + status);
        Mockito.verifyNoInteractions(orchestrator);
        assertThat(service.handleBackgroundAction(DiscordInteractionService.SEARCH_ACTION)).isTrue();
        Mockito.verify(orchestrator).runManualIngestion();
    }
}
