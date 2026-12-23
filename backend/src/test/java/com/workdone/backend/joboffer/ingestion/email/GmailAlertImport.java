package com.workdone.backend.joboffer.ingestion.email;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.workdone.backend.common.util.RestClientConfig;
import com.workdone.backend.joboffer.storage.JdbcEmailAlertStore;
import com.workdone.backend.joboffer.storage.JdbcOfferStore;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.web.client.RestClient;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.file.Path;
import java.util.logging.LogManager;

import static com.workdone.backend.joboffer.ingestion.email.LocalGmailDatabase.required;

/** Explicit local entry point, kept out of the application runtime. */
public final class GmailAlertImport {
    private GmailAlertImport() {}

    public static void main(String[] args) {
        try {
            ((LoggerContext) LoggerFactory.getILoggerFactory()).getLoggerList()
                    .forEach(logger -> logger.setLevel(Level.OFF));
            LogManager.getLogManager().reset();
            if (args.length != 1) throw new IllegalArgumentException();
            EmailAlertParser parser = GmailImportPass.parser(args[0]);
            var tokenFile = Path.of(required("WORKDONE_GMAIL_TOKEN_FILE"));
            var cursorFile = Path.of(required("WORKDONE_GMAIL_IMPORT_CURSOR_FILE"));
            String alias = required("WORKDONE_GMAIL_MAILBOX_KEY");
            if (!alias.matches("[A-Za-z0-9_-]{1,64}")) throw new IllegalArgumentException();

            var source = LocalGmailDatabase.fromEnvironment();
            prepareDatabase(source);

            try (var context = openContext(source)) {
                var http = context.getBean("jobProviderRestClientBuilder", RestClient.Builder.class).build();
                var importer = new GmailAlertImporter(new GmailReadOnlyClient(http),
                        context.getBean(JdbcEmailAlertStore.class));
                System.out.println(GmailImportPass.importOnce(importer, parser, tokenFile, alias, cursorFile));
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
        var flyway = Flyway.configure().dataSource(source).target("33").load();
        var previous = flyway.info().current();
        if (previous == null || previous.getVersion() != null
                && java.util.Set.of("25", "26", "27", "28", "29", "30", "31", "32").contains(previous.getVersion().getVersion())) {
            flyway.migrate();
        }
        var current = flyway.info().current();
        if (current == null || current.getVersion() == null || !"33".equals(current.getVersion().getVersion())) {
            throw new FlywayException("The local import database requires Flyway V33");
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
