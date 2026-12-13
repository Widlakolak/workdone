package com.workdone.backend.ai.model;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.workdone.backend.ai.model.OfferAiClient.Id;
import org.apache.hc.core5.http.message.BasicHttpResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.URI;
import java.time.Instant;

import static com.workdone.backend.ai.model.OfferAiClient.Failure.*;
import static org.assertj.core.api.Assertions.assertThat;

class OfferAiSafetyTest {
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
