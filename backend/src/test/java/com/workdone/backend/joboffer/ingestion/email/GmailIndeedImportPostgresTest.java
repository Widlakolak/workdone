package com.workdone.backend.joboffer.ingestion.email;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.workdone.backend.joboffer.storage.JdbcEmailAlertStore;
import com.workdone.backend.joboffer.storage.JdbcEmailAlertStore.MessageKey;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.UUID;

import static com.workdone.backend.joboffer.ingestion.email.IndeedJobAlertParser.Outcome.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

@Tag("gmail-postgres")
class GmailIndeedImportPostgresTest {
    private static final String DATABASE = "gmail_import_" + UUID.randomUUID().toString().replace("-", "");
    private static final JdbcTemplate ADMIN = new JdbcTemplate(source("postgres"));
    private static final String GMAIL = "https://gmail.googleapis.com/gmail/v1/users/me";
    private static final String MAILBOX = "fixture-inbox";
    private static final String SENDER = "donotreply@jobalert.indeed.com";
    private static final String JOB = "0123456789abcdef";
    private static final String HTML = """
            <h2><a class="strong-text-link" href="https://pl.indeed.com/viewjob?jk=0123456789abcdef">Java</a></h2>
            """;

    private static AnnotationConfigApplicationContext database;
    private static JdbcTemplate jdbc;
    private static JdbcEmailAlertStore alerts;
    private static boolean databaseCreated;

    @TempDir Path temp;
    private Path tokenFile;
    private Path cursorFile;
    private final ObjectMapper json = new ObjectMapper();
    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer gmail = MockRestServiceServer.bindTo(builder).build();

    @BeforeAll
    static void prepare() {
        ADMIN.execute("CREATE DATABASE " + DATABASE);
        databaseCreated = true;
        var source = source(DATABASE);
        GmailIndeedImport.prepareDatabase(source);
        database = GmailIndeedImport.openContext(source);
        jdbc = database.getBean(JdbcTemplate.class);
        alerts = database.getBean(JdbcEmailAlertStore.class);
    }

    @AfterAll
    static void removeDatabase() {
        if (database != null) database.close();
        if (databaseCreated) ADMIN.execute("DROP DATABASE " + DATABASE);
    }

    @BeforeEach
    void start() throws IOException {
        jdbc.execute("TRUNCATE email_alert_message, email_alert_lead");
        tokenFile = Files.writeString(temp.resolve("token.json"), """
                {"client_id":"fixture","client_secret":"fixture","refresh_token":"fixture",
                 "scopes":["https://www.googleapis.com/auth/gmail.readonly"]}
                """);
        cursorFile = temp.resolve("cursor");
    }

    @Test
    void importsTerminalOutcomesAndSkipsAllBodiesOnReplay() throws IOException {
        openMailbox();
        list(null, null, "parsed", "empty", "plain");
        body("parsed", SENDER, "text/html", HTML);
        body("empty", SENDER, "text/html", "<p>Other template</p>");
        body("plain", SENDER, "text/plain", "Unstructured alert");

        assertThat(run()).isEqualTo(new GmailIndeedImporter.Report(1, 3, 0, 3, 0, 0, 1, 1, 1, 1, 1, 0, 0, 0, 0, 0));
        assertThat(alerts.findProcessed(key("parsed")).orElseThrow().outcome()).isEqualTo(PARSED);
        assertThat(alerts.findProcessed(key("empty")).orElseThrow().outcome()).isEqualTo(NO_LEADS);
        assertThat(alerts.findProcessed(key("plain")).orElseThrow().outcome()).isEqualTo(UNSUPPORTED_MIME);
        assertThat(jdbc.queryForObject("SELECT state FROM email_alert_lead WHERE external_id=?", String.class, JOB))
                .isEqualTo("UNVERIFIED_INCOMPLETE");

        openMailbox();
        list(null, null, "parsed", "empty", "plain");
        assertThat(run()).isEqualTo(new GmailIndeedImporter.Report(1, 3, 3, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0));
    }

    @Test
    void continuesPastProcessedPagesAndResumesAfterScanLimit() throws IOException {
        openMailbox();
        String page = null;
        var empty = new IndeedJobAlertParser().parseCompleted(SENDER, "<p>Empty</p>").orElseThrow();
        for (int i = 0; i < GmailIndeedImporter.MAX_PAGES; i++) {
            String id = "processed-" + i;
            String next = "page&offset=" + (i + 1);
            alerts.complete(key(id), empty);
            list(page, next, id);
            page = next;
        }

        var first = run();
        assertThat(first.pages()).isEqualTo(10);
        assertThat(first.alreadyProcessed()).isEqualTo(10);
        assertThat(first.bodyFetches()).isZero();
        assertThat(first.scanLimitReached()).isOne();
        assertThat(cursorFile).exists();

        openMailbox();
        list(page, null, "older");
        body("older", SENDER, "text/html", HTML);
        assertThat(run().inserted()).isOne();
        assertThat(cursorFile).doesNotExist();
    }

    @Test
    void enforcesFiveFetchesAndResumesAnUnfinishedPage() throws IOException {
        openMailbox();
        list(null, "older", "one", "two", "three", "four");
        for (String id : new String[]{"one", "two", "three", "four"}) body(id, SENDER, "text/html", HTML);
        list("older", null, "five", "six");
        body("five", SENDER, "text/html", HTML);

        var first = run();
        assertThat(first.bodyFetches()).isEqualTo(5);
        assertThat(first.bodyLimitReached()).isOne();
        assertThat(first.duplicates()).isEqualTo(4);
        assertThat(alerts.findProcessed(key("six"))).isEmpty();

        openMailbox();
        list("older", null, "five", "six");
        body("six", SENDER, "text/html", HTML);
        var second = run();
        assertThat(second.bodyFetches()).isOne();
        assertThat(second.alreadyProcessed()).isOne();
        assertThat(second.duplicates()).isOne();
        assertThat(cursorFile).doesNotExist();
    }

    @Test
    void fetchFailureAndRejectedSenderRemainRetryable() throws IOException {
        openMailbox();
        list(null, null, "failed", "rejected", "valid");
        gmail.expect(requestTo(messageUrl("failed"))).andExpect(method(HttpMethod.GET))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE).body("synthetic private data"));
        body("rejected", "other@example.test", "text/html", HTML);
        body("valid", SENDER, "text/html", HTML);

        var first = run();
        assertThat(first.bodyFetches()).isEqualTo(3);
        assertThat(first.fetchErrors()).isOne();
        assertThat(first.rejected()).isOne();
        assertThat(first.inserted()).isOne();
        assertThat(alerts.findProcessed(key("failed"))).isEmpty();
        assertThat(alerts.findProcessed(key("rejected"))).isEmpty();

        openMailbox();
        list(null, null, "failed", "rejected", "valid");
        body("failed", SENDER, "text/html", HTML);
        body("rejected", SENDER, "text/html", HTML);
        assertThat(run().duplicates()).isEqualTo(2);
    }

    @Test
    void rollsBackLeadAndMessageOnCompletionFailureThenRetries() throws IOException {
        jdbc.execute("ALTER TABLE email_alert_message ADD CONSTRAINT fixture_fail CHECK (mailbox_key <> 'fixture-inbox')");
        try {
            openMailbox();
            list(null, null, "retry");
            body("retry", SENDER, "text/html", HTML);
            assertThatThrownBy(this::run).isInstanceOf(DataIntegrityViolationException.class);
            gmail.verify();
            assertThat(alerts.findProcessed(key("retry"))).isEmpty();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM email_alert_lead", Long.class)).isZero();
        } finally {
            jdbc.execute("ALTER TABLE email_alert_message DROP CONSTRAINT fixture_fail");
        }
        openMailbox();
        list(null, null, "retry");
        body("retry", SENDER, "text/html", HTML);
        assertThat(run().inserted()).isOne();
        assertThat(alerts.findProcessed(key("retry"))).isPresent();
    }

    private GmailIndeedImporter.Report run() throws IOException {
        var importer = new GmailIndeedImporter(new GmailReadOnlyClient(builder.build()), alerts);
        var report = GmailIndeedImport.importOnce(importer, tokenFile, MAILBOX, cursorFile);
        gmail.verify();
        return report;
    }

    private void openMailbox() {
        gmail.reset();
        gmail.expect(requestTo("https://oauth2.googleapis.com/token")).andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("""
                        {"access_token":"fixture","token_type":"Bearer"}
                        """, MediaType.APPLICATION_JSON));
        get(GMAIL + "/labels?fields=labels%28id%2Cname%29", """
                {"labels":[{"id":"Label_fixture","name":"WorkDone/Oferty"}]}
                """);
    }

    private void list(String token, String next, String... ids) {
        String url = GMAIL + "/messages?labelIds=Label_fixture&q=from%3Adonotreply%40jobalert.indeed.com"
                + "&maxResults=5&fields=messages%28id%29%2CnextPageToken";
        if (token != null) url += "&pageToken=" + URLEncoder.encode(token, StandardCharsets.UTF_8);
        var page = json.createObjectNode();
        var messages = page.putArray("messages");
        for (String id : ids) messages.addObject().put("id", id);
        if (next != null) page.put("nextPageToken", next);
        get(url, page.toString());
    }

    private void body(String id, String sender, String type, String content) {
        var message = json.createObjectNode().put("id", id);
        message.putArray("labelIds").add("Label_fixture");
        var payload = message.putObject("payload").put("mimeType", type);
        payload.putArray("headers").addObject().put("name", "From").put("value", sender);
        payload.putObject("body").put("data", Base64.getUrlEncoder().withoutPadding()
                .encodeToString(content.getBytes(StandardCharsets.UTF_8)));
        get(messageUrl(id), message.toString());
    }

    private void get(String url, String body) {
        gmail.expect(requestTo(url)).andExpect(method(HttpMethod.GET))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer fixture"))
                .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
    }

    private static String messageUrl(String id) { return GMAIL + "/messages/" + id + "?format=full&fields=id%2ClabelIds%2Cpayload"; }

    private static MessageKey key(String id) { return MessageKey.forGmail(MAILBOX, id, IndeedJobAlertParser.VERSION); }

    private static DriverManagerDataSource source(String db) {
        return new DriverManagerDataSource("jdbc:postgresql://127.0.0.1:55439/" + db, "postgres", "fixture");
    }
}
