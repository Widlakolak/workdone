package com.workdone.backend.joboffer.ingestion.email;

import com.workdone.backend.joboffer.ingestion.email.EmailAlertParser.Lead;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;

import static org.assertj.core.api.Assertions.assertThat;

class JoobleAlertParserTest {
    private static final String FROM = "subscribe@pl.jooble.org";
    private static final String BASE = "https://pl.jooble.org/away/";
    private final EmailAlertParser parser = GmailImportPass.parser("jooble");

    @ParameterizedTest
    @ValueSource(strings = {"template", "div hidden", "amp-list", "amp-bind-macro"})
    void ignoresExcludedCardsWhenClassifyingNoLeads(String wrapper) {
        String tag = wrapper.split(" ")[0];
        String card = """
                <a id="job-card-link" href="https://pl.jooble.org/away/4">
                  <h2>Java</h2><p id="company-name">Firma</p>
                </a>
                """;
        var result = parser.parseCompleted(FROM, "<" + wrapper + ">" + card + "</" + tag + ">").orElseThrow();
        assertThat(result.outcome()).isEqualTo(EmailAlertParser.Outcome.NO_LEADS);
        assertThat(result.noLeadsFormat()).isEqualTo(EmailAlertParser.Format.UNKNOWN);
    }

    @Test
    void recognizesVisibleCardWithInvalidUrlAsJoobleFormat() {
        var result = parser.parseCompleted(FROM, """
                <a id="job-card-link" href="/invalid"><h2>Java</h2><p id="company-name">Firma</p></a>
                """).orElseThrow();
        assertThat(result.outcome()).isEqualTo(EmailAlertParser.Outcome.NO_LEADS);
        assertThat(result.noLeadsFormat()).isEqualTo(EmailAlertParser.Format.JOOBLE_OFFER);
    }

    @Test
    void readsOnlyEightAwayCardsWithTheirOwnFields() throws Exception {
        String html;
        try (var input = getClass().getResourceAsStream("/email/jooble-ten-cards.html")) {
            html = new String(Objects.requireNonNull(input).readAllBytes(), StandardCharsets.UTF_8);
        }
        assertThat(parser.parse(FROM, html)).containsExactly(
                new Lead("101", BASE + "101", "Java Developer", "Przykładowa firma", "Łódź"),
                new Lead("-102", BASE + "-102", "Inżynier Java", "Żółw", "Wrocław"),
                new Lead("103", BASE + "103", "Tester", "Próba", "Gdańsk"),
                new Lead("-104", BASE + "-104", "Programista Java", "Źródło", "Kraków"),
                new Lead("105", BASE + "105", "Analityk", "Słoneczko", "Poznań"),
                new Lead("106", BASE + "106", "Architekt", "Ćma", "Toruń"),
                new Lead("-107", BASE + "-107", "Java Developer", "Przykładowa firma", "Warszawa"),
                new Lead("108", BASE + "108", "Młodszy programista", "Świt", "Białystok"));
        assertThat(parser.providerNamespace()).isEqualTo("jooble_gmail");
        assertThat(parser.parse("other@example.test", html)).isEmpty();
        for (String source : List.of("indeed", "linkedin", "justjoinit", "nofluffjobs")) {
            assertThat(GmailImportPass.parser(source).parseCompleted(FROM, html)).isEmpty();
        }
    }

    @Test
    void rejectsConflictingCardsOnceEvenWhenTheFirstCardRepeats() {
        String card = "<a id='job-card-link' href='https://pl.jooble.org/away/4'><h2>Java</h2></a>";
        var parsed = parser.parseCompleted(FROM, card + card.replace("Java", "Kotlin") + card).orElseThrow();
        assertThat(parsed.leads()).isEmpty();
        assertThat(parsed.internalConflicts()).isOne();
    }

    @Test
    void leavesMissingAndAmbiguousFieldsEmptyAndDeduplicatesById() {
        String html = """
                <a id="job-card-link" href="https://pl.jooble.org/away/1"><h2>Java</h2>
                  <p id="company-name"><strong>A</strong><span>•</span></p></a>
                <a id="job-card-link" href="https://pl.jooble.org/away/2"><h2>Java</h2>
                  <p id="company-name"><span>Łódź</span></p></a>
                <a id="job-card-link" href="https://pl.jooble.org/away/3"><h2>Java</h2>
                  <p id="company-name"><strong>A</strong><strong>B</strong><span>Łódź</span><span>Opole</span></p></a>
                <a id="job-card-link" href="https://pl.jooble.org/away/4"><h2>Java</h2></a>
                <a id="job-card-link" href="https://pl.jooble.org/away/4?source=other"><h2>Java</h2></a>
                """;
        assertThat(parser.parse(FROM, html)).containsExactly(
                new Lead("1", BASE + "1", "Java", "A", null),
                new Lead("2", BASE + "2", "Java", null, "Łódź"),
                new Lead("3", BASE + "3", "Java", null, null),
                new Lead("4", BASE + "4", "Java", null, null));
    }

    @Test
    void skipsNonCardsButtonsAndCardsWithoutOneSafeTitle() {
        assertThat(parser.parse(FROM, """
                <a href="https://pl.jooble.org/away/1"><h2>Java</h2></a>
                <a id="job-card-link" href="https://pl.jooble.org/away/2">Zobacz ofertę</a>
                <a id="job-card-link" href="https://pl.jooble.org/away/3"><h2 id="salary">10000 zł</h2></a>
                <a id="job-card-link" href="https://pl.jooble.org/away/4"><h2>Java</h2><h2>Tester</h2></a>
                <a id="job-card-link" href="https://pl.jooble.org/away/5"><h2>Aplikuj</h2></a>
                <a id="job-card-link" href="https://pl.jooble.org/away/6"><h2>https://example.test/?token=</h2></a>
                """)).isEmpty();
    }

    @Test
    void rejectsUnconfirmedLinks() {
        for (String url : List.of("http://pl.jooble.org/away/42", "https://pl.jooble.org.example.org/away/42",
                "https://x@pl.jooble.org/away/42", "https://pl.jooble.org:443/away/42",
                "https://pl.jooble.org/redir/jdp?uid=42&token=", "https://pl.jooble.org/login?token=",
                "https://pl.jooble.org/subscribe", "https://pl.jooble.org/track", BASE + "42/",
                BASE + "42/x", BASE + "%34", BASE + "0", BASE + "--5")) {
            String card = "<a id='job-card-link' href='" + url + "'><h2>Java</h2></a>";
            assertThat(parser.parse(FROM, card)).isEmpty();
        }
    }
}
