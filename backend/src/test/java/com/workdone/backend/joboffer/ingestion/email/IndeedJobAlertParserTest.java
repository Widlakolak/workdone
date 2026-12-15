package com.workdone.backend.joboffer.ingestion.email;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class IndeedJobAlertParserTest {

    private static final String SENDER = "donotreply@jobalert.indeed.com";
    private static final String KEY = "0123456789abcdef";
    private static final String LINK = "https://pl.indeed.com/rc/clk/dl?jk=" + KEY + "&amp;tracking=synthetic";
    private final IndeedJobAlertParser parser = new IndeedJobAlertParser();

    @Test
    void extractsOnlyListingDataFromRecognizedTemplate() {
        String html = "<h1>Praca zdalna 84000 - 120000 PLN</h1>"
                + card(LINK, "Junior Java Developer", "Example &amp; Co", "Łódź, łódzkie")
                + card("https://pl.indeed.com/rc/clk/dl?jk=fedcba9876543210", "Integration Developer",
                    "Example Systems", "Warszawa")
                + "<a href='https://pl.indeed.com/jobs?q=java'>Zobacz wszystkie</a>"
                + "<a href='https://subscriptions.indeed.com/alerts/cancel?token=synthetic'>Zrezygnuj</a>";
        assertThat(parser.parse(SENDER, html)).containsExactly(
                new IndeedJobAlertParser.Lead(KEY, "https://pl.indeed.com/viewjob?jk=" + KEY,
                        "Junior Java Developer", "Example & Co", "Łódź, łódzkie"),
                new IndeedJobAlertParser.Lead("fedcba9876543210",
                        "https://pl.indeed.com/viewjob?jk=fedcba9876543210",
                        "Integration Developer", "Example Systems", "Warszawa"));
    }

    @Test
    void deduplicatesAcrossTrackingParametersAndRejectsConflictingCards() {
        String one = card(LINK, "Java Developer", "Example", "Łódź");
        String two = card("https://pl.indeed.com/viewjob?jk=0123456789ABCDEF&amp;other=synthetic",
                "Java Developer", "Example", "Łódź");
        assertThat(parser.parse(SENDER, one + two)).hasSize(1);
        assertThat(parser.parse(SENDER, one + two + card(LINK, "Different title", "Example", "Łódź") + one))
                .isEmpty();
    }

    @Test
    void doesNotInferFieldsFromChangedTemplate() {
        String html = "<table><tr><td><h2><a class='strong-text-link' href='" + LINK
                + "'>Java Developer</a></h2></td></tr><tr><td><p>Unknown layout</p></td></tr></table>";
        assertThat(parser.parse(SENDER, html)).containsExactly(
                new IndeedJobAlertParser.Lead(KEY, "https://pl.indeed.com/viewjob?jk=" + KEY,
                        "Java Developer", null, null));
    }

    @Test
    void ignoresOtherSendersAndOpaqueOrAmbiguousLinks() {
        assertThat(parser.parse("donotreply@match.indeed.com", card(LINK, "Java", "Example", "Łódź"))).isEmpty();
        assertThat(parser.parse("donotreply@jobalert.indeed.com.evil.test", card(LINK, "Java", "Example", "Łódź")))
                .isEmpty();
        for (String bad : new String[] {
                "https://cts.indeed.com/v3/synthetic",
                "https://pl.indeed.com.evil.test/viewjob?jk=" + KEY,
                "https://evil@pl.indeed.com/viewjob?jk=" + KEY,
                "https://pl.indeed.com:443/viewjob?jk=" + KEY,
                "http://pl.indeed.com/viewjob?jk=" + KEY,
                "https://pl.indeed.com/jobs?jk=" + KEY,
                "https://pl.indeed.com/viewjob?jk=" + KEY + "&amp;jk=" + KEY,
                "https://pl.indeed.com/viewjob?jk=" + KEY + "&amp;j%6b=" + KEY,
                "https://pl.indeed.com/viewjob?jk=invalid"
        }) {
            assertThat(parser.parse(SENDER, card(bad, "Java", "Example", "Łódź"))).isEmpty();
        }
    }

    @Test
    void rejectsUnboundedInputsAndBlankOrOversizedTitles() {
        assertThat(parser.parse(SENDER, "x".repeat(256 * 1024 + 1))).isEmpty();
        assertThat(parser.parse(SENDER, card(LINK, "Java", "Example", "Łódź").repeat(101))).isEmpty();
        assertThat(parser.parse(SENDER, card(LINK, " ", "Example", "Łódź"))).isEmpty();
        assertThat(parser.parse(SENDER, card(LINK, "x".repeat(241), "Example", "Łódź"))).isEmpty();
        assertThat(parser.parse(SENDER, null)).isEmpty();
    }

    private static String card(String href, String title, String company, String location) {
        return "<table role='presentation'><tr><td><h2><a class='strong-text-link' href='" + href + "'>"
                + title + "</a></h2></td></tr><tr><td><table role='presentation'><tr><td><table><tr><td><p>"
                + company + "</p></td></tr></table></td></tr><tr><td><p>" + location
                + "</p></td></tr></table></td></tr><tr><td><p>5 dni temu</p></td></tr></table>";
    }
}
