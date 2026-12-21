package com.workdone.backend.joboffer.ingestion.email;

import com.workdone.backend.joboffer.ingestion.email.EmailAlertParser.Lead;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class JoobleAlertParserTest {
    private static final String FROM = "subscribe@pl.jooble.org";
    private static final String BASE = "https://pl.jooble.org/away/";
    private final EmailAlertParser parser = GmailImportPass.parser("jooble");

    @Test
    void keepsSeparateJobsWithIdenticalTitlesAndCompanies() {
        String html = """
                <article><a href="https://pl.jooble.org/away/-42?token=&amp;x=2#top"><b>Inżynier Java</b></a>
                <span class="company">Żółw</span><span class="location">Łódź</span>
                <a href="https://pl.jooble.org/away/-42">Zobacz ofertę</a></article>
                <article><a href="https://pl.jooble.org/away/42">Inżynier Java</a>
                <span class="company">Żółw</span></article>
                <article><a href="https://pl.jooble.org/away/43#x">Java</a></article>
                """;
        assertThat(parser.parse(FROM, html)).containsExactly(
                new Lead("-42", BASE + "-42", "Inżynier Java", "Żółw", "Łódź"),
                new Lead("42", BASE + "42", "Inżynier Java", "Żółw", null),
                new Lead("43", BASE + "43", "Java", null, null));
        assertThat(parser.providerNamespace()).isEqualTo("jooble_gmail").isNotEqualToIgnoringCase("JOOBLE");
        assertThat(parser.parse("other@example.test", html)).isEmpty();
        for (String source : List.of("indeed", "linkedin", "justjoinit", "nofluffjobs")) {
            assertThat(GmailImportPass.parser(source).parseCompleted(FROM, html)).isEmpty();
        }
    }

    @Test
    void rejectsUnconfirmedLinksAndSensitiveAnchorText() {
        for (String url : List.of("http://pl.jooble.org/away/42", "https://pl.jooble.org.example.org/away/42",
                "https://x@pl.jooble.org/away/42", "https://pl.jooble.org:443/away/42",
                "https://pl.jooble.org/redir/jdp?uid=42&token=", "https://pl.jooble.org/login?token=",
                "https://pl.jooble.org/subscribe", "https://pl.jooble.org/track", BASE + "42/",
                BASE + "42/x", BASE + "%34", BASE + "0", BASE + "--5")) {
            assertThat(parser.parse(FROM, "<a href='" + url + "'>Java</a>")).isEmpty();
        }
        assertThat(parser.parse(FROM, "<a href='" + BASE + "42'>https://example.test/?token=</a>")).isEmpty();
    }
}
