package com.workdone.backend.joboffer.notification;

import com.workdone.backend.configuration.ConfigurationStore;
import com.workdone.backend.configuration.NotificationSettings;
import com.workdone.backend.configuration.SearchProfile.Key;
import com.workdone.backend.configuration.SettingsSnapshot.MatchingMode;
import com.workdone.backend.joboffer.storage.OfferStore;
import com.workdone.backend.joboffer.storage.OfferStore.DigestCycle;
import com.workdone.backend.profile.service.CandidateProfileService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static com.workdone.backend.configuration.NotificationSettings.ZONE;

@Component
@Profile("!test")
@RequiredArgsConstructor
@Slf4j
class ProfileDigestScheduler {
    private final ConfigurationStore configurations;
    private final CandidateProfileService candidate;
    private final OfferStore offers;
    private final OfferNotifications notifications;
    private final Clock clock;
    private final Map<Key, CompletedCycle> completed = new ConcurrentHashMap<>();

    record CompletedCycle(LocalDate date, long activationVersion, Instant finishedAt) {}

    Map<Key, CompletedCycle> completedCycles() {
        return Map.copyOf(completed);
    }

    @Scheduled(fixedDelay = 60000)
    public void enqueueDue() {
        var active = configurations.active();
        var config = active.revision().configuration();
        if (config.settings().effectiveMatchingMode() != MatchingMode.STRUCTURED_V1 || !candidate.hasApprovedProfile()) return;
        var now = clock.instant();
        config.profiles().forEach((key, revision) -> {
            try {
                var profile = configurations.profile(key, revision);
                var settings = profile.settings().notifications();
                if (!profile.settings().enabled() || settings == null || !settings.enabled()
                        || settings.mode() != NotificationSettings.Mode.DIGEST) return;
                var due = latestDue(settings.schedule(), now);
                var cycle = new DigestCycle(profile.id(), active.activationVersion(), due.atZone(ZONE).toLocalDate(), due);
                var items = offers.profileDigestCandidates(cycle, settings.maxOffers());
                if (offers.enqueueProfileDigest(cycle, notifications.digestParts(items))) {
                    completed.put(key, new CompletedCycle(cycle.date(), cycle.activationVersion(), clock.instant()));
                }
            } catch (RuntimeException error) {
                log.warn("Discord digest for profile {} failed ({})", key, error.getClass().getSimpleName());
            }
        });
    }

    static Instant latestDue(NotificationSettings.Schedule schedule, Instant now) {
        var today = now.atZone(ZONE).toLocalDate();
        for (int daysBack = 0; daysBack <= 7; daysBack++) {
            var date = today.minusDays(daysBack);
            if (!schedule.days().contains(date.getDayOfWeek())) continue;
            // Zone rules advance a missing time by the gap and choose the first occurrence of an overlap.
            var due = date.atTime(schedule.localTime()).atZone(ZONE).toInstant();
            if (!due.isAfter(now)) return due;
        }
        throw new IllegalStateException("Profile digest has no scheduled day");
    }
}
