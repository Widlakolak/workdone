package com.workdone.backend.joboffer.storage;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class OfferIdentityTest {
    @Test
    void normalizesOnlySchemeAndHost() {
        var result = OfferIdentity.of("HTTPS://Jobs.EXAMPLE:0443/Job/%2Fa?job=5&utm_source=feed#detail", "Remotive", "42");
        assertThat(result.canonicalUrl()).isEqualTo("https://jobs.example:0443/Job/%2Fa?job=5&utm_source=feed#detail");
        assertThat(result.namespace()).isEqualTo("remotive");
        assertThat(result.externalId()).isEqualTo("42");
    }

    @Test
    void leavesHttpAndMeaningfulQueryIntact() {
        var result = OfferIdentity.of("http://jobs.example/view?id=123&tag=z", "RSS", null);
        assertThat(result.canonicalUrl()).isEqualTo("http://jobs.example/view?id=123&tag=z");
        assertThat(result.externalId()).isNull();
    }

    @Test
    void rejectsUnsupportedOrInvalidUrls() {
        for (String url : new String[]{null, "", "/relative", "https://user@jobs.example/x", "https://jobs.example:65536", "ftp://jobs.example/x"}) {
            assertThat(OfferIdentity.of(url, "RSS", null)).isNull();
        }
    }
}
