package com.workdone.backend.interaction.discord;

import com.workdone.backend.joboffer.orchestration.OfferIngestionOrchestrator;
import com.workdone.backend.profile.service.CandidateProfileService;
import com.workdone.backend.joboffer.analysis.DynamicConfigService;
import com.workdone.backend.joboffer.storage.OfferStore;
import com.workdone.backend.joboffer.notification.OfferNotifications;
import com.workdone.backend.joboffer.storage.InMemoryOfferStore;
import org.junit.jupiter.api.Test;
import com.workdone.backend.common.config.WorkDoneProperties;
import com.workdone.backend.configuration.InMemoryConfigurationStore;
import org.mockito.Mockito;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class DiscordInteractionServiceTest {

    @Test
    void discordUsesTheSameThresholdValidationAsRest() {
        var config = new DynamicConfigService(new WorkDoneProperties(null, null, null, null, null, null), new InMemoryConfigurationStore());
        config.init();
        var service = new DiscordInteractionService(new InMemoryOfferStore(), config,
                Mockito.mock(CandidateProfileService.class), Mockito.mock(OfferIngestionOrchestrator.class),
                Mockito.mock(OfferNotifications.class));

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
    void shouldUpdateOfferStatusWhenCustomIdIsValid() {
        OfferStore store = Mockito.mock(OfferStore.class);
        String alias = "https://example.com/job/old";
        Mockito.when(store.decide(alias, OfferStore.Decision.APPLIED)).thenReturn(true);
        var service = new DiscordInteractionService(store, Mockito.mock(DynamicConfigService.class),
                Mockito.mock(CandidateProfileService.class), Mockito.mock(OfferIngestionOrchestrator.class),
                Mockito.mock(OfferNotifications.class));

        assertThat(service.handleCustomId("applied|" + alias)).contains("Zapisałem wybór: applied");
        Mockito.verify(store).decide(alias, OfferStore.Decision.APPLIED);
    }

    @Test
    void shouldNotOverrideMustHaveWhenCvKeywordsAreEmpty() {
        InMemoryOfferStore store = new InMemoryOfferStore();
        DynamicConfigService dynamicConfig = Mockito.mock(DynamicConfigService.class);
        CandidateProfileService profileService = Mockito.mock(CandidateProfileService.class);
        OfferIngestionOrchestrator orchestrator = Mockito.mock(OfferIngestionOrchestrator.class);
        OfferNotifications discordNotifier = Mockito.mock(OfferNotifications.class);
        Mockito.when(profileService.getSuggestedKeywords()).thenReturn(List.of());

        DiscordInteractionService service = new DiscordInteractionService(store, dynamicConfig, profileService, orchestrator, discordNotifier);
        String result = service.handleCustomId("config|use_cv_skills");

        assertThat(result).contains("❌ Brak słów kluczowych z CV");
        Mockito.verify(dynamicConfig, Mockito.never()).updateConfig(Mockito.anyString(), Mockito.anyString());
    }

    @Test
    void shouldReturnErrorWhenCvRefreshFails() {
        InMemoryOfferStore store = new InMemoryOfferStore();
        DynamicConfigService dynamicConfig = Mockito.mock(DynamicConfigService.class);
        CandidateProfileService profileService = Mockito.mock(CandidateProfileService.class);
        OfferIngestionOrchestrator orchestrator = Mockito.mock(OfferIngestionOrchestrator.class);
        OfferNotifications discordNotifier = Mockito.mock(OfferNotifications.class);
        Mockito.when(profileService.refreshProfile()).thenReturn(false);

        DiscordInteractionService service = new DiscordInteractionService(store, dynamicConfig, profileService, orchestrator, discordNotifier);
        assertThat(service.requiresBackground("config|refresh_cv")).isTrue();
        assertThat(service.handleBackgroundAction("config|refresh_cv")).isFalse();
    }
}
