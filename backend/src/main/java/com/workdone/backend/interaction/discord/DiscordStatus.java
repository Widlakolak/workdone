package com.workdone.backend.interaction.discord;

import com.workdone.backend.common.util.OfferContentBuilder;
import com.workdone.backend.common.util.ProviderRunMetrics.Summary;
import com.workdone.backend.interaction.OperationalReporting;
import com.workdone.backend.joboffer.orchestration.IngestionMetrics;
import com.workdone.backend.configuration.SettingsSnapshot.MatchingMode;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.workdone.backend.common.util.ProviderRunMetrics.Counter.*;
import static com.workdone.backend.joboffer.analysis.MatchingBand.*;
import static com.workdone.backend.joboffer.eligibility.Eligibility.Outcome.EXCLUDED;
import static com.workdone.backend.joboffer.eligibility.Eligibility.Outcome.REVIEW_REQUIRED;
import static com.workdone.backend.joboffer.notification.NotificationReporting.State.*;

final class DiscordStatus {
    private static final DateTimeFormatter UTC = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'")
            .withZone(ZoneOffset.UTC);
    private static final String DETAILS = "\nSzczegóły w `GET /api/admin/test/status`.";

    private record Section(String title, List<String> rows) {}

    private DiscordStatus() {}

    static String render(OperationalReporting.Report report, String config) {
        var message = new StringBuilder("**Status WorkDone**\n");
        var scan = report.lastScan();
        scan(message, scan);

        var outbox = report.outbox();
        var counts = outbox.counts();
        message.append("""
                **Outbox.** Dispatcher %s. W kolejce %d, w toku %d, RETRY_WAIT %d, UNKNOWN %d, DEAD_LETTER %d, anulowane %d.
                Potwierdzone historycznie %d wiadomości / %d ofert. Ostatnie %s. Cooldown %s.
                """.formatted(outbox.dispatcherEnabled() ? "włączony" : "wyłączony",
                counts.get(QUEUED), counts.get(CLAIMED) + counts.get(SENDING), counts.get(RETRY_WAIT),
                counts.get(UNKNOWN), counts.get(DEAD_LETTER), counts.get(CANCELLED),
                counts.get(SENT), outbox.confirmedOffers(), time(outbox.lastConfirmedAt()),
                outbox.cooldownUntil() == null ? "nieaktywny" : "do " + time(outbox.cooldownUntil())));

        var digest = report.lastGlobalDigest();
        String global = digest == null ? "brak danych" : time(digest.finishedAt()) + " · " + switch (digest.state()) {
            case WAITING_FOR_PROFILE -> "oczekuje na zatwierdzony profil";
            case DISABLED -> "wyłączony";
            case NO_CANDIDATES -> "0 ofert";
            case RESERVATION_CHECKED -> "wybrano " + digest.selectedOffers() + " ofert";
            case FAILED -> "błąd";
        };
        message.append("**Digest.** Globalny ").append(global)
                .append(". Profile z zapisanym cyklem ")
                .append(outbox.latestProfileDigests().isEmpty() ? "brak danych" : outbox.latestProfileDigests().size())
                .append(".\n");

        var ai = report.ai();
        var cache = ai.cache().postgres();
        message.append("""
                **AI.** Eksperyment %s, limit %d prób/skan. Cache w bazie %d ważnych, blokady %d.
                """.formatted(ai.status().experimentActive() ? "włączony" : "wyłączony", ai.status().maxAttempts(),
                cache.currentResults(), cache.unresolvedLocks()));
        long historicalErrors = report.providerErrorsSinceRestart().values().stream()
                .flatMap(row -> row.values().stream()).mapToLong(Long::longValue).sum();
        message.append("Błędy dostawców od startu procesu ").append(historicalErrors).append(".\n");
        message.append(config).append('\n');

        var aiLines = new ArrayList<String>();
        for (var provider : ai.status().providers()) {
            if (!provider.enabled() && provider.accessBlock() == null && !provider.quarantined()
                    && provider.cooldownUntil() == null) continue;
            var reasons = provider.unavailableReasons();
            String state = provider.quarantined() ? "QUARANTINED"
                    : provider.cooldownUntil() != null ? "cooldown do " + time(provider.cooldownUntil())
                    : provider.accessBlock() != null ? provider.accessBlock().reason().name()
                    : reasons.isEmpty() ? "brak wykrytej blokady" : String.join(", ", reasons.stream().limit(3).toList());
            var usage = ai.budgets().pools().stream().filter(pool -> pool.provider() == provider.provider())
                    .findFirst().map(pool -> pool.usage()).orElse(null);
            aiLines.add(provider.provider() + " · " + state
                    + (usage == null ? "" : " · pozostałe żądania/dzień " + usage.remainingDaily()));
        }
        var sections = new ArrayList<Section>();
        sections.add(new Section("**Dostawcy AI**", aiLines));

        if (scan != null) {
            var providers = scan.providers().entrySet().stream().sorted(Map.Entry.comparingByKey())
                    .map(entry -> providerLine(entry.getKey(), entry.getValue().total())).toList();
            sections.add(new Section("**Dostawcy ostatniego skanu** · zwrócone / duplikaty / Must-Have / przetworzone", providers));

            var profiles = scan.assessments().profiles().entrySet().stream().sorted(Map.Entry.comparingByKey())
                    .map(entry -> profileLine(entry.getKey().name(), entry.getValue())).toList();
            sections.add(new Section("**Profile ostatniego skanu** · oceny / wykluczenia / do przeglądu / INSTANT / DIGEST",
                    profiles));
        }
        var cycles = outbox.latestProfileDigests().stream()
                .map(cycle -> cycle.profile().name() + " · " + (cycle.finishedAt() == null ? "termin " + time(cycle.dueAt())
                        : "wykonano " + time(cycle.finishedAt())) + " · " + cycle.outboxMessages() + " wiad.")
                .toList();
        sections.add(new Section("**Ostatnie zapisane cykle według profilu**", cycles));
        appendSections(message, sections);
        return message.append(DETAILS).toString();
    }

    private static void scan(StringBuilder message, IngestionMetrics.Report scan) {
        if (scan == null) {
            message.append("**Ostatni skan.** Brak danych od startu procesu.\n");
            return;
        }
        var bands = scan.storedBands();
        message.append("""
                **Ostatni skan.** %s · %s · %s%s.
                Odebrane %d, zwrócone %d, nowe %d, zmienione %d, duplikaty %d, filtr Must-Have %d.
                Przetworzone %d, błędy zapisu %d. Zapisane INSTANT %d, DIGEST %d. AI %d prób / %d z cache.
                """.formatted(time(scan.finishedAt()), scan.scanType(), scan.matchingMode(),
                scan.completed() ? "" : " · nieukończony", scan.receivedOffers(), scan.returnedOffers(),
                scan.created(), scan.changed(), scan.duplicates(), scan.mustHaveFiltered(), scan.processed(),
                scan.writeFailures(), bands.getOrDefault(INSTANT, 0), bands.getOrDefault(DIGEST, 0),
                scan.aiAttempts(), scan.aiCached()));
        if (scan.waitingForCandidateApproval()) message.append("Oczekuje na zatwierdzony profil kandydata.\n");
        var assessments = scan.assessments();
        if (scan.matchingMode() == MatchingMode.STRUCTURED_V1 && assessments.evaluatedOffers() > 0) {
            message.append("Kwalifikacja · %d ofert, %d bez profilu, %d wykluczonych we wszystkich profilach.\n"
                    .formatted(assessments.evaluatedOffers(), assessments.noApplicableProfile(), assessments.allExcluded()));
        } else {
            message.append("Kwalifikacja według profili wyszukiwania · brak danych.\n");
        }
    }

    private static String providerLine(String name, Summary summary) {
        var counts = summary.counts();
        long errors = summary.errors().values().stream().mapToLong(Long::longValue).sum();
        return "%s · %d / %d / %d / %d · błędy %d".formatted(
                OfferContentBuilder.shorten(name.replaceAll("[^\\p{L}\\p{N} .-]", " "), 36),
                counts.get(RETURNED_OFFERS), counts.get(DUPLICATES), counts.get(MUST_HAVE_FILTERED),
                counts.get(PROCESSED), errors);
    }

    private static String profileLine(String name, IngestionMetrics.ProfileReport profile) {
        return "%s · %d / %d / %d / %d / %d".formatted(name, profile.evaluated(),
                profile.eligibility().getOrDefault(EXCLUDED, 0), profile.eligibility().getOrDefault(REVIEW_REQUIRED, 0),
                profile.bands().getOrDefault(INSTANT, 0), profile.bands().getOrDefault(DIGEST, 0));
    }

    private static void appendSections(StringBuilder message, List<Section> sections) {
        var visible = sections.stream().filter(section -> !section.rows().isEmpty()).toList();
        int remaining = visible.size();
        for (var section : visible) {
            int budget = (OfferContentBuilder.MESSAGE_LIMIT - DETAILS.length() - message.length()) / remaining--;
            int limit = message.length() + budget;
            if (section.title().length() + section.rows().getFirst().length() + 2 > budget) continue;
            message.append(section.title()).append('\n');
            for (String row : section.rows()) {
                if (message.length() + row.length() + 1 > limit) break;
                message.append(row).append('\n');
            }
        }
    }

    private static String time(Instant instant) {
        return instant == null ? "brak danych" : UTC.format(instant);
    }
}
