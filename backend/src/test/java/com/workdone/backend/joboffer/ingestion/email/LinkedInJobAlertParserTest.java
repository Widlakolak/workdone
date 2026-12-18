package com.workdone.backend.joboffer.ingestion.email;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class LinkedInJobAlertParserTest {

    private static final String SENDER = "jobs-noreply@linkedin.com";
    private static final String BASE = "https://www.linkedin.com/comm/jobs/view/";
    private static final String DIRECT = "https://www.linkedin.com/jobs/view/";
    private static final String META = "<p class='text-system-gray-100 text-sm'>%s</p>";
    private final LinkedInJobAlertParser parser = new LinkedInJobAlertParser();

    @Test
    void extractsThreeCardFormatsInOrderForBothSenders() {
        String html = "<h2>" + title(BASE + "9", "Polecane dla Ciebie") + "</h2>"
                + card("job-card", title(BASE + "1/?token=sample#section", "<strong>Java</strong> Developer")
                        + META.formatted("Example &amp; Co · Łódź")
                        + "<a href='" + BASE + "8'>Zobacz ofertę</a>")
                + card("featured-saved-job-job-card", title(BASE + "2", "Analityk"))
                + card("other-saved-jobs-job-card-0", title(BASE + "3?tracking=sample", "Tester")
                        + META.formatted(" · Warszawa"));
        for (String sender : new String[]{SENDER, "JobAlerts-NoReply@linkedin.com"}) {
            var result = parser.parseCompleted(sender, html).orElseThrow();
            assertThat(result.outcome()).isEqualTo(LinkedInJobAlertParser.Outcome.PARSED);
            assertThat(result.leads()).containsExactly(lead("1", "Java Developer", "Example & Co", "Łódź"),
                    lead("2", "Analityk", null, null), lead("3", "Tester", null, "Warszawa"));
        }
    }

    @Test
    void keepsMetadataWithinNearestCardAndIgnoresUnrelatedNestedLinks() {
        String html = card("job-card", "<table><tr><td>" + title(BASE + "1", "Java")
                + "</td></tr></table>" + card("other-saved-jobs-job-card-2", title(BASE + "2", "QA")
                + META.formatted("Firma · Gdańsk") + "<p><a href='" + BASE + "4'>Aplikuj</a></p>"));
        assertThat(parser.parse(SENDER, html)).containsExactly(lead("1", "Java", null, null),
                lead("2", "QA", "Firma", "Gdańsk"));
        assertThat(parser.parseCompleted(SENDER, "<h2>Potwierdzenie aplikacji</h2>"
                + title(BASE + "1", "Java")).orElseThrow().outcome())
                .isEqualTo(LinkedInJobAlertParser.Outcome.NO_LEADS);
    }

    @Test
    void collapsesTrackingVariantsAndPermanentlyDropsConflictingIdsWithinMessage() {
        String one = card("job-card", title(BASE + "1", "Java"));
        String repeat = card("job-card", title(BASE + "1/?token=two", "Java"));
        String two = card("job-card", title(BASE + "2", "QA"));
        assertThat(parser.parse(SENDER, one + two + repeat)).containsExactly(
                lead("1", "Java", null, null), lead("2", "QA", null, null));
        String conflict = card("job-card", title(BASE + "1", "Java") + META.formatted("Firma · Kraków"));
        assertThat(parser.parse(SENDER, one + two + conflict + repeat)).containsExactly(lead("2", "QA", null, null));
    }

    @Test
    void canonicalizesAndDeduplicatesDirectAndCommLinks() {
        String html = card("job-card", title(DIRECT + "1/?tracking=fixture#section", "Java"))
                + card("job-card", title(DIRECT + "2", "QA"))
                + card("job-card", title(BASE + "1", "Java"))
                + card("job-card", title(DIRECT + "1", "Java"));
        assertThat(parser.parse(SENDER, html)).containsExactly(
                lead("1", "Java", null, null), lead("2", "QA", null, null));
    }

    @Test
    void selectsNewTitleLinkAmongThreeLinksToTheSameJob() {
        String html = card("job-card",
                "<a class='font-bold text-md leading-regular text-system-blue-50' href='" + BASE + "1'>"
                        + "Java Engineer</a>"
                        + "<a href='" + BASE + "1'>Zobacz ofertę</a>"
                        + "<a href='" + BASE + "1'>Więcej informacji</a>");

        assertThat(parser.parse(SENDER, html)).containsExactly(lead("1", "Java Engineer", null, null));
    }

    @Test
    void rejectsUnrecognizedAndMalformedUrlsIncludingEmbeddedListingUrls() {
        for (String href : new String[]{
                "http://www.linkedin.com/comm/jobs/view/1", "//www.linkedin.com/comm/jobs/view/1",
                "https://www.linkedin.com.example.org/comm/jobs/view/1",
                "https://user@www.linkedin.com/comm/jobs/view/1", "https://www.linkedin.com:443/comm/jobs/view/1",
                "https://www.linkedin.com/redir?url=" + BASE + "1", BASE + "?id=1", BASE + "1/extra",
                BASE + "%31", BASE + "+1", BASE + "１２", BASE + "1a", BASE + "../view/1", BASE + "1?bad=%",
                BASE + "1?tracking=" + "a".repeat(8192),
                "https://www.linkedin.com.example.org/jobs/view/1", "http://www.linkedin.com/jobs/view/1",
                DIRECT + "invalid", DIRECT + "%31", DIRECT + "1".repeat(256), DIRECT + "1/extra"}) {
            assertThat(parser.parse(SENDER, card("job-card", title(href, "QA")))).as("URL %.80s", href).isEmpty();
        }
    }

    @Test
    void enforcesSenderBodyLinkAndFieldLimits() {
        String one = card("job-card", title(BASE + "1", "QA"));
        assertThat(parser.parseCompleted(SENDER + ".example.org", one)).isEmpty();
        for (String html : new String[]{null, "x".repeat(256 * 1024 + 1)}) {
            assertThat(parser.parseCompleted(SENDER, html).orElseThrow().outcome())
                    .isEqualTo(LinkedInJobAlertParser.Outcome.UNSUPPORTED_MIME);
        }
        assertThat(parser.parse(SENDER, one.repeat(100))).hasSize(1);
        assertThat(parser.parse(SENDER, one.repeat(101))).isEmpty();
        for (String text : new String[]{" ", "x".repeat(241)}) {
            assertThat(parser.parse(SENDER, card("job-card", title(BASE + "1", text)))).isEmpty();
        }
        for (String metadata : new String[]{"Firma", "A · B · C", "x".repeat(161) + " · "}) {
            assertThat(parser.parse(SENDER, card("job-card", title(BASE + "1", "QA") + META.formatted(metadata))))
                    .containsExactly(lead("1", "QA", null, null));
        }
    }

    @Test
    void accepts255DigitIdAndRejects256Digits() {
        String id = "1".repeat(255);
        String html = card("job-card", title(BASE + id, "Java"))
                + card("job-card", title(BASE + id + "2", "QA"));
        assertThat(parser.parse(SENDER, html)).containsExactly(lead(id, "Java", null, null));
    }

    @Test
    void readsInnerTitleFromTableWrappedInAnotherAnchor() {
        String html = card("job-card", "<a href='" + BASE + "8'><table><tr><td>"
                + title(BASE + "2/?token=sample", "QA") + META.formatted("Firma · Kraków")
                + "</td></tr></table></a>");
        assertThat(parser.parse(SENDER, html)).containsExactly(lead("2", "QA", "Firma", "Kraków"));
    }

    private static String card(String type, String body) {
        return "<div data-test-id='" + type + "'>" + body + "</div>";
    }

    private static String title(String url, String text) {
        return "<a class='text-md leading-regular text-color-brand' href='" + url + "'>" + text + "</a>";
    }

    private static LinkedInJobAlertParser.Lead lead(String id, String title, String company, String location) {
        return new LinkedInJobAlertParser.Lead(id, "https://www.linkedin.com/jobs/view/" + id, title, company, location);
    }
}
