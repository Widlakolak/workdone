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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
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
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;
import java.util.stream.IntStream;

import static com.workdone.backend.joboffer.ingestion.email.EmailAlertParser.Outcome.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

@Tag("gmail-postgres")
class GmailAlertImportPostgresTest {
    private static final String DATABASE = "gmail_import_" + UUID.randomUUID().toString().replace("-", "");
    private static final JdbcTemplate ADMIN = new JdbcTemplate(source("postgres"));
    private static final String GMAIL = "https://gmail.googleapis.com/gmail/v1/users/me";
    private static final String MAILBOX = "fixture-inbox";
    private static final String SENDER = "donotreply@jobalert.indeed.com";
    private static final String JOB = "0123456789abcdef";
    private static final String HTML = """
            <h2><a class="strong-text-link" href="https://pl.indeed.com/viewjob?jk=0123456789abcdef">Java</a></h2>
            """;
    private static final String LINKEDIN_JOB = "1234567890123456";
    private static final String LINKEDIN_SENDER = "jobs-noreply@linkedin.com";
    private static final String LINKEDIN_HTML = """
            <div data-test-id="job-card">
              <a class="font-bold text-md leading-regular text-system-blue-50"
                 href="https://www.linkedin.com/comm/jobs/view/%s?trackingId=fixture">Java Engineer</a>
              <a href="https://www.linkedin.com/comm/jobs/view/%s">Zobacz ofertę</a>
              <a href="https://www.linkedin.com/comm/jobs/view/%s">Więcej informacji</a>
              <p class="text-system-gray-100 text-sm">Example Co · Warsaw</p>
            </div>
            """.formatted(LINKEDIN_JOB, LINKEDIN_JOB, LINKEDIN_JOB);
    private static final EmailAlertParser INDEED = new IndeedJobAlertParser();
    private static final EmailAlertParser LINKEDIN = new LinkedInJobAlertParser();
    private static final EmailAlertParser NO_FLUFF_JOBS = new NoFluffJobsAlertParser();
    private static final String NO_FLUFF_JOBS_SENDER = "notifications@nofluffjobs.com";
    private static final EmailAlertParser JUST_JOIN_IT = new JustJoinItAlertParser();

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
        org.flywaydb.core.Flyway.configure().dataSource(source).target("29").load().migrate();
        var legacy = new JdbcTemplate(source);
        legacy.update("""
                INSERT INTO email_alert_message(mailbox_key, message_id_sha256, parser_version, outcome,
                    lead_count, inserted_count, duplicate_count, existing_offer_count, conflict_count)
                VALUES ('legacy', repeat('a',64), 1, 'NO_LEADS', 0,0,0,0,0)
                """);
        GmailAlertImport.prepareDatabase(source);
        assertThat(legacy.queryForObject("""
                SELECT messages FROM gmail_import_stats WHERE provider_namespace IS NULL AND no_leads_format IS NULL
                """, Long.class)).isOne();
        legacy.update("DELETE FROM email_alert_message WHERE mailbox_key='legacy'");
        database = GmailAlertImport.openContext(source);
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
        jdbc.execute("TRUNCATE gmail_notification, nfj_lead_handoff, email_alert_observation, email_alert_message, email_alert_lead");
        tokenFile = Files.writeString(temp.resolve("token.json"), """
                {"client_id":"fixture","client_secret":"fixture","refresh_token":"fixture",
                 "scopes":["https://www.googleapis.com/auth/gmail.readonly"]}
                """);
        cursorFile = temp.resolve("cursor");
    }

    @Test
    void fillsMissingMetadataDespiteTitleChangeAndPreservesObservationOnReplay() {
        String identity = "https://www.linkedin.com/jobs/view/" + LINKEDIN_JOB;
        jdbc.update("""
                INSERT INTO email_alert_lead (provider_namespace, external_id, canonical_url, title)
                VALUES ('linkedin', ?, ?, 'A')
                """, LINKEDIN_JOB, identity);
        var key = key(LINKEDIN, "title-change");
        var alert = LINKEDIN.parseCompleted(LINKEDIN_SENDER,
                LINKEDIN_HTML.replace("Java Engineer", "B").replace("Example Co", "Firma").replace("Warsaw", "Warszawa")).orElseThrow();

        assertThat(alerts.complete(key, alert).newlyProcessed()).isTrue();
        String leadQuery = "SELECT * FROM email_alert_lead";
        String messageQuery = "SELECT * FROM email_alert_message";
        String observationQuery = "SELECT * FROM email_alert_observation";
        var lead = jdbc.queryForMap(leadQuery);
        var message = jdbc.queryForMap(messageQuery);
        var observation = jdbc.queryForMap(observationQuery);
        assertThat(lead).containsEntry("title", "A").containsEntry("company", "Firma")
                .containsEntry("location", "Warszawa").containsEntry("canonical_url", identity);
        assertThat(message).containsEntry("title_change_count", 1).containsEntry("conflict_count", 1)
                .containsEntry("identity_conflict_count", 0);
        assertThat(observation).containsEntry("external_id", LINKEDIN_JOB)
                .containsEntry("message_id_sha256", key.messageIdSha256());

        assertThat(alerts.complete(key, alert).newlyProcessed()).isFalse();
        assertThat(jdbc.queryForMap(leadQuery)).isEqualTo(lead);
        assertThat(jdbc.queryForMap(messageQuery)).isEqualTo(message);
        assertThat(jdbc.queryForMap(observationQuery)).isEqualTo(observation);
    }

    @Test
    void reportsRejectedCardsAndMetadataChangesWithoutCountingReasonsAsLeads() throws IOException {
        openMailbox();
        list(null, null, "original", "changed", "ambiguous");
        body("original", SENDER, "text/html", HTML);
        String changed = HTML.replace(">Java<", ">Kotlin<");
        body("changed", SENDER, "text/html", changed);
        body("ambiguous", SENDER, "text/html", HTML + changed + HTML);
        var report = run();
        assertThat(report.leadOccurrences()).isEqualTo(2);
        assertThat(report.inserted()).isOne();
        assertThat(report.conflicts()).isOne();
        assertThat(report.noLeads()).isOne();
        assertThat(report.reasons()).isEqualTo(new JdbcEmailAlertStore.ConflictCounts(0, 1, 0, 0, 1));
        assertThat(alerts.findProcessed(key("ambiguous")).orElseThrow().reasons().internal()).isOne();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM email_alert_observation", Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT title FROM email_alert_lead", String.class)).isEqualTo("Java");
    }

    @Test
    void isolatesOAuthNetworkAndQueryErrorsAndStoresUtf8() throws IOException {
        gmail.expect(requestTo("https://oauth2.googleapis.com/token")).andRespond(withBadRequest());
        gmail.expect(requestTo("https://oauth2.googleapis.com/token")).andRespond(withException(new IOException()));
        expectMailbox();
        Path cursor = temp.resolve("cursor.nofluffjobs");
        String saved = "nofluffjobs:" + MAILBOX + ":" + NO_FLUFF_JOBS.version() + "\nv2\nresume";
        Files.writeString(cursor, saved);
        gmail.expect(requestTo(listUrl(NO_FLUFF_JOBS, "resume"))).andRespond(withBadRequest()
                .body("{\"error\":{\"message\":\"Invalid query\"}}"));
        expectMailbox();
        listFor(LINKEDIN, null, null, "utf8");
        String polish = "Łódź, łódzkie ąćęłńóśźż ĄĆĘŁŃÓŚŹŻ";
        body("utf8", LINKEDIN_SENDER, "text/html", LINKEDIN_HTML.replace("Warsaw", polish));

        var scheduler = new GmailImportScheduler(builder, alerts, Clock.systemUTC(), "indeed,justjoinit,nofluffjobs,linkedin",
                tokenFile.toString(), cursorFile.toString(), MAILBOX, "-", "UTC");
        scheduler.importSources();
        gmail.verify();
        assertThat(jdbc.queryForObject("SELECT location FROM email_alert_lead WHERE state='UNVERIFIED_INCOMPLETE'",
                String.class)).isEqualTo(polish);
        assertThat(Files.readString(cursor)).isEqualTo(saved);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM email_alert_message", Integer.class)).isOne();
    }

    @Test
    void preservesSavedTokenOnRefreshNetworkOrFreshContinuationFailure() throws IOException {
        String saved = MAILBOX + ":" + INDEED.version() + "\nv2\nresume";
        Files.writeString(cursorFile, saved);
        gmail.expect(requestTo("https://oauth2.googleapis.com/token")).andRespond(withBadRequest()
                .body("{\"error\":{\"message\":\"Invalid page token\"}}"));
        assertThatThrownBy(this::run).hasMessage("REFRESH_HTTP_4XX");
        gmail.verify();
        assertThat(Files.readString(cursorFile)).isEqualTo(saved);

        openMailbox();
        gmail.expect(requestTo(listUrl(INDEED, "resume"))).andRespond(withException(new IOException()));
        assertThatThrownBy(this::run).isInstanceOf(GmailReadOnlyClient.Failure.class);
        gmail.verify();
        assertThat(Files.readString(cursorFile)).isEqualTo(saved);

        openMailbox();
        list("resume", "fresh");
        gmail.expect(requestTo(listUrl(INDEED, "fresh"))).andRespond(withBadRequest()
                .body("{\"error\":{\"message\":\"Invalid page token\"}}"));
        assertThatThrownBy(this::run).hasMessage("LIST_HTTP_4XX");
        gmail.verify();
        assertThat(Files.readString(cursorFile)).isEqualTo(saved);
    }

    @Test
    void rejectedSavedTokenResetsOnlyItsSourceAndReplaysThroughV25() throws IOException {
        openMailbox();
        list(null, "second", "old");
        body("old", SENDER, "text/html", HTML);
        list("second", "stale");
        assertThat(run().inserted()).isOne();
        Path other = Files.writeString(temp.resolve("cursor.linkedin"), "untouched");

        openMailbox();
        gmail.expect(requestTo(listUrl(INDEED, "stale"))).andRespond(withBadRequest()
                .body("{\"error\":{\"message\":\"Invalid page token\"}}"));
        assertThatThrownBy(this::run).hasMessage("SAVED_PAGE_TOKEN_REJECTED");
        gmail.verify();
        assertThat(Files.readString(cursorFile)).isEqualTo(MAILBOX + ":" + INDEED.version() + "\nv3\n0\n");
        assertThat(Files.readString(other)).isEqualTo("untouched");

        openMailbox();
        list(null, null, "old", "new");
        body("new", SENDER, "text/html", HTML);
        var resumed = run();
        assertThat(resumed.alreadyProcessed()).isOne();
        assertThat(resumed.bodyFetches()).isOne();
        assertThat(resumed.duplicates()).isOne();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM email_alert_lead", Integer.class)).isOne();
    }

    @ParameterizedTest
    @CsvSource({"list,120,120", "body,'Wed, 01 Jan 2025 00:02:00 GMT',120",
            "list,,600", "body,invalid,600", "list,0,0"})
    void rateLimitStopsMailboxUntilNextEligibleTick(String stage, String header, long delay) throws IOException {
        var clock = org.mockito.Mockito.mock(Clock.class);
        Instant start = Instant.parse("2025-01-01T00:00:00Z");
        org.mockito.Mockito.when(clock.instant()).thenReturn(start);
        var scheduler = new GmailImportScheduler(builder, alerts, clock, "indeed,linkedin",
                tokenFile.toString(), cursorFile.toString(), MAILBOX, "0 */10 * * * *", "UTC");
        String saved = MAILBOX + ":" + INDEED.version() + "\nv2\nresume";
        Files.writeString(cursorFile, saved);
        openMailbox();
        var failure = withStatus(HttpStatus.TOO_MANY_REQUESTS);
        if (header != null) failure.header("Retry-After", header);
        if ("list".equals(stage)) {
            gmail.expect(requestTo(listUrl(INDEED, "resume"))).andRespond(failure);
        } else {
            list("resume", null, "limited", "skip");
            gmail.expect(requestTo(messageUrl("limited"))).andRespond(failure);
        }
        scheduler.importSources();
        gmail.verify();
        assertThat(Files.readString(cursorFile)).isEqualTo(saved);
        assertThat(temp.resolve("cursor.linkedin.lock")).doesNotExist();
        if (delay > 0) {
            org.mockito.Mockito.when(clock.instant()).thenReturn(start.plusSeconds(delay - 1));
            assertThat(scheduler.submit()).isEqualTo(GmailImportScheduler.Submission.RETRY_LATER);
            scheduler.importSources();
            gmail.verify();
        }
        org.mockito.Mockito.when(clock.instant()).thenReturn(start.plusSeconds(delay));
        openMailbox();
        list("resume", null);
        expectMailbox();
        listFor(LINKEDIN, null, null);
        scheduler.importSources();
        gmail.verify();
        assertThat(cursorFile).doesNotExist();
    }

    @Test
    void skipsLockedSourceAndResumesFromDiskOnNewScheduler() throws IOException {
        Files.writeString(cursorFile, MAILBOX + ":" + INDEED.version() + "\nv2\nresume");
        try (var channel = java.nio.channels.FileChannel.open(temp.resolve("cursor.lock"),
                java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.WRITE);
             var lock = channel.lock()) {
            new GmailImportScheduler(builder, alerts, Clock.systemUTC(), "indeed",
                    tokenFile.toString(), cursorFile.toString(), MAILBOX, "-", "UTC")
                    .importSources();
            gmail.verify();
        }
        openMailbox();
        list("resume", null, "resumed");
        body("resumed", SENDER, "text/html", HTML);
        new GmailImportScheduler(builder, alerts, Clock.systemUTC(), "indeed",
                tokenFile.toString(), cursorFile.toString(), MAILBOX, "-", "UTC")
                .importSources();
        gmail.verify();
        assertThat(cursorFile).doesNotExist();
        assertThat(alerts.findProcessed(key("resumed"))).isPresent();
    }

    @Test
    void separatesFormatsVersionsAndNamespaces() throws IOException {
        openMailbox();
        list(null, null, "card", "unknown");
        body("card", SENDER, "text/html", HTML.replace(JOB, "bad"));
        body("unknown", SENDER, "text/html", "<p>Other</p>");
        var metrics = run().metrics();
        assertThat(metrics.processed()).isEqualTo(2);
        assertThat(metrics.apiAttempts()).isEqualTo(4);
        assertThat(metrics.noLeadsFormats()).containsEntry(EmailAlertParser.Format.INDEED_TITLE, 1)
                .containsEntry(EmailAlertParser.Format.UNKNOWN, 1);
        var empty = INDEED.parseCompleted(SENDER, "<p>Other</p>").orElseThrow();
        alerts.complete(MessageKey.forGmail(MAILBOX, "unknown", 2), empty);
        alerts.complete(key(LINKEDIN, "unknown"), LINKEDIN.parseCompleted(LINKEDIN_SENDER, "").orElseThrow());
        assertThat(jdbc.queryForList("""
                SELECT provider_namespace || ':' || parser_version || ':' || no_leads_format || ':' || messages
                FROM gmail_import_stats WHERE outcome='NO_LEADS'
                """, String.class)).containsExactlyInAnyOrder("indeed:1:INDEED_TITLE:1", "indeed:1:UNKNOWN:1",
                "indeed:2:UNKNOWN:1", "linkedin:3:UNKNOWN:1");
    }

    @Test
    void distinguishesKnownPendingMessagesFromUnseenEstimate() throws IOException {
        openMailbox();
        get(listUrl(INDEED, null), """
                {"messages":[{"id":"a"},{"id":"b"},{"id":"c"},{"id":"d"},{"id":"e"},{"id":"f"},{"id":"g"}],
                 "nextPageToken":"next","resultSizeEstimate":19}
                """);
        for (String id : new String[]{"a","b","c","d","e"}) body(id, SENDER, "text/html", HTML);
        var metrics = run().metrics();
        assertThat(metrics.pendingOnPage()).isEqualTo(2);
        assertThat(metrics.unseenEstimate()).isEqualTo(12);
        assertThat(metrics.backlog()).isNull();
        assertThat(metrics.apiAttempts()).isEqualTo(7);
    }

    @Test
    void countsHttpAttemptsOnInterruptedScan() throws IOException {
        openMailbox();
        list(null, null, "first", "remaining");
        body("first", SENDER, "text/html", HTML);
        gmail.expect(requestTo(messageUrl("remaining"))).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));
        var importer = new GmailAlertImporter(new GmailReadOnlyClient(builder.build()), alerts);
        var counts = new GmailAlertImporter.Counts();
        assertThatThrownBy(() -> importer.run(INDEED, tokenFile, MAILBOX, GmailAlertImporter.Cursor.START, counts))
                .isInstanceOf(GmailReadOnlyClient.Failure.class);
        gmail.verify();
        var metrics = counts.report(INDEED, null).metrics();
        assertThat(metrics.apiAttempts()).isEqualTo(4);
        assertThat(metrics.refreshAttempts()).isOne();
        assertThat(metrics.responses429()).isOne();
        assertThat(metrics.fullScanMs()).isNull();
        assertThat(metrics.processed()).isOne();
        assertThat(alerts.findProcessed(key("first"))).isPresent();
    }

    @Test
    void importsTerminalOutcomesAndSkipsAllBodiesOnReplay() throws IOException {
        openMailbox();
        list(null, null, "parsed", "empty", "plain");
        body("parsed", SENDER, "text/html", HTML);
        body("empty", SENDER, "text/html", "<p>Other template</p>");
        body("plain", SENDER, "text/plain", "Unstructured alert");

        assertThat(run()).usingRecursiveComparison().ignoringFields("metrics").isEqualTo(new GmailAlertImporter.Report(1, 3, 0, 3, 0, 0, 1, 1, 1, 1, 1, 0, 0, 0, 0, 0, JdbcEmailAlertStore.ConflictCounts.NONE, null));
        assertThat(alerts.findProcessed(key("parsed")).orElseThrow().outcome()).isEqualTo(PARSED);
        assertThat(alerts.findProcessed(key("empty")).orElseThrow().outcome()).isEqualTo(NO_LEADS);
        assertThat(alerts.findProcessed(key("plain")).orElseThrow().outcome()).isEqualTo(UNSUPPORTED_MIME);
        assertThat(jdbc.queryForObject("SELECT state FROM email_alert_lead WHERE external_id=?", String.class, JOB))
                .isEqualTo("UNVERIFIED_INCOMPLETE");

        openMailbox();
        list(null, null, "parsed", "empty", "plain");
        assertThat(run()).usingRecursiveComparison().ignoringFields("metrics").isEqualTo(new GmailAlertImporter.Report(1, 3, 3, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, JdbcEmailAlertStore.ConflictCounts.NONE, null));
    }

    @Test
    void importsLinkedInAndPreservesLegacyIndeedRowsWithTheSameExternalId() throws IOException {
        var legacy = MessageKey.forGmail(MAILBOX, "legacy-indeed", 1);
        jdbc.update("""
                INSERT INTO email_alert_message
                    (mailbox_key, message_id_sha256, parser_version, outcome, lead_count, inserted_count,
                     duplicate_count, existing_offer_count, conflict_count)
                VALUES (?, ?, 1, 'PARSED', 1, 1, 0, 0, 0)
                """, MAILBOX, legacy.messageIdSha256());
        jdbc.update("""
                INSERT INTO email_alert_lead (provider_namespace, external_id, canonical_url, title)
                VALUES ('indeed', ?, ?, 'Legacy Indeed lead')
                """, LINKEDIN_JOB, "https://pl.indeed.com/viewjob?jk=" + LINKEDIN_JOB);
        String legacyLeadQuery = "SELECT * FROM email_alert_lead WHERE provider_namespace='indeed'";
        String legacyMessageQuery = "SELECT * FROM email_alert_message WHERE message_id_sha256=?";
        var legacyLead = jdbc.queryForMap(legacyLeadQuery);
        var legacyMessage = jdbc.queryForMap(legacyMessageQuery, legacy.messageIdSha256());

        openMailbox();
        listFor(LINKEDIN, null, null, "linkedin-first", "linkedin-repeat", "wrong-indeed", "lookalike");
        body("linkedin-first", "LinkedIn Jobs <JOBS-NOREPLY@LINKEDIN.COM>", "text/html", LINKEDIN_HTML);
        body("linkedin-repeat", "jobalerts-noreply@linkedin.com", "text/html",
                LINKEDIN_HTML.replace("/comm/jobs/view/", "/jobs/view/"));
        body("wrong-indeed", SENDER, "text/html", LINKEDIN_HTML);
        body("lookalike", "LinkedIn Jobs <jobs-noreply@lınkedın.com>", "text/html", LINKEDIN_HTML);
        assertThat(run(LINKEDIN)).usingRecursiveComparison().ignoringFields("metrics").isEqualTo(new GmailAlertImporter.Report(1, 4, 0, 4, 0, 2, 2, 0, 0, 2, 1, 1, 0, 0, 0, 0, JdbcEmailAlertStore.ConflictCounts.NONE, null));
        assertThat(jdbc.queryForMap("""
                SELECT external_id, canonical_url, title, company, location, state
                FROM email_alert_lead WHERE provider_namespace='linkedin'
                """)).containsEntry("external_id", LINKEDIN_JOB)
                .containsEntry("canonical_url", "https://www.linkedin.com/jobs/view/" + LINKEDIN_JOB)
                .containsEntry("title", "Java Engineer").containsEntry("company", "Example Co")
                .containsEntry("location", "Warsaw").containsEntry("state", "UNVERIFIED_INCOMPLETE");
        assertThat(alerts.findProcessed(key(LINKEDIN, "wrong-indeed"))).isEmpty();
        assertThat(alerts.findProcessed(key(LINKEDIN, "lookalike"))).isEmpty();

        openMailbox();
        listFor(LINKEDIN, null, null, "linkedin-first", "linkedin-repeat");
        var replay = run(LINKEDIN);
        assertThat(replay.alreadyProcessed()).isEqualTo(2);
        assertThat(replay.bodyFetches()).isZero();

        openMailbox();
        list(null, null, "legacy-indeed", "wrong-linkedin");
        body("wrong-linkedin", LINKEDIN_SENDER, "text/html", HTML);
        var indeed = run();
        assertThat(indeed.alreadyProcessed()).isOne();
        assertThat(indeed.bodyFetches()).isOne();
        assertThat(indeed.rejected()).isOne();
        assertThat(alerts.findProcessed(key("wrong-linkedin"))).isEmpty();
        assertThat(jdbc.queryForMap(legacyLeadQuery)).isEqualTo(legacyLead);
        assertThat(jdbc.queryForMap(legacyMessageQuery, legacy.messageIdSha256())).isEqualTo(legacyMessage);
    }

    @Test
    void importsNoFluffJobsWithAnIsolatedCursorAndSkipsProcessedBodies() throws IOException {
        var linkedInCursor = temp.resolve("cursor.linkedin");
        var noFluffJobsCursor = temp.resolve("cursor.nofluffjobs");
        var justJoinItCursor = temp.resolve("cursor.justjoinit");
        String indeedState = MAILBOX + ":1\nv2\nindeed-page";
        String linkedInState = "linkedin:" + MAILBOX + ":1\nv2\nlinkedin-page";
        String justJoinItState = "justjoinit:" + MAILBOX + ":1\nv2\njustjoinit-page";
        Files.writeString(cursorFile, indeedState);
        Files.writeString(linkedInCursor, linkedInState);
        Files.writeString(justJoinItCursor, justJoinItState);
        String url = "https://nofluffjobs.com/pl/job/" + LINKEDIN_JOB;
        String recoveredUrl = "https://nofluffjobs.com/pl/job/java-developer-example-lodz";
        String encoded = Base64.getUrlEncoder().withoutPadding()
                .encodeToString((url + "?utm_source=fixture").getBytes(StandardCharsets.UTF_8));
        String trackingHtml = noFluffJobsCard("https://mail-link.nofluffjobs.com/click/fixture/" + encoded + "/signature");
        String directHtml = noFluffJobsCard(url + "?utm_source=fixture#apply");

        jdbc.update("""
                INSERT INTO email_alert_lead (provider_namespace, external_id, canonical_url, title)
                VALUES ('linkedin', ?, ?, 'LinkedIn lead')
                """, LINKEDIN_JOB, "https://www.linkedin.com/jobs/view/" + LINKEDIN_JOB);
        String[] ids = {"nfj-1", "nfj-2", "nfj-3", "nfj-4", "wrong-sender", "nfj-5"};
        var missedV1 = MessageKey.forGmail(MAILBOX, ids[0], 1);
        var parsedV1 = MessageKey.forGmail(MAILBOX, ids[1], 1);
        var historicalMiss = alerts.complete(missedV1,
                NO_FLUFF_JOBS.parseCompleted(NO_FLUFF_JOBS_SENDER, "").orElseThrow()).result();
        var historicalLead = alerts.complete(parsedV1,
                NO_FLUFF_JOBS.parseCompleted(NO_FLUFF_JOBS_SENDER, trackingHtml).orElseThrow()).result();
        assertThat(historicalMiss.outcome()).isEqualTo(NO_LEADS);
        assertThat(historicalLead.insertedCount()).isOne();
        Files.writeString(noFluffJobsCursor, "nofluffjobs:" + MAILBOX + ":1\nv2\nold-page\n"
                + missedV1.messageIdSha256());

        openMailbox();
        listFor(NO_FLUFF_JOBS, null, "nfj-next", ids);
        body(ids[0], NO_FLUFF_JOBS_SENDER, "text/html", noFluffJobsCard(recoveredUrl));
        body(ids[1], NO_FLUFF_JOBS_SENDER, "text/html", directHtml);
        body(ids[2], NO_FLUFF_JOBS_SENDER, "text/html", trackingHtml);
        body(ids[3], NO_FLUFF_JOBS_SENDER, "text/html", directHtml);
        body("wrong-sender", LINKEDIN_SENDER, "text/html", directHtml);
        var first = run(NO_FLUFF_JOBS);
        assertThat(first.inserted()).isOne();
        assertThat(first.duplicates()).isEqualTo(3);
        assertThat(first.rejected()).isOne();
        assertThat(first.bodyFetches()).isEqualTo(5);
        assertThat(first.bodyLimitReached()).isOne();
        var rejectedKey = key(NO_FLUFF_JOBS, "wrong-sender");
        assertThat(Files.readString(noFluffJobsCursor)).isEqualTo("nofluffjobs:" + MAILBOX + ":2\nv3\n0\n\n"
                + rejectedKey.messageIdSha256());
        assertThat(alerts.findProcessed(rejectedKey)).isEmpty();
        assertThat(alerts.findProcessed(missedV1)).contains(historicalMiss);
        assertThat(alerts.findProcessed(parsedV1)).contains(historicalLead);
        assertThat(alerts.findProcessed(MessageKey.forGmail(MAILBOX, ids[0], 2)).orElseThrow().insertedCount()).isOne();
        assertThat(alerts.findProcessed(MessageKey.forGmail(MAILBOX, ids[1], 2)).orElseThrow().duplicateCount()).isOne();

        openMailbox();
        listFor(NO_FLUFF_JOBS, null, "nfj-next", ids);
        body("nfj-5", NO_FLUFF_JOBS_SENDER, "text/html", directHtml);
        listFor(NO_FLUFF_JOBS, "nfj-next", null, "nfj-6");
        body("nfj-6", NO_FLUFF_JOBS_SENDER, "text/html", directHtml);
        var resumed = run(NO_FLUFF_JOBS);
        assertThat(resumed.alreadyProcessed()).isEqualTo(4);
        assertThat(resumed.pages()).isEqualTo(2);
        assertThat(resumed.bodyFetches()).isEqualTo(2);
        assertThat(resumed.duplicates()).isEqualTo(2);
        assertThat(noFluffJobsCursor).doesNotExist();

        openMailbox();
        listFor(NO_FLUFF_JOBS, null, null, "nfj-1", "nfj-2", "nfj-3", "nfj-4", "nfj-5", "nfj-6");
        var replay = run(NO_FLUFF_JOBS);
        assertThat(replay.alreadyProcessed()).isEqualTo(6);
        assertThat(replay.bodyFetches()).isZero();
        assertThat(replay.duplicates()).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM email_alert_message", Long.class)).isEqualTo(8);

        assertThat(Files.readString(cursorFile)).isEqualTo(indeedState);
        assertThat(Files.readString(linkedInCursor)).isEqualTo(linkedInState);
        assertThat(Files.readString(justJoinItCursor)).isEqualTo(justJoinItState);
        assertThat(jdbc.queryForList(
                "SELECT provider_namespace FROM email_alert_lead WHERE external_id=?", String.class, LINKEDIN_JOB))
                .containsExactlyInAnyOrder("linkedin", "nofluffjobs");
        assertThat(jdbc.queryForMap("""
                SELECT canonical_url, title, company, location, state
                FROM email_alert_lead WHERE provider_namespace='nofluffjobs' AND external_id=?
                """, LINKEDIN_JOB)).containsEntry("canonical_url", url)
                .containsEntry("title", "Java Engineer").containsEntry("company", "Example Co")
                .containsEntry("location", "Warsaw").containsEntry("state", "UNVERIFIED_INCOMPLETE");
        assertThat(jdbc.queryForList("""
                SELECT canonical_url FROM email_alert_lead
                WHERE provider_namespace='nofluffjobs' AND state='UNVERIFIED_INCOMPLETE'
                """, String.class)).containsExactlyInAnyOrder(url, recoveredUrl);
    }

    @ParameterizedTest
    @ValueSource(strings = {"linkedin:fixture-inbox:1\nv2\nold-page", "nofluffjobs:other-inbox:1\nv2\nold-page",
            "nofluffjobs:fixture-inbox:3\nv2\nold-page", "nofluffjobs:fixture-inbox:1\nv2\nold-page\nbroken",
            "nofluffjobs:fixture-inbox:1\nv2\ninvalid token"})
    void rejectsUnrecognizedOrInvalidNoFluffJobsCursors(String state) throws IOException {
        var cursor = Files.writeString(temp.resolve("cursor.nofluffjobs"), state);
        assertThatThrownBy(() -> run(NO_FLUFF_JOBS)).isInstanceOf(IOException.class);
        assertThat(Files.readString(cursor)).isEqualTo(state);
    }

    @Test
    void retriesNoFluffJobsVersionTransitionAfterPartialImport() throws IOException {
        String state = "nofluffjobs:" + MAILBOX + ":1\nv2\nold-page";
        var cursor = Files.writeString(temp.resolve("cursor.nofluffjobs"), state);
        try (var channel = FileChannel.open(temp.resolve("cursor.nofluffjobs.lock"),
                StandardOpenOption.CREATE, StandardOpenOption.WRITE); var lock = channel.lock()) {
            assertThatThrownBy(() -> run(NO_FLUFF_JOBS)).isInstanceOf(OverlappingFileLockException.class);
            assertThat(Files.readString(cursor)).isEqualTo(state);
        }

        String html = noFluffJobsCard("https://nofluffjobs.com/pl/job/java-developer-fixture");
        String remaining = noFluffJobsCard("https://nofluffjobs.com/pl/job/qa-engineer-fixture");
        openMailbox();
        listFor(NO_FLUFF_JOBS, null, null, "committed", "remaining");
        body("committed", NO_FLUFF_JOBS_SENDER, "text/html", html);
        gmail.expect(requestTo(messageUrl("remaining"))).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));
        assertThatThrownBy(() -> run(NO_FLUFF_JOBS)).isInstanceOfSatisfying(
                GmailReadOnlyClient.Failure.class, failure -> assertThat(failure.rateLimited()).isTrue());
        gmail.verify();
        assertThat(Files.readString(cursor)).isEqualTo(state);
        assertThat(alerts.findProcessed(key(NO_FLUFF_JOBS, "committed"))).isPresent();
        assertThat(alerts.findProcessed(key(NO_FLUFF_JOBS, "remaining"))).isEmpty();

        openMailbox();
        listFor(NO_FLUFF_JOBS, null, null, "committed", "remaining");
        body("remaining", NO_FLUFF_JOBS_SENDER, "text/html", remaining);
        var retry = run(NO_FLUFF_JOBS);
        assertThat(retry.alreadyProcessed()).isOne();
        assertThat(retry.bodyFetches()).isOne();
        assertThat(retry.inserted()).isOne();
        assertThat(retry.duplicates()).isZero();
        assertThat(cursor).doesNotExist();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM email_alert_lead", Long.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM email_alert_message", Long.class)).isEqualTo(2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"nofluffjobs:fixture-inbox:1\nv2\nold-page", "linkedin:other-inbox:1\nv2\nold-page",
            "linkedin:fixture-inbox:4\nv2\nold-page", "linkedin:fixture-inbox:1\nv2\ninvalid token"})
    void rejectsUnrecognizedOrInvalidLinkedInCursors(String state) throws IOException {
        var cursor = Files.writeString(temp.resolve("cursor.linkedin"), state);
        assertThatThrownBy(() -> run(LINKEDIN)).isInstanceOf(IOException.class);
        assertThat(Files.readString(cursor)).isEqualTo(state);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2})
    void recoversLinkedInNoLeadsAndRetriesTransitionWithoutTouchingNfj(int previousVersion) throws IOException {
        String state = "linkedin:" + MAILBOX + ":" + previousVersion + "\nv2\nold-page";
        var cursor = Files.writeString(temp.resolve("cursor.linkedin"), state);
        String nfjState = "nofluffjobs:" + MAILBOX + ":2\nv2\nnfj-page";
        var nfjCursor = Files.writeString(temp.resolve("cursor.nofluffjobs"), nfjState);
        var legacy = MessageKey.forGmail(MAILBOX, "shared-id", previousVersion, "linkedin");
        var nfjKey = MessageKey.forGmail(MAILBOX, "shared-id", 2);
        assertThat(key(LINKEDIN, "shared-id").messageIdSha256()).isNotEqualTo(nfjKey.messageIdSha256());
        if (previousVersion == 2) {
            assertThat(legacy.messageIdSha256()).isNotEqualTo(nfjKey.messageIdSha256());
        }
        var legacyResult = alerts.complete(legacy,
                LINKEDIN.parseCompleted(LINKEDIN_SENDER, "<p>Empty</p>").orElseThrow()).result();
        var nfjResult = alerts.complete(nfjKey, NO_FLUFF_JOBS.parseCompleted(NO_FLUFF_JOBS_SENDER,
                noFluffJobsCard("https://nofluffjobs.com/pl/job/java-developer-fixture")).orElseThrow()).result();
        assertThat(legacyResult.outcome()).isEqualTo(EmailAlertParser.Outcome.NO_LEADS);
        assertThat(nfjResult.insertedCount()).isOne();

        String direct = LINKEDIN_HTML.replace("/comm/jobs/view/", "/jobs/view/").replace("?trackingId", "/?trackingId");
        openMailbox();
        listFor(LINKEDIN, null, null, "shared-id", "remaining");
        body("shared-id", LINKEDIN_SENDER, "text/html", direct);
        gmail.expect(requestTo(messageUrl("remaining"))).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));
        assertThatThrownBy(() -> run(LINKEDIN)).isInstanceOfSatisfying(
                GmailReadOnlyClient.Failure.class, failure -> assertThat(failure.rateLimited()).isTrue());
        gmail.verify();
        assertThat(Files.readString(cursor)).isEqualTo(state);
        assertThat(alerts.findProcessed(key(LINKEDIN, "shared-id")).orElseThrow().insertedCount()).isOne();
        assertThat(alerts.findProcessed(key(LINKEDIN, "remaining"))).isEmpty();

        openMailbox();
        listFor(LINKEDIN, null, null, "shared-id", "remaining");
        body("remaining", LINKEDIN_SENDER, "text/html", LINKEDIN_HTML);
        var retry = run(LINKEDIN);
        assertThat(retry.alreadyProcessed()).isOne();
        assertThat(retry.bodyFetches()).isOne();
        assertThat(retry.duplicates()).isOne();
        assertThat(cursor).doesNotExist();
        assertThat(Files.readString(nfjCursor)).isEqualTo(nfjState);
        assertThat(alerts.findProcessed(legacy)).contains(legacyResult);
        assertThat(alerts.findProcessed(nfjKey)).contains(nfjResult);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM email_alert_lead", Long.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM email_alert_message", Long.class)).isEqualTo(4);

        openMailbox();
        listFor(NO_FLUFF_JOBS, "nfj-page", null, "shared-id");
        var nfj = run(NO_FLUFF_JOBS);
        assertThat(nfj.alreadyProcessed()).isOne();
        assertThat(nfj.bodyFetches()).isZero();
    }

    private static String noFluffJobsCard(String url) {
        return """
                <a href="%s">
                  <h1 class="posting-content__title">Java Engineer</h1>
                  <div class="salary-tech-container"></div>
                  <div><span>Example Co</span></div>
                  <div><span>Warsaw</span></div>
                </a>
                """.formatted(url);
    }

    @Test
    void importsBothJustJoinItSendersAndResumesWithoutRefetchingCompletedMessages() throws IOException {
        var linkedInCursor = temp.resolve("cursor.linkedin");
        var noFluffJobsCursor = temp.resolve("cursor.nofluffjobs");
        var justJoinItCursor = temp.resolve("cursor.justjoinit");
        String indeedState = MAILBOX + ":1\nv2\nindeed-page";
        String linkedInState = "linkedin:" + MAILBOX + ":1\nv2\nlinkedin-page";
        String noFluffJobsState = "nofluffjobs:" + MAILBOX + ":1\nv2\nnfj-page";
        Files.writeString(cursorFile, indeedState);
        Files.writeString(linkedInCursor, linkedInState);
        Files.writeString(noFluffJobsCursor, noFluffJobsState);

        String slug = "example-java-engineer";
        String url = "https://justjoin.it/job-offer/" + slug;
        String html = """
                <a href="%s?utm_source=%s#apply">
                  <p class="offer-title">Java Engineer</p>
                  <p class="company-name">Example Co</p>
                  <p class="company-city">Warsaw</p>
                </a>
                """;
        jdbc.update("""
                INSERT INTO email_alert_lead (provider_namespace, external_id, canonical_url, title)
                VALUES ('nofluffjobs', ?, ?, 'No Fluff Jobs lead')
                """, slug, "https://nofluffjobs.com/pl/job/" + slug);

        String[] ids = messageIds("jji-", 6);
        openMailbox();
        listFor(JUST_JOIN_IT, null, null, ids);
        for (int i = 0; i < 5; i++) {
            body(ids[i], "no-reply@justjoin.it", "text/html", html.formatted(url, "alert"));
        }
        var first = run(JUST_JOIN_IT);
        assertThat(first.bodyFetches()).isEqualTo(5);
        assertThat(first.bodyLimitReached()).isOne();
        assertThat(first.inserted()).isOne();
        assertThat(first.duplicates()).isEqualTo(4);
        assertThat(first.metrics().pendingOnPage()).isOne();
        assertThat(first.metrics().fullScanMs()).isNull();
        assertThat(Files.readString(justJoinItCursor)).startsWith("justjoinit:" + MAILBOX + ":1\nv3\n");

        openMailbox();
        listFor(JUST_JOIN_IT, null, null, ids);
        body(ids[5], "jobs@hello.justjoin.it", "text/html", html.formatted(url, "recommendation"));
        var resumed = run(JUST_JOIN_IT);
        assertThat(resumed.alreadyProcessed()).isEqualTo(5);
        assertThat(resumed.bodyFetches()).isOne();
        assertThat(resumed.duplicates()).isOne();
        assertThat(justJoinItCursor).doesNotExist();

        openMailbox();
        listFor(JUST_JOIN_IT, null, null, ids);
        var replay = run(JUST_JOIN_IT);
        assertThat(replay.alreadyProcessed()).isEqualTo(6);
        assertThat(replay.bodyFetches()).isZero();

        assertThat(Files.readString(cursorFile)).isEqualTo(indeedState);
        assertThat(Files.readString(linkedInCursor)).isEqualTo(linkedInState);
        assertThat(Files.readString(noFluffJobsCursor)).isEqualTo(noFluffJobsState);
        assertThat(jdbc.queryForList(
                "SELECT provider_namespace FROM email_alert_lead WHERE external_id=?", String.class, slug))
                .containsExactlyInAnyOrder("nofluffjobs", "justjoinit");
        assertThat(jdbc.queryForMap("""
                SELECT canonical_url, title, company, location, state
                FROM email_alert_lead WHERE provider_namespace='justjoinit'
                """)).containsEntry("canonical_url", url)
                .containsEntry("title", "Java Engineer").containsEntry("company", "Example Co")
                .containsEntry("location", "Warsaw").containsEntry("state", "UNVERIFIED_INCOMPLETE");
    }

    @Test
    void restartsLegacyCursorsIndependentlyAndResumesWithNewPageSize() throws IOException {
        var linkedInCursor = temp.resolve("cursor.linkedin");
        var legacyCursor = MAILBOX + ":1\nindeed-page";
        Files.writeString(cursorFile, legacyCursor);
        Files.writeString(linkedInCursor, "linkedin:" + MAILBOX + ":1\nold-linkedin-page");

        openMailbox();
        listFor(LINKEDIN, null, "linkedin-page", "li-1", "li-2", "li-3", "li-4", "li-5");
        for (int i = 1; i <= 5; i++) body("li-" + i, LINKEDIN_SENDER, "text/html", LINKEDIN_HTML);
        var linkedIn = run(LINKEDIN);
        assertThat(linkedIn.bodyFetches()).isEqualTo(5);
        assertThat(linkedIn.bodyLimitReached()).isOne();
        assertThat(Files.readString(linkedInCursor)).startsWith("linkedin:" + MAILBOX + ":3\nv3\n").endsWith("\nlinkedin-page");
        assertThat(Files.readString(cursorFile)).isEqualTo(legacyCursor);

        openMailbox();
        var empty = INDEED.parseCompleted(SENDER, "<p>Empty</p>").orElseThrow();
        alerts.complete(key("previously-imported"), empty);
        list(null, null, "previously-imported", "indeed-older");
        body("indeed-older", SENDER, "text/html", HTML);
        var indeed = run();
        assertThat(indeed.alreadyProcessed()).isOne();
        assertThat(indeed.inserted()).isOne();
        assertThat(cursorFile).doesNotExist();
        assertThat(linkedInCursor).exists();

        openMailbox();
        listFor(LINKEDIN, "linkedin-page", null, "linkedin-older");
        body("linkedin-older", LINKEDIN_SENDER, "text/html", LINKEDIN_HTML);
        assertThat(run(LINKEDIN).duplicates()).isOne();
        assertThat(linkedInCursor).doesNotExist();
    }

    @Test
    void continuesPastProcessedPagesAndResumesAfterScanLimit() throws IOException {
        openMailbox();
        String page = null;
        var empty = new IndeedJobAlertParser().parseCompleted(SENDER, "<p>Empty</p>").orElseThrow();
        for (int i = 0; i < 2; i++) {
            String[] ids = messageIds("processed-" + i + "-", 25);
            String next = "page&offset=" + (i + 1);
            for (String id : ids) alerts.complete(key(id), empty);
            list(page, next, ids);
            page = next;
        }

        var first = run();
        assertThat(first.pages()).isEqualTo(2);
        assertThat(first.idsChecked()).isEqualTo(50);
        assertThat(first.alreadyProcessed()).isEqualTo(50);
        assertThat(first.bodyFetches()).isZero();
        assertThat(first.scanLimitReached()).isOne();
        assertThat(first.metrics().fullScanMs()).isNull();
        assertThat(first.metrics().backlog()).isNull();
        assertThat(first.metrics().apiAttempts()).isEqualTo(3);
        assertThat(first.metrics().refreshAttempts()).isOne();
        assertThat(cursorFile).exists();

        openMailbox();
        list(page, null, "older");
        body("older", SENDER, "text/html", HTML);
        var resumed = run();
        assertThat(resumed.inserted()).isOne();
        assertThat(resumed.metrics().fullScanMs()).isNotNull();
        assertThat(resumed.metrics().backlog()).isZero();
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
        assertThat(first.metrics().pendingOnPage()).isOne();
        assertThat(first.metrics().fullScanMs()).isNull();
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
    void resumesTenIdFirstPageAfterFiveUnsuccessfulFetches() throws IOException {
        String[] ids = messageIds("alert-", 10);
        openMailbox();
        list(null, null, ids);
        for (int i = 0; i < 3; i++) {
            gmail.expect(requestTo(messageUrl(ids[i]))).andExpect(method(HttpMethod.GET))
                    .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        }
        for (int i = 3; i < 5; i++) body(ids[i], "other@example.test", "text/html", HTML);

        var first = run();
        assertThat(first.pages()).isOne();
        assertThat(first.bodyFetches()).isEqualTo(5);
        assertThat(first.fetchErrors()).isEqualTo(3);
        assertThat(first.rejected()).isEqualTo(2);
        assertThat(first.bodyLimitReached()).isOne();
        assertThat(cursorFile).exists();

        // A message moved ahead of the deferred IDs when the first page was listed again.
        openMailbox();
        list(null, null, ids[9], ids[0], ids[1], ids[2], ids[3], ids[4], ids[5], ids[6], ids[7], ids[8]);
        body(ids[9], SENDER, "text/html", HTML);
        for (int i = 5; i < 9; i++) body(ids[i], SENDER, "text/html", HTML);

        var second = run();
        assertThat(second.idsChecked()).isEqualTo(10);
        assertThat(second.bodyFetches()).isEqualTo(5);
        assertThat(second.inserted()).isOne();
        assertThat(second.duplicates()).isEqualTo(4);
        assertThat(second.bodyLimitReached()).isOne();
        assertThat(second.metrics().skipped()).isEqualTo(5);
        assertThat(second.metrics().fullScanMs()).isNull();
        assertThat(second.metrics().backlog()).isNull();
        assertThat(cursorFile).doesNotExist();
        for (int i = 0; i < 5; i++) assertThat(alerts.findProcessed(key(ids[i]))).isEmpty();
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

    private GmailAlertImporter.Report run() throws IOException {
        return run(INDEED);
    }

    private GmailAlertImporter.Report run(EmailAlertParser parser) throws IOException {
        var importer = new GmailAlertImporter(new GmailReadOnlyClient(builder.build()), alerts);
        var report = GmailImportPass.importOnce(importer, parser, tokenFile, MAILBOX, cursorFile);
        gmail.verify();
        return report;
    }

    private void openMailbox() {
        gmail.reset();
        expectMailbox();
    }

    private void expectMailbox() {
        gmail.expect(requestTo("https://oauth2.googleapis.com/token")).andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("""
                        {"access_token":"fixture","token_type":"Bearer"}
                        """, MediaType.APPLICATION_JSON));
        get(GMAIL + "/labels?fields=labels%28id%2Cname%29", """
                {"labels":[{"id":"Label_fixture","name":"WorkDone/Oferty"}]}
                """);
    }

    private void list(String token, String next, String... ids) {
        listFor(INDEED, token, next, ids);
    }

    private String listUrl(EmailAlertParser parser, String token) {
        String senderQuery = switch (parser.providerNamespace()) {
            case "indeed" -> "from:donotreply@jobalert.indeed.com";
            case "linkedin" -> "from:jobs-noreply@linkedin.com OR from:jobalerts-noreply@linkedin.com";
            case "nofluffjobs" -> "from:notifications@nofluffjobs.com";
            case "justjoinit" -> "from:no-reply@justjoin.it OR from:jobs@hello.justjoin.it";
            default -> throw new IllegalArgumentException("Unexpected source: " + parser.providerNamespace());
        };
        String url = GMAIL + "/messages?labelIds=Label_fixture&q=" + URLEncoder.encode(senderQuery, StandardCharsets.UTF_8)
                + "&maxResults=25&fields=messages%28id%29%2CnextPageToken%2CresultSizeEstimate";
        if (token != null) url += "&pageToken=" + URLEncoder.encode(token, StandardCharsets.UTF_8);
        return url;
    }

    private void listFor(EmailAlertParser parser, String token, String next, String... ids) {
        var page = json.createObjectNode();
        var messages = page.putArray("messages");
        for (String id : ids) messages.addObject().put("id", id);
        if (next != null) page.put("nextPageToken", next);
        get(listUrl(parser, token), page.toString());
    }

    private void body(String id, String sender, String type, String content) {
        var message = json.createObjectNode().put("id", id).put("internalDate", "1700000000000");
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

    private static String messageUrl(String id) { return GMAIL + "/messages/" + id + "?format=full&fields=id%2ClabelIds%2Cpayload%2CinternalDate"; }

    private static String[] messageIds(String prefix, int count) {
        return IntStream.range(0, count).mapToObj(index -> prefix + index).toArray(String[]::new);
    }

    private static MessageKey key(String id) { return key(INDEED, id); }

    private static MessageKey key(EmailAlertParser parser, String id) {
        return MessageKey.forGmail(MAILBOX, id, parser.version(), parser.providerNamespace());
    }

    private static DriverManagerDataSource source(String db) {
        String port = System.getenv().getOrDefault("WORKDONE_GMAIL_TEST_PORT", "55439");
        return new DriverManagerDataSource("jdbc:postgresql://127.0.0.1:" + Integer.parseInt(port) + "/" + db,
                "postgres", "fixture");
    }
}
