package com.workdone.backend.joboffer.ingestion.email;

import com.workdone.backend.joboffer.storage.JdbcEmailAlertStore;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

@Component
@Profile("!test")
@ConditionalOnProperty(name = "workdone.gmail.enabled", havingValue = "true")
final class GmailImportScheduler {
    private static final Logger log = LoggerFactory.getLogger(GmailImportScheduler.class);
    // Keep the shared Spring scheduler free. Skip ticks while the previous pass is running.
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(0, 1, 30, TimeUnit.SECONDS,
            new SynchronousQueue<>(), Thread.ofPlatform().daemon().name("gmail-import").factory(),
            new ThreadPoolExecutor.DiscardPolicy());
    private final GmailAlertImporter importer;
    private final List<EmailAlertParser> parsers;
    private final Path tokenFile;
    private final Path cursorFile;
    private final String mailbox;

    GmailImportScheduler(@Qualifier("jobProviderRestClientBuilder") RestClient.Builder builder,
                         JdbcEmailAlertStore store,
                         @Value("${workdone.gmail.sources}") String sources,
                         @Value("${workdone.gmail.token-file}") String token,
                         @Value("${workdone.gmail.import-cursor-file}") String cursor,
                         @Value("${workdone.gmail.mailbox-key}") String mailbox) {
        if (!mailbox.matches("[A-Za-z0-9_-]{1,64}") || token.isBlank() || cursor.isBlank()) {
            throw new IllegalArgumentException("Invalid Gmail import settings");
        }
        this.mailbox = mailbox;
        tokenFile = Path.of(token);
        cursorFile = Path.of(cursor);
        parsers = Arrays.stream(sources.split(",", -1)).map(String::strip).distinct()
                .map(GmailImportPass::parser).toList();
        importer = new GmailAlertImporter(new GmailReadOnlyClient(builder.build()), store);
    }

    @Scheduled(cron = "${workdone.gmail.cron}", zone = "${workdone.scheduling.zone-id}")
    void schedule() {
        worker.execute(this::importSources);
    }

    void importSources() {
        for (var parser : parsers) {
            if (Thread.currentThread().isInterrupted()) return;
            String source = parser.providerNamespace();
            try {
                var report = GmailImportPass.importOnce(importer, parser, tokenFile, mailbox, cursorFile);
                log.info("Gmail source={} {}", source, report);
            } catch (GmailReadOnlyClient.Failure e) {
                log.warn("Gmail source={} code={} status={}", source, e.code(), e.httpStatus());
            } catch (IOException | java.nio.channels.OverlappingFileLockException e) {
                log.warn("Gmail source={} code=CURSOR_UNAVAILABLE", source);
            } catch (RuntimeException e) {
                // Transport and database exceptions can include private request or row data.
                log.warn("Gmail source={} code=IMPORT_FAILED", source);
            }
        }
    }

    @PreDestroy
    void stop() {
        worker.shutdownNow();
    }
}
