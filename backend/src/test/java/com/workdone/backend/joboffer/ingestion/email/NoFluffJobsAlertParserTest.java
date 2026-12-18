package com.workdone.backend.joboffer.ingestion.email;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;

class NoFluffJobsAlertParserTest {

    private static final String SENDER = "notifications@nofluffjobs.com";
    private static final String JOB = "https://nofluffjobs.com/pl/job/";
    private static final String CLICK = "https://mail-link.nofluffjobs.com/click/";
    private static final String SALARY = "<div class='salary-tech-container'><span>10 000 PLN</span></div>";
    private final NoFluffJobsAlertParser parser = new NoFluffJobsAlertParser();

    @Test
    void extractsCardsAndUsesOnlyTheCanonicalListingPath() {
        String html = "<a href='" + click(JOB + "ignored") + "'><h1>Newsletter</h1></a>"
                + card(click(JOB + "java-dev-example-lodz?utm_source=sample&src=example#apply"),
                        "<strong>Java</strong> Developer", "<div>" + SALARY
                                + row("Example &amp; Co") + row("Łódź") + "</div>")
                + card(JOB + "qa-example-remote", "QA", SALARY + row("") + row("Zdalnie"));

        var result = parser.parseCompleted("Notifications@NoFluffJobs.com", html).orElseThrow();
        assertThat(result.providerNamespace()).isEqualTo("nofluffjobs");
        assertThat(result.outcome()).isEqualTo(EmailAlertParser.Outcome.PARSED);
        assertThat(result.leads()).containsExactly(lead("java-dev-example-lodz", "Java Developer", "Example & Co", "Łódź"),
                lead("qa-example-remote", "QA", null, "Zdalnie"));
        assertThat(parser.parseCompleted(SENDER + ".example.org", html)).isEmpty();
    }

    @Test
    void leavesMissingAndAmbiguousMetadataUnknown() {
        String html = card(click(JOB + "one"), "Java", row("Outside the template") + row("Kraków"))
                + card(click(JOB + "two"), "QA", SALARY + row("Gdańsk"))
                + card(click(JOB + "three"), "UX", SALARY + row("Example") + row("x".repeat(161)))
                + card(click(JOB + "four"), "Dev", SALARY + row("A") + row("B") + SALARY);
        assertThat(parser.parse(SENDER, html)).containsExactly(lead("one", "Java", null, null),
                lead("two", "QA", null, null), lead("three", "UX", "Example", null),
                lead("four", "Dev", null, null));
    }

    @Test
    void deduplicatesUrlVariantsAndDropsConflictingSlugsForTheWholeMessage() {
        String one = card(click(JOB + "one?src=sample#apply"), "Java", SALARY + row("A") + row("Łódź"));
        String same = card(CLICK + "second/" + encode(JOB + "one?src=other") + "/example", "Java",
                SALARY + row("A") + row("Łódź"));
        String two = card(click(JOB + "two"), "QA", "");
        String direct = card(JOB + "one?src=direct#apply", "Java", SALARY + row("A") + row("Łódź"));
        assertThat(parser.parse(SENDER, one + two + same + direct)).containsExactly(lead("one", "Java", "A", "Łódź"),
                lead("two", "QA", null, null));
        assertThat(parser.parse(SENDER, direct)).containsExactly(lead("one", "Java", "A", "Łódź"));

        String conflict = card(JOB + "one", "Java", SALARY + row("B") + row("Łódź"));
        assertThat(parser.parse(SENDER, one + two + conflict + same + direct))
                .containsExactly(lead("two", "QA", null, null));
    }

    @Test
    void rejectsIncorrectTrackingUrlsAndPaths() {
        String payload = encode(JOB + "test");
        String path = "/click/first/" + payload + "/last";
        for (String href : new String[]{"http://mail-link.nofluffjobs.com" + path,
                "//mail-link.nofluffjobs.com" + path, "https://mail-link.nofluffjobs.com.example.com" + path,
                "https://ma\u0131l-link.nofluffjobs.com" + path,
                "https://example.com@mail-link.nofluffjobs.com" + path, "https://mail-link.nofluffjobs.com:443" + path,
                CLICK + payload + "/last", CLICK + "first/" + payload, CLICK + "/" + payload + "/last",
                CLICK + "first/" + payload + "/last/extra", CLICK + "../" + payload + "/last",
                CLICK + "first/" + payload + "/%2e%2e", CLICK + "first%2Fextra/" + payload + "/last",
                CLICK + "x".repeat(8192) + "/" + payload + "/last"}) {
            assertThat(parser.parse(SENDER, card(href, "QA", ""))).as("Tracking URL %.80s", href).isEmpty();
        }
    }

    @Test
    void rejectsIncorrectDestinationsInBothFormatsAndContinuesWithValidCards() {
        for (String target : new String[]{"http://nofluffjobs.com/pl/job/test", "//nofluffjobs.com/pl/job/test",
                "/pl/job/test", "https://www.nofluffjobs.com/pl/job/test",
                "https://nofluffjobs.com.example.com/pl/job/test", "https://nofluffjobs.com:443/pl/job/test",
                "https://nofluffjob\u017f.com/pl/job/test",
                "https://example.com@nofluffjobs.com/pl/job/test", "https://nofluffjobs.com/redirect?url=" + JOB + "test",
                "https://nofluffjobs.com/en/job/test", JOB, JOB + "test/extra", JOB + "test%2Fextra", JOB + "../test",
                JOB + "%74est", JOB + "test%5cextra", JOB + "-test",
                JOB + "test?bad=%", JOB + "test?bad=\u0085", JOB + "test?bad=\tx"}) {
            String html = card(click(target), "Bad", "") + card(target, "Bad", "") + card(JOB + "ok", "QA", "");
            assertThat(parser.parse(SENDER, html)).as("Destination %.80s", target)
                    .containsExactly(lead("ok", "QA", null, null));
        }
    }

    @Test
    void enforcesDestinationUtf8ByteLimitInBothFormats() {
        String query = JOB + "a?sample=";
        int remaining = 2000 - query.length();
        String atLimit = query + "ł".repeat(remaining / 2) + "a".repeat(remaining % 2);
        for (String href : new String[]{atLimit, click(atLimit)}) {
            assertThat(parser.parse(SENDER, card(href, "QA", ""))).containsExactly(lead("a", "QA", null, null));
        }
        for (String href : new String[]{atLimit + "a", click(atLimit + "a")}) {
            assertThat(parser.parse(SENDER, card(href, "QA", ""))).isEmpty();
        }
    }

    @Test
    void acceptsPaddedAndUnpaddedBase64UrlAndRejectsMalformedPayloads() {
        String query = JOB + "test?sample=";
        String target = query + "a".repeat((3 - query.length() % 3) % 3) + "\u083f#x";
        String padded = Base64.getUrlEncoder().encodeToString(target.getBytes(StandardCharsets.UTF_8));
        assertThat(padded).contains("_").endsWith("=");
        for (String payload : new String[]{padded, encode(target)}) {
            assertThat(parser.parse(SENDER, card(wrap(payload), "QA", "")))
                    .containsExactly(lead("test", "QA", null, null));
        }

        byte[] invalidUtf8 = (JOB + "test?x=ab").getBytes(StandardCharsets.UTF_8);
        invalidUtf8[invalidUtf8.length - 2] = (byte) 0xC3;
        for (String payload : new String[]{"", "A", "AA+A", "%41AAA", "AAA===", "a=b",
                padded.replace('_', '/'), encode(encode(target)), Base64.getUrlEncoder().encodeToString(invalidUtf8)}) {
            assertThat(parser.parseCompleted(SENDER, card(wrap(payload), "QA", "")).orElseThrow().outcome())
                    .isEqualTo(EmailAlertParser.Outcome.NO_LEADS);
        }
    }

    @Test
    void enforcesHtmlCardTitleAndIdentityLimits() {
        String slug = "a".repeat(255);
        String one = card(JOB + slug, "QA", "");
        assertThat(parser.parse(SENDER, one.repeat(100))).containsExactly(lead(slug, "QA", null, null));
        assertThat(parser.parse(SENDER, one.repeat(101))).isEmpty();
        assertThat(parser.parse(SENDER, card(JOB + slug + "a", "QA", ""))).isEmpty();
        for (String title : new String[]{" ", "x".repeat(241)}) {
            assertThat(parser.parse(SENDER, card(click(JOB + slug), title, ""))).isEmpty();
        }
        for (String html : new String[]{null, one + "x".repeat(256 * 1024)}) {
            assertThat(parser.parseCompleted(SENDER, html).orElseThrow().outcome())
                    .isEqualTo(EmailAlertParser.Outcome.UNSUPPORTED_MIME);
        }
    }

    private static String row(String value) {
        return "<div><span>" + value + "</span></div>";
    }

    private static String card(String href, String title, String body) {
        return "<a href='" + href + "'><h1 class='posting-content__title'>" + title + "</h1>" + body + "</a>";
    }

    private static String click(String destination) {
        return wrap(encode(destination));
    }

    private static String wrap(String payload) {
        return CLICK + "first/" + payload + "/last";
    }

    private static String encode(String text) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    private static EmailAlertParser.Lead lead(String slug, String title, String company, String location) {
        return new EmailAlertParser.Lead(slug, JOB + slug, title, company, location);
    }
}
