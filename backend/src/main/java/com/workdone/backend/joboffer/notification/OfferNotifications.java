package com.workdone.backend.joboffer.notification;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.joboffer.analysis.MatchingBand;
import com.workdone.backend.joboffer.storage.OfferStore;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.UUID;
import static com.workdone.backend.joboffer.storage.OfferStore.NotificationRoute.*;

@Service
@RequiredArgsConstructor
public class OfferNotifications {
    private final OfferStore store;
    private final DiscordNotifier discord;

    public void instant(JobOfferRecord offer, long revision) {
        discord.sendInstant(offer, () -> reserve(offer, revision, INSTANT));
    }

    public void legacyFallback(JobOfferRecord offer, long revision) {
        discord.sendLegacyFallback(offer, () -> reserve(offer, revision, LEGACY_FALLBACK));
    }

    public void pending() {
        for (var candidate : store.notificationCandidates(null)) {
            discord.sendInstant(candidate.offer(), () -> reserve(candidate.offer(), candidate.revisionId(), PENDING));
        }
    }

    public void digest() {
        var candidates = store.notificationCandidates(MatchingBand.DIGEST);
        discord.sendDigest(candidates.stream().map(OfferNotifications::digestEntry).toList(),
                offer -> candidates.stream().filter(candidate -> candidate.offer().id().equals(offer.id())).findFirst()
                        .filter(candidate -> reserve(offer, candidate.revisionId(), DIGEST)).isPresent());
    }

    private static JobOfferRecord digestEntry(OfferStore.NotificationCandidate candidate) {
        var offer = candidate.offer();
        return switch (candidate.eligibility()) {
            case REVIEW_REQUIRED -> offer.withTitle("[Do weryfikacji] " + offer.title());
            case EMERGENCY_ONLY -> offer.withTitle("[Tryb awaryjny] " + offer.title());
            case null, default -> offer;
        };
    }

    private boolean reserve(JobOfferRecord offer, long revision, OfferStore.NotificationRoute route) {
        return store.reserveNotification(UUID.fromString(offer.id()), revision, route);
    }
}
