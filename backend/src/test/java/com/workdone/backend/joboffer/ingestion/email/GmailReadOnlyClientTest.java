package com.workdone.backend.joboffer.ingestion.email;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import com.workdone.backend.common.util.ProviderCallExecutor.RequestFailure;
import com.workdone.backend.common.util.RestClientConfig;
import com.workdone.backend.joboffer.ingestion.ProviderJson;
import com.workdone.backend.joboffer.storage.JdbcEmailAlertStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Objects;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class GmailReadOnlyClientTest {
    private static final String BASE = "https://gmail.googleapis.com/gmail/v1/users/me";
    private static final String SCOPE = "https://www.googleapis.com/auth/gmail.readonly";
    private static final String LABELS_URL = BASE + "/labels?fields=labels%28id%2Cname%29";
    private static final String LIST_URL = BASE + "/messages?labelIds=Label_1&q=from%3Adonotreply%40jobalert.indeed.com"
            + "&maxResults=5&fields=messages%28id%29%2CnextPageToken%2CresultSizeEstimate";
    private static final String LABELS = """
            {"labels":[{"id":"Label_1","name":"WorkDone/Oferty"}]}
            """;
    private static final String SENDER = "Indeed <donotreply@jobalert.indeed.com>";
    private static final String TOKEN = "synthetic-access";
    private static final String HTML = "<table><tr><td><h2><a class='strong-text-link' "
            + "href='https://pl.indeed.com/viewjob?jk=0123456789abcdef'>Java</a></h2></td></tr>"
            + "<tr><td><p>Example</p><p>Łódź</p></td></tr></table>";
    private final ObjectMapper json = new ObjectMapper();
    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final GmailReadOnlyClient client = new GmailReadOnlyClient(builder.build());
    @TempDir Path temp;

    @Test
    void refreshesAndReadsOnlyBoundedLabelAndSenderThenReportsOccurrences() throws Exception {
        expectRefresh();
        get(BASE + "/labels?fields=labels%28id%2Cname%29", """
                {"labels":[{"id":"Label_other","name":"Other"},{"id":"Label_1","name":"WorkDone/Oferty"}]}
                """);
        get(BASE + "/messages?labelIds=Label_1&q=from%3Adonotreply%40jobalert.indeed.com&maxResults=5&fields=messages%28id%29%2CnextPageToken%2CresultSizeEstimate", """
                {"messages":[{"id":"m1"},{"id":"m2"},{"id":"m3"},{"id":"m4"},{"id":"m5"}],"nextPageToken":"not-followed"}
                """);
        var payload = multipart(SENDER, html(HTML), attachedHtml());
        getMessage("m1", "Label_1", payload);
        getMessage("m2", "Label_1", multipart(SENDER, html(HTML)));
        getMessage("m3", "Label_other", payload);
        getMessage("m4", "Label_1", multipart("spoof@example.test", html(HTML)));
        getMessage("m5", "Label_1", multipart(SENDER, attachedHtml()));

        var report = client.probe(tokenFile(SCOPE), 5);
        assertThat(report).isEqualTo(new GmailReadOnlyClient.Report(5, 2, 1, 0, 2, 2, 2, true));
        server.verify(); // no page 2, attachment endpoint, tracking link or mail mutation
    }

    @Test
    void distinguishesUnknownLayoutFromAmbiguousOrUnavailableMime() throws Exception {
        expectRefresh();
        get(BASE + "/labels?fields=labels%28id%2Cname%29", "{\"labels\":[{\"id\":\"Label_1\",\"name\":\"WorkDone/Oferty\"}]}");
        get(BASE + "/messages?labelIds=Label_1&q=from%3Adonotreply%40jobalert.indeed.com&maxResults=3&fields=messages%28id%29%2CnextPageToken%2CresultSizeEstimate",
                "{\"messages\":[{\"id\":\"m1\"},{\"id\":\"m2\"},{\"id\":\"m3\"}]}");
        getMessage("m1", "Label_1", multipart(SENDER, html("<p>New template</p>")));
        getMessage("m2", "Label_1", multipart(SENDER, html(HTML), html(HTML)));
        var external = json.createObjectNode().put("mimeType", "text/html");
        external.putObject("body").put("attachmentId", "not-fetched");
        getMessage("m3", "Label_1", multipart(SENDER, external));
        assertThat(client.probe(tokenFile(SCOPE), 3))
                .isEqualTo(new GmailReadOnlyClient.Report(3, 0, 2, 1, 0, 0, 0, false));
        server.verify();
    }

    @Test
    void importsFourJustJoinItCardsFromDecodedFullPayloadEvenWhenAllLeadsAreKnown() throws Exception {
        String fixture;
        try (var input = getClass().getResourceAsStream("/email/justjoinit-four-cards.html")) {
            fixture = new String(Objects.requireNonNull(input).readAllBytes(), StandardCharsets.UTF_8);
        }
        var parser = new JustJoinItAlertParser();
        String sender = "no-reply@justjoin.it";
        var expected = List.of("fixture-job-1", "fixture-job-2", "fixture-job-3", "fixture-job-4");
        var direct = parser.parseCompleted(sender, fixture).orElseThrow();
        assertThat(direct.outcome()).isEqualTo(EmailAlertParser.Outcome.PARSED);
        assertThat(direct.leads()).extracting(EmailAlertParser.Lead::externalId).containsExactlyElementsOf(expected);
        assertThat(direct.leads()).allSatisfy(lead -> {
            assertThat(lead.sourceUrl()).isEqualTo("https://justjoin.it/job-offer/" + lead.externalId());
            assertThat(lead.title()).isNotBlank();
            assertThat(lead.company()).isEqualTo("Fixture Łódź");
            assertThat(lead.location()).isEqualTo("Fixture Łódź");
        });

        expectRefresh();
        get(LABELS_URL, LABELS);
        get(BASE + "/messages?labelIds=Label_1&q=from%3Ano-reply%40justjoin.it+OR+from%3Ajobs%40hello.justjoin.it"
                + "&maxResults=25&fields=messages%28id%29%2CnextPageToken%2CresultSizeEstimate", "{\"messages\":[{\"id\":\"fixture-jj\"}]}");
        var payload = html(fixture);
        var headers = payload.withArray("headers");
        headers.addObject().put("name", "From").put("value", sender);
        // EML had this header. The mock explicitly supplies already decoded HTML, not a captured API response.
        headers.addObject().put("name", "Content-Transfer-Encoding").put("value", "quoted-printable");
        getMessage("fixture-jj", "Label_1", payload);

        var store = mock(JdbcEmailAlertStore.class);
        var key = JdbcEmailAlertStore.MessageKey.forGmail("synthetic", "fixture-jj", parser.version(), "justjoinit");
        when(store.complete(any(), any())).thenAnswer(invocation -> {
            assertThat(invocation.<JdbcEmailAlertStore.MessageKey>getArgument(0)).isEqualTo(key);
            var alert = invocation.<EmailAlertParser.CompletedAlert>getArgument(1);
            assertThat(alert.providerNamespace()).isEqualTo("justjoinit");
            assertThat(alert.outcome()).isEqualTo(EmailAlertParser.Outcome.PARSED);
            assertThat(alert.leads()).isEqualTo(direct.leads());
            return new JdbcEmailAlertStore.Completion(true,
                    new JdbcEmailAlertStore.ProcessingResult(alert.outcome(), 4, 0, 4, 0, 0));
        });
        var report = GmailImportPass.importOnce(new GmailAlertImporter(client, store), parser, tokenFile(SCOPE),
                "synthetic", temp.resolve("cursor"));
        assertThat(report).usingRecursiveComparison().ignoringFields("metrics")
                .isEqualTo(new GmailAlertImporter.Report(1, 1, 0, 1, 0, 0, 1, 0, 0, 4, 0, 4, 0, 0, 0, 0, JdbcEmailAlertStore.ConflictCounts.NONE, null));
        server.verify();
    }

    @Test
    void rejectsBroaderScopeAndOversizedLimitBeforeNetwork() throws Exception {
        assertThatThrownBy(() -> client.probe(tokenFile("https://mail.google.com/"), 5))
                .isInstanceOf(GmailReadOnlyClient.Failure.class).hasMessage("UNEXPECTED_TOKEN_SCOPE");
        assertThatThrownBy(() -> client.probe(tokenFile(SCOPE), 6))
                .isInstanceOf(GmailReadOnlyClient.Failure.class).hasMessage("INVALID_LIMIT");
        server.verify();
    }

    @Test
    void stopsOnMissingLabelWithoutReadingMailbox() throws Exception {
        expectRefresh();
        get(LABELS_URL, "{\"labels\":[{\"id\":\"Label_other\",\"name\":\"Other\"}]}");
        assertThatThrownBy(() -> client.probe(tokenFile(SCOPE), 5))
                .isInstanceOfSatisfying(GmailReadOnlyClient.Failure.class,
                        failure -> assertReport(failure, "LABEL_NOT_FOUND", null));
        server.verify();
    }

    @Test
    void stopsOnRefreshFailureWithoutExposingErrorBodyOrCause() throws Exception {
        server.expect(requestTo("https://oauth2.googleapis.com/token")).andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"error\":\"synthetic-private-data\"}"));
        assertThatThrownBy(() -> client.probe(tokenFile(SCOPE), 5))
                .isInstanceOfSatisfying(GmailReadOnlyClient.Failure.class,
                        failure -> assertReport(failure, "REFRESH_HTTP_4XX", 400));
        server.verify();
    }

    @Test
    void reportsListHttpStatusWithoutExposingRequestOrResponseData() throws Exception {
        expectRefresh();
        get(LABELS_URL, LABELS);
        server.expect(requestTo(LIST_URL + "&pageToken=private-page-token"))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS).header("Retry-After", "60")
                        .body("synthetic-message-id private@example.test " + TOKEN + " " + LIST_URL));
        var mailbox = client.open(tokenFile(SCOPE), new IndeedJobAlertParser());

        assertThatThrownBy(() -> mailbox.list(5, "private-page-token"))
                .isInstanceOfSatisfying(GmailReadOnlyClient.Failure.class,
                        failure -> assertReport(failure, "LIST_RATE_LIMITED", 429));
        server.verify();
    }

    @Test
    void abortsLinkedInImportOnNoContentWithoutChangingCursorOrWritingData() throws Exception {
        var parser = new LinkedInJobAlertParser();
        var store = mock(JdbcEmailAlertStore.class);
        var importer = new GmailAlertImporter(client, store);
        var cursor = temp.resolve("cursor");
        var linkedInCursor = temp.resolve("cursor.linkedin");
        String cursorContents = "linkedin:synthetic:" + parser.version() + "\nv2\nprivate-page-token";
        Files.writeString(linkedInCursor, cursorContents);
        expectRefresh();
        get(LABELS_URL, LABELS);
        server.expect(requestTo(BASE + "/messages?labelIds=Label_1&q=from%3Ajobs-noreply%40linkedin.com"
                        + "+OR+from%3Ajobalerts-noreply%40linkedin.com&maxResults=25"
                        + "&fields=messages%28id%29%2CnextPageToken%2CresultSizeEstimate&pageToken=private-page-token"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer " + TOKEN))
                .andRespond(withStatus(HttpStatus.NO_CONTENT));

        assertThatThrownBy(() -> GmailImportPass.importOnce(importer, parser, tokenFile(SCOPE), "synthetic", cursor))
                .isInstanceOfSatisfying(GmailReadOnlyClient.Failure.class,
                        failure -> assertReport(failure, "LIST_INVALID_RESPONSE", 204, "EMPTY_BODY"));
        assertThat(Files.readString(linkedInCursor)).isEqualTo(cursorContents);
        verifyNoInteractions(store);
        server.verify();
    }

    @ParameterizedTest
    @CsvSource({"200,", "204,204"})
    void productionTransportDistinguishesEmptyOkResponseFromNoContent(int status, Integer reportedStatus) throws Exception {
        var local = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        local.createContext("/messages", exchange -> {
            try (exchange) {
                if (status == 200) exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, -1);
            }
        });
        local.start();
        try (var context = new AnnotationConfigApplicationContext(RestClientConfig.class)) {
            var http = context.getBean("jobProviderRestClientBuilder", RestClient.Builder.class).build();
            var url = URI.create("http://127.0.0.1:" + local.getAddress().getPort() + "/messages");

            assertThatThrownBy(() -> ProviderJson.read(http.get().uri(url), 1024, (json, headers) -> json))
                    .isInstanceOfSatisfying(RequestFailure.class, failure -> {
                        assertThat(failure.httpStatus()).isEqualTo(reportedStatus);
                        assertThat(failure.responseIssue()).isEqualTo(RequestFailure.ResponseIssue.EMPTY_BODY);
                    });
        } finally {
            local.stop(0);
        }
    }

    @Test
    void reportsEmptySuccessfulJsonBody() throws Exception {
        expectRefresh();
        get(LABELS_URL, LABELS);
        get(LIST_URL, "");

        assertThatThrownBy(() -> client.probe(tokenFile(SCOPE), 5))
                .isInstanceOfSatisfying(GmailReadOnlyClient.Failure.class,
                        failure -> assertReport(failure, "LIST_INVALID_RESPONSE", null, "EMPTY_BODY"));
        server.verify();
    }

    @Test
    void acceptsValidEmptyListResponse() throws Exception {
        expectRefresh();
        get(LABELS_URL, LABELS);
        get(LIST_URL, "{}");

        var report = client.probe(tokenFile(SCOPE), 5);
        assertThat(report.messages()).isZero();
        assertThat(report.moreMessages()).isFalse();
        server.verify();
    }

    @Test
    void reportsInvalidJsonAsResponseValidationFailure() throws Exception {
        expectRefresh();
        get(LABELS_URL, LABELS);
        get(LIST_URL, "invalid JSON with synthetic private data");

        assertThatThrownBy(() -> client.probe(tokenFile(SCOPE), 5))
                .isInstanceOfSatisfying(GmailReadOnlyClient.Failure.class,
                        failure -> assertReport(failure, "LIST_INVALID_RESPONSE", null, "INVALID_JSON"));
        server.verify();
    }

    @Test
    void reportsRepeatedPageTokenWithoutExposingItsValue() throws Exception {
        expectRefresh();
        get(LABELS_URL, LABELS);
        String listUrl = LIST_URL.replace("maxResults=5", "maxResults=25");
        get(listUrl, "{\"nextPageToken\":\"private-page-token\"}");
        get(listUrl + "&pageToken=private-page-token", "{\"nextPageToken\":\"private-page-token\"}");
        var importer = new GmailAlertImporter(client, mock(JdbcEmailAlertStore.class));

        assertThatThrownBy(() -> importer.run(new IndeedJobAlertParser(), tokenFile(SCOPE), "synthetic",
                GmailAlertImporter.Cursor.START, new GmailAlertImporter.Counts()))
                .isInstanceOfSatisfying(GmailReadOnlyClient.Failure.class,
                        failure -> assertReport(failure, "REPEATED_PAGE_TOKEN", null));
        server.verify();
    }

    private static void assertReport(GmailReadOnlyClient.Failure failure, String code, Integer status) {
        assertReport(failure, code, status, null);
    }

    private static void assertReport(GmailReadOnlyClient.Failure failure, String code, Integer status, String issue) {
        String newline = System.lineSeparator();
        assertThat(failure).hasMessage(code).hasNoCause();
        assertThat(GmailAlertImport.gmailErrorReport(failure)).isEqualTo("gmailErrors=1" + newline
                + "gmailErrorCode=" + code + (status == null ? "" : newline + "gmailHttpStatus=" + status)
                + (issue == null ? "" : newline + "gmailResponseIssue=" + issue));
    }

    @Test
    void rejectsMalformedMessageIdBeforeBuildingRequest() throws Exception {
        expectRefresh();
        get(BASE + "/labels?fields=labels%28id%2Cname%29", "{\"labels\":[{\"id\":\"Label_1\",\"name\":\"WorkDone/Oferty\"}]}");
        get(BASE + "/messages?labelIds=Label_1&q=from%3Adonotreply%40jobalert.indeed.com&maxResults=5&fields=messages%28id%29%2CnextPageToken%2CresultSizeEstimate",
                "{\"messages\":[{\"id\":\"../other?unsafe\"}]}");
        assertThatThrownBy(() -> client.probe(tokenFile(SCOPE), 5)).hasMessage("INVALID_ID");
        server.verify();
    }

    @Test
    void limitsJoobleToSevenDaysAndIgnoresAmpAndProcessedMessages() throws Exception {
        var clock = java.time.Clock.fixed(java.time.Instant.parse("2026-12-21T12:00:00Z"), java.time.ZoneOffset.UTC);
        long cutoff = clock.millis() - java.time.Duration.ofDays(7).toMillis();
        var parser = GmailImportPass.parser("jooble");
        var store = mock(JdbcEmailAlertStore.class);
        var result = new JdbcEmailAlertStore.ProcessingResult(EmailAlertParser.Outcome.PARSED, 1, 1, 0, 0, 0);
        when(store.complete(any(), any())).thenAnswer(call -> {
            assertThat(call.<EmailAlertParser.CompletedAlert>getArgument(1).leads())
                    .extracting(EmailAlertParser.Lead::externalId).containsExactly("42");
            return new JdbcEmailAlertStore.Completion(true, result);
        });
        var importer = new GmailAlertImporter(new GmailReadOnlyClient(builder.build(), clock), store);
        var token = tokenFile(SCOPE);
        var cursor = temp.resolve("cursor");
        String list = BASE + "/messages?labelIds=Label_1&q=from%3Asubscribe%40pl.jooble.org+newer_than%3A7d"
                + "&maxResults=25&fields=messages%28id%29%2CnextPageToken%2CresultSizeEstimate";
        expectRefresh();
        get(LABELS_URL, LABELS);
        get(list, """
                {"messages":[{"id":"fresh"},{"id":"old"},{"id":"unknown"}]}
                """);
        for (String id : List.of("fresh", "old", "unknown")) {
            var message = json.createObjectNode().put("id", id);
            if (!id.equals("unknown")) message.put("internalDate", Long.toString(id.equals("fresh") ? cutoff : cutoff - 1));
            message.putArray("labelIds").add("Label_1");
            message.set("payload", multipart("subscribe@pl.jooble.org",
                    html("<a id='job-card-link' href='https://pl.jooble.org/away/99'><h2>AMP</h2></a>").put("mimeType", "text/x-amp-html"),
                    html("<a id='job-card-link' href='https://pl.jooble.org/away/42'><h2>Java</h2></a>")).put("mimeType", "multipart/alternative"));
            get(BASE + "/messages/" + id + "?format=full&fields=id%2ClabelIds%2Cpayload%2CinternalDate", message.toString());
        }
        expectRefresh();
        get(LABELS_URL, LABELS);
        get(list, "{\"messages\":[{\"id\":\"fresh\"}]}");
        assertThat(GmailImportPass.importOnce(importer, parser, token, "synthetic", cursor).rejected()).isEqualTo(2);
        assertThat(temp.resolve("cursor.jooble_gmail.lock")).exists();
        when(store.findProcessed(JdbcEmailAlertStore.MessageKey.forGmail("synthetic", "fresh", 1, "jooble_gmail")))
                .thenReturn(java.util.Optional.of(result));
        assertThat(GmailImportPass.importOnce(importer, parser, token, "synthetic", cursor).alreadyProcessed()).isOne();
        server.verify();
    }

    private Path tokenFile(String scope) throws Exception {
        ObjectNode token = json.createObjectNode().put("client_id", "synthetic-client")
                .put("client_secret", "synthetic-secret").put("refresh_token", "synthetic-refresh")
                .put("token", "stale-access").put("token_uri", "https://example.test/never-contact");
        token.putArray("scopes").add(scope);
        return Files.writeString(temp.resolve("token.json"), json.writeValueAsString(token));
    }

    private void expectRefresh() {
        server.expect(requestTo("https://oauth2.googleapis.com/token")).andExpect(method(HttpMethod.POST))
                .andExpect(content().string(containsString("grant_type=refresh_token")))
                .andExpect(content().string(containsString("refresh_token=synthetic-refresh")))
                .andExpect(content().string(containsString("client_id=synthetic-client")))
                .andExpect(content().string(containsString("client_secret=synthetic-secret")))
                .andRespond(withSuccess("{\"access_token\":\"" + TOKEN + "\",\"token_type\":\"Bearer\"}", MediaType.APPLICATION_JSON));
    }

    private void get(String url, String body) {
        server.expect(requestTo(url)).andExpect(method(HttpMethod.GET))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer " + TOKEN))
                .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
    }

    private void getMessage(String id, String label, ObjectNode payload) {
        var message = json.createObjectNode().put("id", id);
        message.putArray("labelIds").add(label);
        message.set("payload", payload);
        get(BASE + "/messages/" + id + "?format=full&fields=id%2ClabelIds%2Cpayload%2CinternalDate", message.toString());
    }

    private ObjectNode multipart(String sender, ObjectNode... children) {
        var part = json.createObjectNode().put("mimeType", "multipart/mixed");
        part.putArray("headers").addObject().put("name", "From").put("value", sender);
        var parts = part.putArray("parts");
        for (var child : children) parts.add(child);
        return part;
    }

    private ObjectNode html(String content) {
        var part = json.createObjectNode().put("mimeType", "text/html");
        part.putArray("headers").addObject().put("name", "Content-Type").put("value", "text/html; charset=UTF-8");
        part.putObject("body").put("data", Base64.getUrlEncoder().withoutPadding()
                .encodeToString(content.getBytes(StandardCharsets.UTF_8)));
        return part;
    }

    private ObjectNode attachedHtml() {
        return html(HTML).put("filename", "synthetic.html");
    }
}
