package com.workdone.backend.joboffer.notification;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.joboffer.analysis.MatchingBand;
import com.workdone.backend.joboffer.storage.OfferStore;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
@RequiredArgsConstructor
public class OfferNotifications {
    private final OfferStore store;
    private final DiscordNotifier discord;

    public void instant(JobOfferRecord offer, long revision) {
        discord.sendInstant(offer, () -> reserve(offer, revision));
    }

    public void pending() {
        for (var candidate : store.notificationCandidates(null)) {
            instant(candidate.offer(), candidate.revisionId());
        }
    }

    public void digest() {
        var candidates = store.notificationCandidates(MatchingBand.DIGEST);
        discord.sendDigest(candidates.stream().map(OfferStore.NotificationCandidate::offer).toList(),
                offer -> candidates.stream().filter(candidate -> candidate.offer().id().equals(offer.id())).findFirst()
                        .filter(candidate -> reserve(offer, candidate.revisionId())).isPresent());
    }

    private boolean reserve(JobOfferRecord offer, long revision) {
        return store.reserveNotification(UUID.fromString(offer.id()), revision);
    }
}
