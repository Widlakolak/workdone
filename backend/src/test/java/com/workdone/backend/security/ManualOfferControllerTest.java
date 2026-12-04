package com.workdone.backend.security;

import com.workdone.backend.joboffer.manual.ManualOfferController;
import com.workdone.backend.joboffer.manual.ManualOfferJson;
import com.workdone.backend.joboffer.storage.ManualOfferImports;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(controllers = ManualOfferController.class, properties = "workdone.security.owner-token=synthetic-owner-for-manual-import-tests")
@Import({ManualOfferJson.class, SecurityConfiguration.class, ManualOfferControllerTest.Security.class})
class ManualOfferControllerTest {
    private static final String TOKEN = "synthetic-owner-for-manual-import-tests";
    private static final String HEADER = "X-WorkDone-Owner-Token";
    private static final String OFFERS = "/api/admin/offers";
    private static final UUID ID = UUID.fromString("12345678-4321-4321-4321-123456789012");

    @TestConfiguration(proxyBeanMethods = false)
    @EnableWebSecurity
    static class Security {}

    @Autowired private MockMvc mvc;
    @MockitoBean private ManualOfferImports imports;

    @Test
    void rejectsAnonymousAndInvalidOwnersOnAllRoutes() throws Exception {
        for (String uri : List.of(OFFERS + "/imports", OFFERS + "/imports/" + ID)) {
            mvc.perform(get(uri)).andExpect(status().isUnauthorized());
            mvc.perform(get(uri).header(HEADER, TOKEN + "x")).andExpect(status().isUnauthorized());
        }
        for (String uri : List.of(OFFERS + "/import", OFFERS + "/imports/" + ID + "/complete?expectedDraftVersion=1",
                OFFERS + "/imports/" + ID + "/cancel", OFFERS + "/" + ID + "/revisions?expectedRevision=1")) {
            mvc.perform(post(uri).contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isUnauthorized());
            mvc.perform(post(uri).header(HEADER, TOKEN + "x").contentType(MediaType.APPLICATION_JSON).content("{}"))
                    .andExpect(status().isUnauthorized());
        }
        verifyNoInteractions(imports);
    }

    @Test
    void authorizedDraftIsPrivateAndInvalidInputIsRedacted() throws Exception {
        when(imports.create(any())).thenReturn(new ManualOfferImports.Result(ID, ManualOfferImports.State.DRAFT,
                null, null, null, false, 1, List.of("DESCRIPTION_OR_STRUCTURED_DETAILS"),
                "https://jobs.test/example", null, OffsetDateTime.parse("2024-01-01T00:00:00Z"), null));
        mvc.perform(post(OFFERS + "/import").header(HEADER, TOKEN).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sourceUrl\":\"https://jobs.test/example\"}"))
                .andExpect(status().isAccepted()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.importId").value(ID.toString())).andExpect(jsonPath("$.state").value("DRAFT"))
                .andExpect(jsonPath("$.offerId").doesNotExist());
        mvc.perform(post(OFFERS + "/import").header(HEADER, TOKEN).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sourceUrl\":\"https://synthetic-recruiter:x@bad.test/\"}"))
                .andExpect(status().isBadRequest()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().json("{\"code\":\"INVALID_SOURCE_URL\"}"));
        verify(imports, times(1)).create(any());
    }

    @Test
    void enforcesLimitsForDeclaredAndUnknownBodyLength() throws Exception {
        byte[] body = " ".repeat(64 * 1024 + 1).getBytes(StandardCharsets.UTF_8);
        var request = post(OFFERS + "/import").header(HEADER, TOKEN).contentType(MediaType.APPLICATION_JSON).content(body);
        mvc.perform(request).andExpect(status().is(413)).andExpect(header().string("Cache-Control", "no-store"));
        mvc.perform(servletContext -> {
            var chunked = new org.springframework.mock.web.MockHttpServletRequest(servletContext, "POST", OFFERS + "/import") {
                @Override public long getContentLengthLong() { return -1; }
                @Override public int getContentLength() { return -1; }
            };
            chunked.setServletPath(OFFERS + "/import");
            chunked.addHeader(HEADER, TOKEN);
            chunked.addHeader("Transfer-Encoding", "chunked");
            chunked.setContentType(MediaType.APPLICATION_JSON_VALUE);
            chunked.setContent(body);
            return chunked;
        }).andExpect(status().is(413));
        verifyNoInteractions(imports);
    }
}
