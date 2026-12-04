package com.workdone.backend;

import com.workdone.backend.joboffer.analysis.OfferScoringService;
import com.workdone.backend.joboffer.ingestion.JobProvider;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class BackendApplicationTests {

    @Autowired private ApplicationContext context;
    @Autowired private MockMvc mvc;
    @Autowired private com.workdone.backend.profile.service.CandidateProfileService candidate;

    @Test
    void safeProfileLoadsWithoutExternalIntegrationsOrBackgroundJobs() {
        assertThat(context.getBeansOfType(JobProvider.class)).isEmpty();
        assertThat(context.getBeansOfType(OfferScoringService.class)).isEmpty();
        assertThat(context.getBeansOfType(ScheduledTaskHolder.class)).isEmpty();
        assertThat(candidate.scanStatus().state().name()).isEqualTo("IDLE");
    }

    @Test
    void missingOwnerSecretAndDiscordKeyRejectRequests() throws Exception {
        mvc.perform(get("/api/admin/config/status")
                        .header("X-WorkDone-Owner-Token", "A".repeat(32)))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/discord/interactions").content("{\"type\":1}"))
                .andExpect(status().isUnauthorized());
    }
}
