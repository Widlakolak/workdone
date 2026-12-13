package com.workdone.backend.security;

import com.workdone.backend.profile.service.CandidateProfileService;
import com.workdone.backend.profile.storage.CandidateStore;
import org.springframework.http.MediaType;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.json.JsonCompareMode;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = "workdone.security.owner-token=" + OwnerAccessTest.TOKEN)
@ActiveProfiles("test")
@AutoConfigureMockMvc
class OwnerAccessTest {

    static final String TOKEN = "synthetic-owner-for-route-test-000001";
    private static final String HEADER = "X-WorkDone-Owner-Token";
    private static final String INVALID_TOKEN = "x".repeat(TOKEN.length());

    @Autowired private MockMvc mvc;
    @MockitoBean private CandidateProfileService candidate;
    @MockitoBean private CandidateStore candidateStore;

    @Test
    void protectedRoutesRejectAnonymousAndInvalidCredentials() throws Exception {
        for (String path : new String[]{"/api/admin/notifications", "/api/admin/notifications/1", "/api/admin/config/status", "/api/admin/test/provider-metrics", "/api/admin/test/ingestion-metrics",
                "/api/admin/config/active", "/api/admin/config/profiles", "/api/admin/config/revisions",
                "/v3/api-docs", "/swagger-ui/index.html", "/actuator", "/actuator/env",
                "/actuator/health/db", "/api/profile/documents", "/api/profile/active", "/api/profile/draft", "/api/profile/versions"}) {
            mvc.perform(get(path)).andExpect(status().isUnauthorized());
            mvc.perform(get(path).header(HEADER, INVALID_TOKEN)).andExpect(status().isUnauthorized());
        }
        for (String path : new String[]{"/api/admin/notifications/1/recover", "/api/admin/test/run-ingestion", "/api/admin/test/show-panel",
                "/api/admin/test/refresh-profile", "/api/admin/config/update", "/api/admin/config/revisions",
                "/api/admin/config/revisions/1/activate", "/api/admin/config/profiles/JAVA_BACKEND/revisions", "/api/profile/rebuild",
                "/api/profile/draft", "/api/profile/draft/approve", "/api/profile/versions/1/activate"}) {
            mvc.perform(post(path)).andExpect(status().isUnauthorized());
            mvc.perform(post(path).header(HEADER, INVALID_TOKEN)).andExpect(status().isUnauthorized());
        }
        verifyNoInteractions(candidate, candidateStore);
    }

    @Test
    void ownerCanUseProtectedRoutesButUnknownRoutesAreDenied() throws Exception {
        mvc.perform(post("/api/admin/config/update").header(HEADER, TOKEN)
                        .param("param", "semantic").param("value", "72"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/admin/config/status").header(HEADER, TOKEN))
                .andExpect(status().isOk()).andExpect(jsonPath("$.semanticThreshold").value(72));
        mvc.perform(get("/api/admin/test/provider-metrics").header(HEADER, TOKEN))
                .andExpect(status().isOk());
        mvc.perform(get("/v3/api-docs").header(HEADER, TOKEN)).andExpect(status().isOk());
        mvc.perform(get("/private").header(HEADER, TOKEN)).andExpect(status().isForbidden());
    }

    @Test
    void invalidThresholdUpdatesReturnBadRequestAndKeepThePriorSettings() throws Exception {
        for (String value : new String[]{"0.8", "NaN", "Infinity", "-1", "101", "40", "90"}) {
            mvc.perform(post("/api/admin/config/update").header(HEADER, TOKEN)
                            .param("param", "digest").param("value", value))
                    .andExpect(status().isBadRequest());
        }
        mvc.perform(get("/api/admin/config/status").header(HEADER, TOKEN))
                .andExpect(status().isOk()).andExpect(jsonPath("$.digestThreshold").value(60));
    }

    @Test
    void versionedConfigurationRequiresStrictInputsAndPrivateResponses() throws Exception {
        String fixture = """
                {"expectedLatestRevision":1,"settings":{"schemaVersion":1,"displayName":"Synthetic Profile",
                "enabled":false,"priority":"LOW","roles":["JAVA_BACKEND"]}}
                """;
        String profile = "/api/admin/config/profiles/JAVA_BACKEND/revisions";
        mvc.perform(get("/api/admin/config/active").header(HEADER, TOKEN))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.revision.configuration.profiles.JAVA_BACKEND").value(1));
        mvc.perform(get("/api/admin/config/profiles").header(HEADER, TOKEN))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(9));
        mvc.perform(post(profile).header(HEADER, TOKEN).contentType("application/json")
                        .content(fixture.replace("\"LOW\"", "\"LOW\",\"ownerToken\":\"unpersisted-value\"")))
                .andExpect(status().isBadRequest()).andExpect(header().string("Cache-Control", "no-store"));
        mvc.perform(post(profile).header(HEADER, TOKEN).contentType("application/json").content(fixture))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.revision").value(2));
        mvc.perform(post(profile).header(HEADER, TOKEN).contentType("application/json").content(fixture))
                .andExpect(status().isConflict());
        mvc.perform(get(profile + "/9999").header(HEADER, TOKEN)).andExpect(status().isNotFound());
        mvc.perform(get("/api/admin/config/revisions?limit=51").header(HEADER, TOKEN)).andExpect(status().isBadRequest());
    }

    @Test
    void healthShowsOnlyStatusAndRebuildReturnsNoProfileText() throws Exception {
        mvc.perform(get("/actuator/health")).andExpect(status().isOk())
                .andExpect(content().json("{\"status\":\"UP\"}", JsonCompareMode.STRICT));
        mvc.perform(head("/actuator/health")).andExpect(status().isOk());
        when(candidate.initiateScan()).thenReturn(new CandidateProfileService.ScanStatus(
                CandidateProfileService.ScanState.RUNNING, null, null, null));
        mvc.perform(post("/api/profile/rebuild").header(HEADER, TOKEN))
                .andExpect(status().isAccepted()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.state").value("RUNNING")).andExpect(jsonPath("$.entries").doesNotExist());
    }

    @Test
    void candidateReviewIsPrivateAndRequiresBoundedStrictRequests() throws Exception {
        when(candidateStore.draft()).thenReturn(Optional.empty());
        mvc.perform(get("/api/profile/draft").header(HEADER, TOKEN)).andExpect(status().isNotFound())
                .andExpect(header().string("Cache-Control", "no-store"));
        for (String invalid : new String[]{"{}", "{\"expectedRevision\":1}", "{\"unexpected\":1}", " ".repeat(192 * 1024 + 1)}) {
            mvc.perform(post("/api/profile/draft/approve").header(HEADER, TOKEN).contentType(MediaType.APPLICATION_JSON).content(invalid))
                    .andExpect(status().isBadRequest()).andExpect(header().string("Cache-Control", "no-store"));
        }
        when(candidate.approve(new CandidateStore.Approval(1L, 0L))).thenReturn(new CandidateStore.Pointer(2, 1));
        mvc.perform(post("/api/profile/draft/approve").header(HEADER, TOKEN).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedRevision\":1,\"expectedActivationVersion\":0}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(2));
    }
}
