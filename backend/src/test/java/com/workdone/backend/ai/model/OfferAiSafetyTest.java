package com.workdone.backend.ai.model;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.workdone.backend.ai.model.OfferAiClient.Id;
import com.workdone.backend.ai.storage.AiAnalysisCacheStore;
import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.joboffer.analysis.AiExecutionPolicy.RunBudget;
import com.workdone.backend.joboffer.analysis.OfferScoringResult.Reason;
import com.workdone.backend.joboffer.analysis.OfferScoringService;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.core5.http.message.BasicHttpResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static com.workdone.backend.ai.model.OfferAiClient.Failure.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class OfferAiSafetyTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void expiredFirstProviderChecksDispatchWithoutReadingScoreOrSpendingBudget(boolean lookupFailure) {
        var clock = Clock.fixed(Instant.parse("2026-01-02T00:00:00Z"), ZoneOffset.UTC);
        var cache = mock(AiAnalysisCacheStore.class);
        var budget = mock(OfferAiBudget.class);
        var http = mock(CloseableHttpClient.class);
        var run = mock(RunBudget.class);
        when(run.enabled()).thenReturn(true);
        var groq = new OfferAiBudget.Policy(Id.GROQ, "fixture", "model", OfferAiBudget.Pooling.ACCOUNT,
                1, 1, 1, 1, 20000, 20000);
        var expired = new OfferAiClient(groq, URI.create("http://127.0.0.1:1234"), "synthetic-key", http,
                new ObjectMapper(), budget, clock, cache, OfferAiFixtures.direct(clock.instant().minusSeconds(86400)));
        var fallback = mock(OfferAiClient.class);
        var service = new OfferScoringService(List.of(expired, fallback));
        var pending = when(cache.pendingDispatch(eq("listing-clarity"), anyString()));
        if (lookupFailure) pending.thenThrow(new IllegalStateException());
        else pending.thenReturn(Optional.of(AiAnalysisCacheStore.State.CACHE_UNRESOLVED));

        var result = service.score(JobOfferRecord.builder().title("Synthetic A").build(), run);
        assertThat(result.reason()).isEqualTo(lookupFailure ? Reason.CACHE_ERROR : Reason.CACHE_UNRESOLVED);
        assertThat(result.score()).isNull();
        verify(cache).pendingDispatch(eq("listing-clarity"), anyString());
        verifyNoMoreInteractions(cache);
        verify(run, never()).tryReserve();
        verifyNoInteractions(http, budget, fallback);
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://api.groq.com.evil.test/openai/v1", "https://api.groq.com:8080/openai/v1",
            "https://api.groq.com/openai/v1?key=fixture", "https://user:pass@api.groq.com/openai/v1",
            "https://api.groq.com/openai/%2e%2e/v1", "https://api.groq.com/openai/v1#fixture",
            "http://127.0.0.1:8080", "https://192.168.1.1", "https://[::1]", "http://api.groq.com/openai/v1",
            "https://api.openai.com/v1", "https://api.groq.com/openai/v1/chat/completions"})
    void rejectsUnapprovedEndpointsInProduction(String endpoint) {
        assertThat(new OfferAiEndpoints().permits(Id.GROQ, endpoint)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"10.0.0.1", "127.0.0.1", "192.168.0.1", "172.16.0.1", "100.64.0.1", "169.254.1.1",
            "::1", "fc00::1", "fe80::1"})
    void rejectsNonPublicResolvedAddresses(String ip) throws Exception {
        assertThat(OfferAiEndpoints.publicAddress(java.net.InetAddress.getByName(ip))).isFalse();
    }

    @Test
    void noProductionOverrideForUnverifiedRouter() {
        for (var id : Id.values())
            assertThat(new OfferAiEndpoints().permits(id, OfferAiEndpoints.base(id))).isEqualTo(id != Id.OPENROUTER);
    }

    @Test
    void structuredReasonsDetermineBillingAndQuotaWithoutReadingMessageText() throws Exception {
        var mapper = new ObjectMapper();
        assertThat(OfferAiErrors.classify(Id.GEMINI, 429, mapper.readTree("""
                {"status":"RESOURCE_EXHAUSTED","details":[{"reason":"RESOURCE_QUOTA_EXCEEDED"}]}
                """))).isEqualTo(QUOTA_EXHAUSTED);
        assertThat(OfferAiErrors.classify(Id.GEMINI, 429, mapper.readTree("""
                {"status":"RESOURCE_EXHAUSTED","message":"insufficient_quota","details":[{"reason":"RATE_LIMIT_EXCEEDED"}]}
                """))).isEqualTo(RATE_LIMITED);
        assertThat(OfferAiErrors.classify(Id.GEMINI, 403, mapper.readTree("""
                {"details":[{"reason":"BILLING_DISABLED"}]}
                """))).isEqualTo(BILLING_BLOCKED);
        assertThat(OfferAiErrors.classify(Id.OPENROUTER, 403, mapper.readTree("""
                {"metadata":{"limit_source":"openrouter_workspace_budget"}}
                """))).isEqualTo(BILLING_BLOCKED);
        assertThat(OfferAiErrors.classify(Id.OPENROUTER, 200, mapper.readTree("{\"code\":402}")))
                .isEqualTo(BILLING_BLOCKED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"model_terms_required", "model_permission_blocked_org", "model_permission_blocked_project"})
    void groqDenialsAreSpecificToTheModel(String code) {
        var error = new ObjectMapper().createObjectNode().put("code", code);
        assertThat(OfferAiErrors.classify(Id.GROQ, 404, error)).isEqualTo(MODEL_UNAVAILABLE);
    }

    @Test
    void routerResetIsEpochMillis() {
        var headers = new BasicHttpResponse(429);
        var now = Instant.parse("2026-01-01T00:00:00Z");
        headers.addHeader("X-RateLimit-Reset", String.valueOf(now.plusSeconds(86400).toEpochMilli()));
        assertThat(OfferAiHeaders.routerReset(headers, now)).isEqualTo(now.plusSeconds(86400));
    }

    @Test
    void responseIdentityPolicyChangesCacheEvenWithIdenticalBody() {
        var policy = new OfferAiBudget.Policy(Id.OPENROUTER, "fixture", "test/chat:free",
                OfferAiBudget.Pooling.ACCOUNT, 1, 1, 1, 1, 1, 1);
        var first = new OfferAiAccess(null, null, true, true, "free-only-v1", "test", "One");
        var second = new OfferAiAccess(null, null, true, true, "free-only-v1", "test", "Two");
        var uri = URI.create("http://127.0.0.1:1234");
        var contract = OfferAiContract.CURRENT;
        assertThat(contract.key(policy, uri, "input", "same", first).digest())
                .isNotEqualTo(contract.key(policy, uri, "input", "same", second).digest());
    }
}
