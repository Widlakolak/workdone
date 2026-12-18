package com.workdone.backend.joboffer.ingestion.email;

import com.workdone.backend.common.util.ProviderCallExecutor;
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
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

@Component
@Profile("!test")
@ConditionalOnProperty(name = "workdone.gmail.enabled", havingValue = "true")
public final class GmailImportScheduler {
    public enum Submission { ACCEPTED, RUNNING, RETRY_LATER, UNAVAILABLE }

    private static final Logger log = LoggerFactory.getLogger(GmailImportScheduler.class);
    // Keep the shared Spring scheduler free. Skip ticks while the previous pass is running.
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(0, 1, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(1), Thread.ofPlatform().daemon().name("gmail-import").factory());
    private final GmailAlertImporter importer;
    private final List<EmailAlertParser> parsers;
    private final Path tokenFile;
    private final Path cursorFile;
    private final String mailbox;
    private final Clock clock;
    private volatile Instant retryAt = Instant.MIN;
    private boolean running;

    GmailImportScheduler(@Qualifier("jobProviderRestClientBuilder") RestClient.Builder builder,
                         JdbcEmailAlertStore store, Clock clock,
                         @Value("${workdone.gmail.sources}") String sources,
                         @Value("${workdone.gmail.token-file}") String token,
                         @Value("${workdone.gmail.import-cursor-file}") String cursor,
                         @Value("${workdone.gmail.mailbox-key}") String mailbox) {
        if (!mailbox.matches("[A-Za-z0-9_-]{1,64}") || token.isBlank() || cursor.isBlank()) {
            throw new IllegalArgumentException("Invalid Gmail import settings");
        }
        this.mailbox = mailbox;
        this.clock = clock;
        tokenFile = Path.of(token);
        cursorFile = Path.of(cursor);
        parsers = Arrays.stream(sources.split(",", -1)).map(String::strip).distinct()
                .map(GmailImportPass::parser).toList();
        importer = new GmailAlertImporter(new GmailReadOnlyClient(builder.build()), store);
    }

    @Scheduled(cron = "${workdone.gmail.cron}", zone = "${workdone.scheduling.zone-id}")
    void schedule() {
        submit();
    }

    public synchronized Submission submit() {
        if (worker.isShutdown()) return Submission.UNAVAILABLE;
        if (running) return Submission.RUNNING;
        if (clock.instant().isBefore(retryAt)) return Submission.RETRY_LATER;
        running = true;
        worker.execute(this::runSubmittedImport);
        return Submission.ACCEPTED;
    }

    private void runSubmittedImport() {
        try {
            importSources();
        } finally {
            synchronized (this) {
                running = false;
            }
        }
    }

    void importSources() {
        if (clock.instant().isBefore(retryAt)) return;
        for (var parser : parsers) {
            if (Thread.currentThread().isInterrupted()) return;
            String source = parser.providerNamespace();
            try {
                var report = GmailImportPass.importOnce(importer, parser, tokenFile, mailbox, cursorFile);
                log.info("Gmail source={} {}", source, report);
            } catch (GmailReadOnlyClient.Failure e) {
                log.warn("Gmail source={} code={} status={}", source, e.code(), e.httpStatus());
                if (e.rateLimited()) {
                    Instant now = clock.instant();
                    long delay = ProviderCallExecutor.retryAfterSeconds(e.retryAfter(), now);
                    retryAt = delay == Long.MAX_VALUE ? Instant.MAX : now.plusSeconds(delay);
                    return;
                }
            } catch (IOException | java.nio.channels.OverlappingFileLockException e) {
                log.warn("Gmail source={} code=CURSOR_UNAVAILABLE", source);
            } catch (RuntimeException e) {
                // Transport and database exceptions can include private request or row data.
                log.warn("Gmail source={} code=IMPORT_FAILED", source);
            }
        }
    }

    @PreDestroy
    synchronized void stop() {
        worker.shutdownNow();
    }
}
