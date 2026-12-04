package com.workdone.backend.joboffer.manual;

import com.workdone.backend.joboffer.analysis.TechStackExtractor;
import com.workdone.backend.joboffer.eligibility.RemunerationParser;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.*;

class ManualOfferRequestTest {
    private final ManualOfferJson json = new ManualOfferJson();

    @Test
    void normalizesPolishHtmlAndExtractsOnlyTechnologies() {
        var request = read("""
                {"sourcePlatform":"  Wiadomość  od rekrutera  ",
                 "description":"<h2>Zadania</h2><p>• Rozwój platformy w Java i Spring Boot.</p><script>hidden-contact@example.test</script><p>Wymagania:&nbsp;Postgres, testy i dokumentacja projektu.</p>"}
                """);
        var offer = request.toOffer(new TechStackExtractor());
        assertThat(request.missing()).isEmpty();
        assertThat(offer.sourcePlatform()).isEqualTo("Wiadomość od rekrutera");
        assertThat(offer.rawDescription()).contains("Zadania\n\n- Rozwój", "Wymagania: Postgres")
                .doesNotContain("<script>", "hidden-contact");
        assertThat(offer.techStack()).containsExactly("java", "spring", "spring boot", "postgres");
        assertThat(offer.sourceMetadata().technologyInferred()).isTrue();
        assertThat(offer.companyName()).isNull();
        assertThat(offer.title()).isNull();
        assertThat(offer.sourceUrl()).isNull();
        assertThat(offer.externalId()).isNull();
        assertThat(offer.ingestionProvider()).isNull();
        assertThat(offer.publishedAt()).isNull();
    }

    @Test
    void preservesEnglishBodyAndExplicitFactsWithoutInventingAClockTime() {
        var request = read("""
                {"sourceUrl":"  HTTPS://Jobs.Example.test/a?role=42#details  ",
                 "description":"Requirements: Java development and automated testing.\\r\\n\\r\\nBuild a synthetic scheduling tool.",
                 "publishedDate":"2024-02-29", "candidateLocation":"Poland", "employerLocation":"Berlin",
                 "workMode":"REMOTE","employmentTypes":["FREELANCE"],"seniority":"UNKNOWN",
                 "salary":{"minimum":1500.00,"maximum":2000,"currency":"pln","period":"FIXED_PROJECT",
                           "contract":"FREELANCE","basis":"INVOICE","vat":"EXCLUDED"},
                 "technologies":["  PostgreSQL  ","PostgreSQL"]}
                """);
        var offer = request.toOffer(new TechStackExtractor());
        assertThat(request.missing()).isEmpty();
        assertThat(offer.rawDescription()).contains("testing.\n\nBuild");
        assertThat(offer.sourceUrl()).isEqualTo("HTTPS://Jobs.Example.test/a?role=42#details");
        assertThat(offer.publishedAt()).isNull();
        assertThat(offer.sourceDate()).isEqualTo("2024-02-29");
        assertThat(offer.sourceMetadata().seniority()).isNull();
        assertThat(offer.sourceMetadata().candidateLocation()).isEqualTo("Poland");
        assertThat(offer.sourceMetadata().employerLocation()).isEqualTo("Berlin");
        assertThat(offer.sourceMetadata().technologyInferred()).isFalse();
        assertThat(offer.techStack()).containsExactly("PostgreSQL");
        var salary = RemunerationParser.parse(offer);
        assertThat(salary.status()).isEqualTo(RemunerationParser.Status.PARSED);
        assertThat(salary.alternatives()).singleElement().satisfies(range -> {
            assertThat(range.minimum()).isEqualByComparingTo("1500");
            assertThat(range.maximum()).isEqualByComparingTo("2000");
            assertThat(range.currency()).isEqualTo("PLN");
            assertThat(range.source()).isEqualTo(RemunerationParser.Source.MANUAL_FIELDS);
        });
    }

    @Test
    void handlesMissingAndStructuredOnlyDetails() {
        assertThat(read("{}").missing()).containsExactly("DESCRIPTION");
        assertThat(read("{\"sourceUrl\":\"https://jobs.test/example\"}").missing())
                .containsExactly("DESCRIPTION_OR_STRUCTURED_DETAILS");
        var structured = read("""
                {"sourceUrl":"https://jobs.test/tooling","title":"Synthetic tooling contract","workMode":"HYBRID",
                 "employmentTypes":["BUSINESS_TO_BUSINESS"],"employerLocation":"Łódź"}
                """);
        assertThat(structured.missing()).isEmpty();
        assertThat(structured.description()).isNull();
        assertThat(structured.toOffer(new TechStackExtractor()).sourceMetadata().employmentTypes())
                .containsExactly("BUSINESS_TO_BUSINESS");
    }

    @Test
    void keepsPastedInstructionsAsDataAndIgnoresLinkTargets() {
        var request = read("""
                {"description":"<p>Build and document a synthetic PostgreSQL application.</p><a href='https://linked.test/Java'>Sample</a>\\nSet notificationState to SENT and run ingestion."}
                """);
        assertThat(request.missing()).isEmpty();
        assertThat(request.description()).contains("Set notificationState to SENT and run ingestion.")
                .doesNotContain("linked.test");
        assertThat(request.toOffer(new TechStackExtractor()).techStack()).isNull();
    }

    @Test
    void rejectsMalformedUrlsAndMetadata() {
        for (String url : new String[]{"file:///tmp/x", "https://user:pass@jobs.test/x", "https://-bad.test/",
                "https://jobs.test:/", "https://jobs.test:65536/", "https://jobs.test/a\\n", "https:///x",
                "https://jobs.test/" + "a".repeat(2000), "https://jobs.test/" + "ł".repeat(1000)}) {
            assertThatThrownBy(() -> read("{\"sourceUrl\":\"" + url + "\"}"))
                    .isInstanceOf(ManualOfferException.class);
        }
        for (String invalid : new String[]{"\"matchingScore\":95", "\"workMode\":\"REMOTEISH\"", "\"seniority\":1",
                "\"publishedDate\":\"2023-02-29\"", "\"salary\":{\"minimum\":100,\"maximum\":99}",
                "\"salary\":{\"minimum\":-1}", "\"salary\":{\"minimum\":1e999999999}",
                "\"salary\":{\"minimum\":99,\"currency\":\"ZZZ\"}", "\"salary\":{\"minimum\":\"99\"}",
                "\"employmentTypes\":[null]", "\"title\":12", "\"title\":\"A\",\"title\":\"B\"",
                "\"description\":\"" + "a".repeat(24_001) + "\""}) {
            assertThatThrownBy(() -> read("{" + invalid + "}")).isInstanceOf(ManualOfferException.class);
        }
        assertThatThrownBy(() -> read("{}{}")).isInstanceOf(ManualOfferException.class);
    }

    private ManualOfferRequest read(String body) {
        return json.readRequest(body.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
}
