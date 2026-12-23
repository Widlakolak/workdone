package com.workdone.backend.joboffer.ingestion.email;

import com.workdone.backend.joboffer.ingestion.email.GmailReadOnlyClient.Failure;
import com.workdone.backend.joboffer.ingestion.email.EmailAlertParser.CompletedAlert;
import com.workdone.backend.joboffer.storage.JdbcEmailAlertStore;
import com.workdone.backend.joboffer.storage.JdbcEmailAlertStore.MessageKey;
import com.workdone.backend.joboffer.storage.JdbcEmailAlertStore.ConflictCounts;

import java.nio.file.Path;
import java.util.EnumMap;
import java.util.Map;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;

/** One bounded import pass. The store owns completion and lead deduplication. */
final class GmailAlertImporter {
    static final int PAGE_SIZE = 25;
    private static final int MAX_PAGES = 2;
    private static final int MAX_BODY_FETCHES = 5;

    record Report(int pages, int idsChecked, int alreadyProcessed, int bodyFetches, int fetchErrors,
                  int rejected, int parsed, int unsupportedMime, int noLeads, int leadOccurrences,
                  int inserted, int duplicates, int existingOffers, int conflicts,
                  int scanLimitReached, int bodyLimitReached, ConflictCounts reasons, Metrics metrics) {}

    record Metrics(String namespace, int parserVersion, int processed, int skipped, int pendingOnPage,
                   Long unseenEstimate, Integer backlog, int apiAttempts, int refreshAttempts, int responses429,
                   Map<EmailAlertParser.Format, Integer> noLeadsFormats, long passMs, Long fullScanMs) {}

    record Cursor(String pageToken, Set<String> deferredIds) {
        static final Cursor START = new Cursor(null, Set.of());

        Cursor {
            deferredIds = Set.copyOf(deferredIds);
        }
    }

    private final GmailReadOnlyClient gmail;
    private final JdbcEmailAlertStore store;

    GmailAlertImporter(GmailReadOnlyClient gmail, JdbcEmailAlertStore store) {
        this.gmail = gmail;
        this.store = store;
    }

    Cursor run(EmailAlertParser parser, Path tokenFile, String mailboxKey, Cursor cursor, Counts counts) {
        var mailbox = gmail.measured(counts).open(tokenFile, parser);
        String pageToken = cursor.pageToken();
        var deferred = new HashSet<>(cursor.deferredIds());
        var visited = new HashSet<String>();
        visited.add(pageToken);
        Long remainingEstimate = null;
        while (true) {
            var page = mailbox.list(PAGE_SIZE, pageToken, counts.pages == 0);
            counts.pages++;
            String next = GmailReadOnlyClient.checkedPageToken(page.nextToken());
            if (next != null && !visited.add(next)) throw Failure.repeatedPageToken();

            var keys = page.ids().stream()
                    .map(id -> MessageKey.forGmail(mailboxKey, id, parser.version(), parser.providerNamespace()))
                    .toList();
            counts.pendingOnPage = 0;
            if (pageToken == null) remainingEstimate = page.resultSizeEstimate();
            if (remainingEstimate != null) remainingEstimate -= keys.size();
            counts.unseenEstimate = remainingEstimate != null && remainingEstimate > 0 ? remainingEstimate : null;
            if (next == null) counts.unseenEstimate = 0L;
            deferred.retainAll(keys.stream().map(MessageKey::messageIdSha256).toList());
            for (int i = 0; i < keys.size(); i++) {
                var key = keys.get(i);
                counts.idsChecked++;
                if (store.findProcessed(key).isPresent()) {
                    counts.alreadyProcessed++;
                    continue;
                }
                if (deferred.contains(key.messageIdSha256())) {
                    counts.deferred++;
                    continue;
                }
                if (counts.bodyFetches == MAX_BODY_FETCHES) {
                    // Replay the page and skip V25 completions and attempts deferred during this scan.
                    counts.pendingOnPage++;
                    continue;
                }
                counts.bodyFetches++;
                Optional<CompletedAlert> alert;
                try {
                    alert = mailbox.readAlert(page.ids().get(i));
                } catch (Failure e) {
                    if (Thread.currentThread().isInterrupted() || e.rateLimited()
                            || Integer.valueOf(401).equals(e.httpStatus()) || Integer.valueOf(403).equals(e.httpStatus())) {
                        throw e;
                    }
                    counts.fetchErrors++;
                    deferred.add(key.messageIdSha256());
                    continue;
                }
                if (alert.isEmpty()) {
                    counts.rejected++;
                    deferred.add(key.messageIdSha256());
                } else counts.complete(store.complete(key, alert.get()), alert.get());
            }

            if (counts.pendingOnPage > 0) return new Cursor(pageToken, deferred);
            if (next == null) return null;
            boolean scanLimit = counts.pages == MAX_PAGES;
            boolean bodyLimit = counts.bodyFetches == MAX_BODY_FETCHES;
            if (scanLimit || bodyLimit) return new Cursor(next, Set.of());
            pageToken = next;
            deferred.clear();
        }
    }

    static final class Counts {
        int apiAttempts, refreshAttempts, responses429;
        private final long started = System.nanoTime();
        private final Map<EmailAlertParser.Format, Integer> formats = new EnumMap<>(EmailAlertParser.Format.class);
        private int deferred, pendingOnPage;
        private Long unseenEstimate;
        private int pages, idsChecked, alreadyProcessed, bodyFetches, fetchErrors, rejected;
        private int parsed, unsupportedMime, noLeads, leadOccurrences, inserted, duplicates, existingOffers, conflicts;

        private ConflictCounts reasons = ConflictCounts.NONE;

        private void complete(JdbcEmailAlertStore.Completion completion, CompletedAlert alert) {
            if (!completion.newlyProcessed()) {
                alreadyProcessed++;
                return;
            }
            var result = completion.result();
            switch (result.outcome()) {
                case PARSED -> parsed++;
                case UNSUPPORTED_MIME -> unsupportedMime++;
                case NO_LEADS -> {
                    noLeads++;
                    formats.merge(alert.noLeadsFormat(), 1, Integer::sum);
                }
            }
            leadOccurrences += result.leadCount();
            inserted += result.insertedCount();
            duplicates += result.duplicateCount();
            existingOffers += result.existingOfferCount();
            conflicts += result.conflictCount();
            reasons = reasons.plus(result.reasons());
        }

        boolean incomplete() {
            return fetchErrors + rejected + deferred > 0 || Thread.currentThread().isInterrupted();
        }

        Report report(EmailAlertParser parser, Long fullScanMs) {
            var metrics = new Metrics(parser.providerNamespace(), parser.version(), parsed + unsupportedMime + noLeads,
                    alreadyProcessed + deferred, pendingOnPage, unseenEstimate, fullScanMs == null ? null : 0,
                    apiAttempts, refreshAttempts, responses429, Map.copyOf(formats),
                    (System.nanoTime() - started) / 1_000_000, fullScanMs);
            return new Report(pages, idsChecked, alreadyProcessed, bodyFetches, fetchErrors, rejected, parsed,
                    unsupportedMime, noLeads, leadOccurrences, inserted, duplicates, existingOffers, conflicts,
                    pages == MAX_PAGES ? 1 : 0, bodyFetches == MAX_BODY_FETCHES ? 1 : 0, reasons, metrics);
        }
    }
}
