package com.workdone.backend.ai.model;

import com.workdone.backend.common.model.JobOfferRecord;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.List;

import static com.workdone.backend.ai.model.OfferAiClient.Id.GROQ;
import static com.workdone.backend.ai.model.OfferAiClient.Id.OPENAI;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OfferAiInputTest {
    private static OfferAiInput input(String text) {
        return OfferAiInput.prepare(JobOfferRecord.builder().rawDescription(text).build(), "fixture-api-key");
    }

    @Test
    void equivalentUnicodeWhitespaceAndHtmlKeepTechnicalContext() {
        var normalized = input("Wymagane Łódź Java 21 Spring Boot 3.2.1 C++17 C# .NET 8 Node.js 20");
        assertThat(input("""
                <nav>menu</nav><!-- comment --><p>Wymagane&nbsp;Łódź</p>
                <script>alert('script')</script><style>body{}</style>
                <div hidden>tracking</div><form>apply</form><p>Ｊava  21
                Spring Boot 3.2.1 C++17 C# .NET 8 Node.js 20</p>
                """)).isEqualTo(normalized);
        assertThat(normalized.description()).isEqualTo(
                "Wymagane Łódź Java 21 Spring Boot 3.2.1 C++17 C# .NET 8 Node.js 20");
    }

    @Test
    void masksPolishAndEnglishContactsAndCredentialsBeforeClipping() {
        String text = input("""
                Zadzwoń +48 500 123 456 lub napisz dev&#64;example.test.
                Phone +1 (202) 555-0123. Apply https://example.test/x?a=b www.example.test
                hasło: "fixture pass" API_KEY=fixture-KEY Authorization: Bearer fixture-bearer
                sk-1234567890abcdefgh gsk_abcdefghijk example.pl/cv
                Requirements: PostgreSQL 15.4, Python 3.12.2, 3-5 years
                """).description();
        assertThat(text).contains("[email]", "[phone]", "[url]", "[secret]",
                        "PostgreSQL 15.4, Python 3.12.2, 3-5 years")
                .doesNotContain("500", "202", "example", "fixture", "abcdefgh");
        var clipped = input("a".repeat(3988) + " password=private-value-hidden");
        assertThat(clipped.description()).doesNotContain("private");
        var emoji = input("a".repeat(3999) + "🚀");
        assertThat(emoji.truncated()).isTrue();
        assertThat(emoji.description()).hasSize(3999);
    }

    @Test
    void rejectsMalformedExcessiveOrEmptyInput() {
        for (String value : List.of("<script>only()</script>", "a".repeat(100001), "bad\u0000",
                "broken\ud800", "a".repeat(3990) + " fixture-api-key", "-----BEGIN RSA PRIVATE KEY-----")) {
            assertThatThrownBy(() -> input(value)).isInstanceOf(IllegalArgumentException.class);
        }
    }

    private OfferAiBudget.Policy policy(OfferAiClient.Id provider, String scope, String model) {
        return new OfferAiBudget.Policy(provider, scope, model, OfferAiBudget.Pooling.ACCOUNT,
                8, 80, 60, 20, 10000, 100000);
    }

    @Test
    void exactContractAndWireParametersDefineIdentityEvenWithAccountPooling() {
        var policy = policy(GROQ, "fixture", "Model-A");
        var uri = URI.create("https://stub.test/v1/chat/completions");
        var v1 = new OfferAiContract("clarity", "p1", "n1", "s1");
        String body = "{\"max_completion_tokens\":256}";
        var key = v1.key(policy, uri, "abc", body);
        assertThat(key.inputHash()).isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
        assertThat(key.toString()).doesNotContain("https:", "max_completion_tokens", "fixture");
        assertThat(List.of(key, v1.key(policy, uri, "xyz", body),
                v1.key(policy, uri, "abc", body.replace("256", "255")),
                v1.key(policy, uri.resolve("/v2"), "abc", body),
                v1.key(policy(OPENAI, "fixture", "Model-A"), uri, "abc", body),
                v1.key(policy(GROQ, "fixture2", "Model-A"), uri, "abc", body),
                v1.key(policy(GROQ, "fixture", "model-a"), uri, "abc", body),
                new OfferAiContract("other", "p1", "n1", "s1").key(policy, uri, "abc", body),
                new OfferAiContract("clarity", "p2", "n1", "s1").key(policy, uri, "abc", body),
                new OfferAiContract("clarity", "p1", "n2", "s1").key(policy, uri, "abc", body),
                new OfferAiContract("clarity", "p1", "n1", "s2").key(policy, uri, "abc", body)))
                .extracting(k -> k.digest()).doesNotHaveDuplicates();
    }
}
