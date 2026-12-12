package com.workdone.backend.ai.model;

import org.apache.hc.core5.http.message.BasicHttpResponse;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class OfferAiHeadersTest {
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private final BasicHttpResponse headers = new BasicHttpResponse(200);

    @Test
    void longestProviderDelayWins() {
        headers.addHeader("Retry-After", "7200");
        headers.addHeader("x-ratelimit-reset-requests", "1m0.5s");
        assertThat(OfferAiHeaders.cooldown(headers, NOW, 429, 800)).isEqualTo(NOW.plusSeconds(7200));
        headers.addHeader("x-ratelimit-reset-tokens", "2h5m325ms");
        assertThat(OfferAiHeaders.cooldown(headers, NOW, 429, 800)).isEqualTo(NOW.plusMillis(7500325));
    }

    @Test
    void exhaustedQuotaStopsCallsEvenOnSuccess() {
        headers.addHeader("x-ratelimit-remaining-tokens", "799");
        headers.addHeader("x-ratelimit-reset-tokens", "2.5s");
        assertThat(OfferAiHeaders.cooldown(headers, NOW, 200, 800)).isEqualTo(NOW.plusMillis(2500));
        headers.addHeader("RateLimit-Remaining", "0");
        headers.addHeader("RateLimit-Reset", "150");
        assertThat(OfferAiHeaders.cooldown(headers, NOW, 200, 800)).isEqualTo(NOW.plusSeconds(150));
    }

    @Test
    void malformedHeaderUsesFallbackAndHugeDelayCannotOverflow() {
        headers.addHeader("Retry-After", "bad");
        assertThat(OfferAiHeaders.cooldown(headers, NOW, 429, 800)).isEqualTo(NOW.plusSeconds(30));
        headers.setHeader("Retry-After", "999999999999999999");
        assertThat(OfferAiHeaders.cooldown(headers, NOW, 429, 800)).isAfter(NOW.plusSeconds(86400));
    }
}
