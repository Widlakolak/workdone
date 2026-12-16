package com.workdone.backend.joboffer.ingestion.email;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class JustJoinItAlertParserTest {
    private static final String SENDER = "no-reply@justjoin.it";
    private static final String JOB = "https://justjoin.it/job-offer/";
    private final JustJoinItAlertParser parser = new JustJoinItAlertParser();

    @Test
    void extractsBothTypesOfCards() {
        String alerts = """
                <a href="https://justjoin.it/job-offer/example-java?utm_source=alert&amp;utm_medium=email#details">
                  <p class="offer-title"><strong>Java</strong> Developer</p>
                  <p class="company-name">Example &amp; Co</p>
                  <p class="company-city">Łódź</p>
                  <p>15 000 PLN</p>
                </a>
                """;
        String recommendations = """
                <a href="https://justjoin.it/job-offer/example-qa?utm_source=match">
                  <div><p class="offer-title">QA Engineer</p></div>
                  <div>
                    <p class="company-city">Zdalnie</p>
                    <p class="company-name">Example QA</p>
                  </div>
                  <p>95% dopasowania</p><p>Wygasa za 3 dni</p>
                </a>
                <a href="https://justjoin.it/job-offer/newsletter">Inne oferty</a>
                """;

        var result = parser.parseCompleted(SENDER, alerts).orElseThrow();
        assertThat(result.providerNamespace()).isEqualTo("justjoinit");
        assertThat(result.outcome()).isEqualTo(EmailAlertParser.Outcome.PARSED);
        assertThat(result.leads()).containsExactly(lead("example-java", "Java Developer", "Example & Co", "Łódź"));
        assertThat(parser.parse("Jobs@Hello.JustJoin.it", recommendations))
                .containsExactly(lead("example-qa", "QA Engineer", "Example QA", "Zdalnie"));
        assertThat(parser.parseCompleted(SENDER + ".example.org", alerts)).isEmpty();
    }

    @Test
    void skipsInvalidAddressesAndKeepsValidCards() {
        for (String invalid : new String[]{
                "http://justjoin.it/job-offer/test", "//justjoin.it/job-offer/test", "/job-offer/test",
                "https://justjoin.it.example.org/job-offer/test", "https://justjoin.it:443/job-offer/test",
                "https://user@justjoin.it/job-offer/test", "https://justjoin.it@other.example/job-offer/test",
                "https://justjoin.it/redirect?url=" + JOB + "test",
                JOB, JOB + "test/", JOB + "../test", JOB + "test%2Fextra", JOB + "%74est",
                JOB + "test?bad=%", JOB + "test?bad=\u0085", JOB + "test?x=" + "ł".repeat(1000),
                JOB + "x".repeat(256)
        }) {
            String html = card(invalid, "Bad", "") + card(JOB + "valid", "QA", "");
            assertThat(parser.parse(SENDER, html)).as("URL %.80s", invalid)
                    .containsExactly(lead("valid", "QA", null, null));
        }
    }

    @Test
    void deduplicatesCanonicalPathsAndDropsConflictingSlugs() {
        String first = card(JOB + "java?src=alert#top", "Java", "");
        String duplicate = card(JOB + "java?src=other", "Java", "<p>10 000 PLN</p>");
        String second = card(JOB + "qa", "QA", "");
        assertThat(parser.parse(SENDER, first + second + duplicate))
                .containsExactly(lead("java", "Java", null, null), lead("qa", "QA", null, null));

        String conflict = card(JOB + "java", "Java", "<p class='company-name'>Example</p>");
        assertThat(parser.parse(SENDER, first + second + conflict + duplicate))
                .containsExactly(lead("qa", "QA", null, null));
    }

    @Test
    void keepsUnambiguousMetadataAndEnforcesCardLimits() {
        String ambiguous = card(JOB + "java", "Java", """
                <p class="company-name">A</p><p class="company-name">B</p>
                <p class="company-city">Gdańsk</p>
                """);
        String same = card(JOB + "qa", "QA", "<p class='company-city'>" + "x".repeat(161) + "</p>");
        String invalidTitle = card(JOB + "dev", "x".repeat(241), "");
        assertThat(parser.parse(SENDER, ambiguous + same + invalidTitle))
                .containsExactly(lead("java", "Java", null, "Gdańsk"), lead("qa", "QA", null, null));
        assertThat(parser.parse(SENDER, same.repeat(100))).containsExactly(lead("qa", "QA", null, null));
        assertThat(parser.parse(SENDER, same.repeat(101))).isEmpty();
        assertThat(parser.parseCompleted(SENDER, same + " ".repeat(256 * 1024)).orElseThrow().outcome())
                .isEqualTo(EmailAlertParser.Outcome.UNSUPPORTED_MIME);
    }

    private static String card(String href, String title, String metadata) {
        return "<a href='" + href + "'><p class='offer-title'>" + title + "</p>" + metadata + "</a>";
    }

    private static EmailAlertParser.Lead lead(String slug, String title, String company, String location) {
        return new EmailAlertParser.Lead(slug, JOB + slug, title, company, location);
    }
}
