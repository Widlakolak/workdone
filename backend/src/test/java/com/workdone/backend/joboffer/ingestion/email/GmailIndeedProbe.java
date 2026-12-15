package com.workdone.backend.joboffer.ingestion.email;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import com.workdone.backend.common.util.RestClientConfig;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.web.client.RestClient;

import java.nio.file.Path;

/** Deliberately opt-in; regular tests and the application never invoke it. */
public final class GmailIndeedProbe {
    private GmailIndeedProbe() {}

    public static void main(String[] args) {
        // Never emit HTTP request/response payloads, headers or wire traffic in this private probe.
        if (!(LoggerFactory.getILoggerFactory() instanceof LoggerContext logging)) {
            throw new IllegalStateException("Gmail probe requires the standard Logback configuration");
        }
        logging.getLoggerList().forEach(logger -> logger.setLevel(Level.OFF));
        String file = System.getenv("WORKDONE_GMAIL_TOKEN_FILE");
        if (file == null || file.isBlank()) throw new IllegalStateException("WORKDONE_GMAIL_TOKEN_FILE required");
        // Start only the existing safe HTTP configuration, not the WorkDone application.
        try (var context = new AnnotationConfigApplicationContext(RestClientConfig.class)) {
            var http = context.getBean("jobProviderRestClientBuilder", RestClient.Builder.class).build();
            var report = new GmailReadOnlyClient(http).probe(Path.of(file), 5);
            System.out.println("OAuth refresh and Gmail read: OK");
            System.out.println("Messages: " + report.messages());
            System.out.println("Recognized: " + report.recognized());
            System.out.println("Rejected label/sender: " + report.rejected());
            System.out.println("Unsupported MIME: " + report.unsupportedMime());
            System.out.println("No leads / unsupported template: " + report.noLeads());
            System.out.println("Lead occurrences (not unique): " + report.leadOccurrences());
            System.out.println("With company and location: " + report.withCompanyAndLocation());
            System.out.println("More messages: " + report.moreMessages());
        } catch (GmailReadOnlyClient.Failure e) {
            throw new IllegalStateException("Gmail probe failed: " + e.getMessage());
        } catch (Exception e) {
            // Do not retain potentially sensitive causes in Gradle's diagnostics.
            throw new IllegalStateException("Gmail probe failed: LOCAL_SETUP_OR_TRANSPORT");
        }
    }
}
