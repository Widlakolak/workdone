package com.workdone.backend.joboffer.ingestion.email;

import com.workdone.backend.joboffer.ingestion.email.GmailReadOnlyClient.Failure;
import com.workdone.backend.joboffer.ingestion.email.EmailAlertParser.CompletedAlert;
import com.workdone.backend.joboffer.storage.JdbcEmailAlertStore;
import com.workdone.backend.joboffer.storage.JdbcEmailAlertStore.MessageKey;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.Optional;

/** One manually invoked import pass. The store owns completion and lead deduplication. */
final class GmailAlertImporter {
    static final int MAX_PAGES = 10;

    record Report(int pages, int idsChecked, int alreadyProcessed, int bodyFetches, int fetchErrors,
                  int rejected, int parsed, int unsupportedMime, int noLeads, int leadOccurrences,
                  int inserted, int duplicates, int existingOffers, int conflicts,
                  int scanLimitReached, int bodyLimitReached) {}

    record Run(Report report, String nextPageToken) {}

    private final GmailReadOnlyClient gmail;
    private final JdbcEmailAlertStore store;

    GmailAlertImporter(GmailReadOnlyClient gmail, JdbcEmailAlertStore store) {
        this.gmail = gmail;
        this.store = store;
    }

    Run run(EmailAlertParser parser, Path tokenFile, String mailboxKey, String pageToken) {
        var counts = new Counts();
        var mailbox = gmail.open(tokenFile, parser);
        var visited = new HashSet<String>();
        visited.add(pageToken);
        while (true) {
            var page = mailbox.list(GmailReadOnlyClient.MAX_MESSAGES, pageToken);
            counts.pages++;
            String next = GmailReadOnlyClient.checkedPageToken(page.nextToken());
            if (next != null && !visited.add(next)) throw new Failure("REPEATED_PAGE_TOKEN");

            for (String id : page.ids()) {
                var key = MessageKey.forGmail(mailboxKey, id, parser.version());
                counts.idsChecked++;
                if (store.findProcessed(key).isPresent()) {
                    counts.alreadyProcessed++;
                    continue;
                }
                if (counts.bodyFetches == GmailReadOnlyClient.MAX_MESSAGES) {
                    // Replay this page on resume. Completed IDs are skipped, even after a partial page.
                    return counts.finish(pageToken, false, true);
                }
                counts.bodyFetches++;
                Optional<CompletedAlert> alert;
                try {
                    alert = mailbox.readAlert(id);
                } catch (Failure e) {
                    if (Thread.currentThread().isInterrupted()) throw e;
                    counts.fetchErrors++;
                    continue;
                }
                if (alert.isEmpty()) counts.rejected++;
                else counts.complete(store.complete(key, alert.get()));
            }

            if (next == null) return counts.finish(null, false, false);
            boolean scanLimit = counts.pages == MAX_PAGES;
            boolean bodyLimit = counts.bodyFetches == GmailReadOnlyClient.MAX_MESSAGES;
            if (scanLimit || bodyLimit) return counts.finish(next, scanLimit, bodyLimit);
            pageToken = next;
        }
    }

    private static final class Counts {
        private int pages, idsChecked, alreadyProcessed, bodyFetches, fetchErrors, rejected;
        private int parsed, unsupportedMime, noLeads, leadOccurrences, inserted, duplicates, existingOffers, conflicts;

        private void complete(JdbcEmailAlertStore.Completion completion) {
            if (!completion.newlyProcessed()) {
                alreadyProcessed++;
                return;
            }
            var result = completion.result();
            switch (result.outcome()) {
                case PARSED -> parsed++;
                case UNSUPPORTED_MIME -> unsupportedMime++;
                case NO_LEADS -> noLeads++;
            }
            leadOccurrences += result.leadCount();
            inserted += result.insertedCount();
            duplicates += result.duplicateCount();
            existingOffers += result.existingOfferCount();
            conflicts += result.conflictCount();
        }

        private Run finish(String next, boolean scanLimit, boolean bodyLimit) {
            return new Run(new Report(pages, idsChecked, alreadyProcessed, bodyFetches, fetchErrors, rejected, parsed,
                    unsupportedMime, noLeads, leadOccurrences, inserted, duplicates, existingOffers, conflicts,
                    scanLimit ? 1 : 0, bodyLimit ? 1 : 0), next);
        }
    }
}
