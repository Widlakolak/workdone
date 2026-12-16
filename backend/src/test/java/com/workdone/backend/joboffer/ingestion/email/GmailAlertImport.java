package com.workdone.backend.joboffer.ingestion.email;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.workdone.backend.common.util.RestClientConfig;
import com.workdone.backend.joboffer.ingestion.email.GmailAlertImporter.Cursor;
import com.workdone.backend.joboffer.storage.JdbcEmailAlertStore;
import com.workdone.backend.joboffer.storage.JdbcOfferStore;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.web.client.RestClient;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.logging.LogManager;

import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.WRITE;

/** Explicit local entry point, kept out of the application runtime. */
public final class GmailAlertImport {
    private static final String DATABASE = "workdone_gmail_import";
    private static final String CURSOR_VERSION = "v2\n";
    private static final int MAX_CURSOR_BYTES = CURSOR_VERSION.length() + 2048 + 1 + GmailAlertImporter.PAGE_SIZE * 65;

    private GmailAlertImport() {}

    public static void main(String[] args) {
        try {
            ((LoggerContext) LoggerFactory.getILoggerFactory()).getLoggerList()
                    .forEach(logger -> logger.setLevel(Level.OFF));
            LogManager.getLogManager().reset();
            if (args.length != 1) throw new IllegalArgumentException();
            EmailAlertParser parser = switch (args[0]) {
                case "indeed" -> new IndeedJobAlertParser();
                case "linkedin" -> new LinkedInJobAlertParser();
                case "nofluffjobs" -> new NoFluffJobsAlertParser();
                case "justjoinit" -> new JustJoinItAlertParser();
                default -> throw new IllegalArgumentException();
            };
            var tokenFile = Path.of(required("WORKDONE_GMAIL_TOKEN_FILE"));
            var cursorFile = Path.of(required("WORKDONE_GMAIL_IMPORT_CURSOR_FILE"));
            String alias = required("WORKDONE_GMAIL_MAILBOX_KEY");
            if (!alias.matches("[A-Za-z0-9_-]{1,64}")) throw new IllegalArgumentException();

            int port = Integer.parseInt(required("WORKDONE_GMAIL_DB_PORT"));
            if (port < 1 || port > 65535) throw new IllegalArgumentException();
            var source = new DriverManagerDataSource("jdbc:postgresql://127.0.0.1:" + port + "/" + DATABASE
                    + "?connectTimeout=5&socketTimeout=30", required("WORKDONE_GMAIL_DB_USER"),
                    required("WORKDONE_GMAIL_DB_PASSWORD"));
            prepareDatabase(source);

            try (var context = openContext(source)) {
                var http = context.getBean("jobProviderRestClientBuilder", RestClient.Builder.class).build();
                var importer = new GmailAlertImporter(new GmailReadOnlyClient(http),
                        context.getBean(JdbcEmailAlertStore.class));
                System.out.println(importOnce(importer, parser, tokenFile, alias, cursorFile));
            }
        } catch (GmailReadOnlyClient.Failure e) {
            fail(gmailErrorReport(e));
        } catch (DataAccessException | TransactionException | FlywayException e) {
            fail("databaseErrors=1");
        } catch (IOException e) {
            fail("cursorErrors=1");
        } catch (RuntimeException e) {
            fail("setupErrors=1");
        }
    }

    static void prepareDatabase(DataSource source) {
        var flyway = Flyway.configure().dataSource(source).target("25").load();
        if (flyway.info().current() == null) flyway.migrate();
        var current = flyway.info().current();
        if (current == null || current.getVersion() == null || !"25".equals(current.getVersion().getVersion())) {
            throw new FlywayException("The local import database requires Flyway V25");
        }
        flyway.validate();
    }

    static AnnotationConfigApplicationContext openContext(DataSource source) {
        var context = new AnnotationConfigApplicationContext();
        try {
            var jdbc = new JdbcTemplate(source);
            context.registerBean(JdbcTemplate.class, () -> jdbc);
            context.registerBean(JdbcTransactionManager.class, () -> new JdbcTransactionManager(source));
            context.registerBean(JdbcOfferStore.class, () -> new JdbcOfferStore(jdbc, new ObjectMapper(), null));
            context.register(Transactions.class, JdbcEmailAlertStore.class, RestClientConfig.class);
            context.refresh();
            return context;
        } catch (RuntimeException e) {
            context.close();
            throw e;
        }
    }

    static GmailAlertImporter.Report importOnce(GmailAlertImporter importer, EmailAlertParser parser,
                                                Path tokenFile, String alias, Path cursorFile) throws IOException {
        Path cursor = cursorFile.toAbsolutePath().normalize();
        String prefix = alias + ":" + parser.version() + "\n";
        // Keep the paths and identity prefixes already used by Indeed and LinkedIn.
        if (!"indeed".equals(parser.providerNamespace())) {
            cursor = cursor.resolveSibling(cursor.getFileName() + "." + parser.providerNamespace());
            prefix = parser.providerNamespace() + ":" + prefix;
        }
        Path lockFile = cursor.resolveSibling(cursor.getFileName() + ".lock");
        try (var channel = FileChannel.open(lockFile, CREATE, WRITE); var lock = channel.tryLock()) {
            if (lock == null) throw new IOException("Import cursor is in use");
            var run = importer.run(parser, tokenFile, alias, readCursor(cursor, prefix));
            saveCursor(cursor, prefix, run.cursor());
            return run.report();
        }
    }

    private static Cursor readCursor(Path cursor, String prefix) throws IOException {
        try (var input = Files.newInputStream(cursor)) {
            int limit = prefix.length() + MAX_CURSOR_BYTES;
            byte[] data = input.readNBytes(limit + 1);
            if (data.length > limit) throw new IOException("Invalid import cursor");
            String contents = new String(data, StandardCharsets.UTF_8);
            if (!contents.startsWith(prefix)) throw new IOException("Cursor source, mailbox or parser version differs");
            String payload = contents.substring(prefix.length());
            try {
                if (!payload.startsWith(CURSOR_VERSION)) {
                    GmailReadOnlyClient.checkedPageToken(payload);
                    // Legacy tokens came from maxResults=5. Start with a new 25-ID listing.
                    return Cursor.START;
                }
                String[] fields = payload.substring(CURSOR_VERSION.length()).split("\n", -1);
                String token = fields[0].isEmpty() ? null : GmailReadOnlyClient.checkedPageToken(fields[0]);
                if (fields.length > GmailAlertImporter.PAGE_SIZE + 1) throw new IOException("Invalid import cursor");
                var deferred = new HashSet<String>();
                for (int i = 1; i < fields.length; i++) {
                    if (!fields[i].matches("[0-9a-f]{64}") || !deferred.add(fields[i])) {
                        throw new IOException("Invalid import cursor");
                    }
                }
                return new Cursor(token, deferred);
            } catch (GmailReadOnlyClient.Failure e) {
                throw new IOException("Invalid import cursor");
            }
        } catch (NoSuchFileException e) {
            return Cursor.START;
        }
    }

    private static void saveCursor(Path cursor, String prefix, Cursor next) throws IOException {
        if (next == null) {
            Files.deleteIfExists(cursor);
            return;
        }
        var contents = new StringBuilder(prefix).append(CURSOR_VERSION);
        if (next.pageToken() != null) contents.append(next.pageToken());
        next.deferredIds().stream().sorted().forEach(id -> contents.append('\n').append(id));
        Path temporary = Files.createTempFile(cursor.getParent(), ".gmail-cursor-", ".tmp");
        try {
            Files.writeString(temporary, contents);
            Files.move(temporary, cursor, ATOMIC_MOVE, REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalArgumentException();
        return value;
    }

    static String gmailErrorReport(GmailReadOnlyClient.Failure failure) {
        String newline = System.lineSeparator();
        String report = "gmailErrors=1" + newline + "gmailErrorCode=" + failure.code();
        if (failure.httpStatus() != null) report += newline + "gmailHttpStatus=" + failure.httpStatus();
        if (failure.responseIssue() != null) report += newline + "gmailResponseIssue=" + failure.responseIssue().name();
        return report;
    }

    private static void fail(String report) {
        System.err.println(report);
        System.exit(1);
    }

    @EnableTransactionManagement(proxyTargetClass = true)
    static class Transactions {}
}
