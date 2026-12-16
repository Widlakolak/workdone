package com.workdone.backend.joboffer.ingestion.email;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.workdone.backend.joboffer.storage.JdbcEmailAlertStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class GmailReadOnlyClientTest {
    private static final String BASE = "https://gmail.googleapis.com/gmail/v1/users/me";
    private static final String SCOPE = "https://www.googleapis.com/auth/gmail.readonly";
    private static final String LABELS_URL = BASE + "/labels?fields=labels%28id%2Cname%29";
    private static final String LIST_URL = BASE + "/messages?labelIds=Label_1&q=from%3Adonotreply%40jobalert.indeed.com"
            + "&maxResults=5&fields=messages%28id%29%2CnextPageToken";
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
        get(BASE + "/messages?labelIds=Label_1&q=from%3Adonotreply%40jobalert.indeed.com&maxResults=5&fields=messages%28id%29%2CnextPageToken", """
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
        get(BASE + "/messages?labelIds=Label_1&q=from%3Adonotreply%40jobalert.indeed.com&maxResults=3&fields=messages%28id%29%2CnextPageToken",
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
    void reportsInvalidJsonAsResponseValidationFailure() throws Exception {
        expectRefresh();
        get(LABELS_URL, LABELS);
        get(LIST_URL, "invalid JSON with synthetic private data");

        assertThatThrownBy(() -> client.probe(tokenFile(SCOPE), 5))
                .isInstanceOfSatisfying(GmailReadOnlyClient.Failure.class,
                        failure -> assertReport(failure, "LIST_INVALID_RESPONSE", null));
        server.verify();
    }

    @Test
    void reportsRepeatedPageTokenWithoutExposingItsValue() throws Exception {
        expectRefresh();
        get(LABELS_URL, LABELS);
        get(LIST_URL, "{\"nextPageToken\":\"private-page-token\"}");
        get(LIST_URL + "&pageToken=private-page-token", "{\"nextPageToken\":\"private-page-token\"}");
        var importer = new GmailAlertImporter(client, mock(JdbcEmailAlertStore.class));

        assertThatThrownBy(() -> importer.run(new IndeedJobAlertParser(), tokenFile(SCOPE), "synthetic", null))
                .isInstanceOfSatisfying(GmailReadOnlyClient.Failure.class,
                        failure -> assertReport(failure, "REPEATED_PAGE_TOKEN", null));
        server.verify();
    }

    private static void assertReport(GmailReadOnlyClient.Failure failure, String code, Integer status) {
        String newline = System.lineSeparator();
        assertThat(failure).hasMessage(code).hasNoCause();
        assertThat(GmailAlertImport.gmailErrorReport(failure)).isEqualTo("gmailErrors=1" + newline
                + "gmailErrorCode=" + code + (status == null ? "" : newline + "gmailHttpStatus=" + status));
    }

    @Test
    void rejectsMalformedMessageIdBeforeBuildingRequest() throws Exception {
        expectRefresh();
        get(BASE + "/labels?fields=labels%28id%2Cname%29", "{\"labels\":[{\"id\":\"Label_1\",\"name\":\"WorkDone/Oferty\"}]}");
        get(BASE + "/messages?labelIds=Label_1&q=from%3Adonotreply%40jobalert.indeed.com&maxResults=5&fields=messages%28id%29%2CnextPageToken",
                "{\"messages\":[{\"id\":\"../other?unsafe\"}]}");
        assertThatThrownBy(() -> client.probe(tokenFile(SCOPE), 5)).hasMessage("INVALID_ID");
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
        get(BASE + "/messages/" + id + "?format=full&fields=id%2ClabelIds%2Cpayload", message.toString());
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
