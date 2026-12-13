package com.workdone.backend.joboffer.notification;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.util.OfferContentBuilder;
import com.workdone.backend.joboffer.analysis.MatchingBand;
import com.workdone.backend.joboffer.storage.OfferStore;
import com.workdone.backend.joboffer.storage.OfferStore.NotificationCandidate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

import static com.workdone.backend.joboffer.storage.OfferStore.NotificationRoute.*;

@Service
public class OfferNotifications {
    private final OfferStore store;
    private final OfferContentBuilder content;
    private final boolean instantEnabled;
    private final boolean digestEnabled;

    public OfferNotifications(OfferStore store, OfferContentBuilder content,
            @Value("${workdone.discord.instant.enabled:false}") boolean instantEnabled,
            @Value("${workdone.discord.digest.enabled:false}") boolean digestEnabled) {
        this.store = store;
        this.content = content;
        this.instantEnabled = instantEnabled;
        this.digestEnabled = digestEnabled;
    }

    public void legacyFallback(JobOfferRecord offer, long revision) {
        if (instantEnabled) store.reserveNotification(UUID.fromString(offer.id()), revision, LEGACY_FALLBACK);
    }

    public void pending() {
        if (!instantEnabled) return;
        for (var candidate : store.notificationCandidates(null)) {
            store.reserveNotification(UUID.fromString(candidate.offer().id()), candidate.revisionId(), PENDING);
        }
    }

    public void digest() {
        if (!digestEnabled) return;
        var selected = store.notificationCandidates(MatchingBand.DIGEST).stream()
                .sorted(Comparator.comparing(c -> c.offer().priorityScore(), Comparator.nullsLast(Comparator.reverseOrder())))
                .limit(20).toList();
        var parts = new ArrayList<List<NotificationCandidate>>();
        int length = 0;
        for (var candidate : selected) {
            int size = content.digestLine(digestEntry(candidate)).length();
            if (parts.isEmpty() || length + size > OfferContentBuilder.MESSAGE_LIMIT) {
                parts.add(new ArrayList<>());
                length = OfferContentBuilder.DIGEST_HEADER.length();
            }
            parts.getLast().add(candidate);
            length += size;
        }
        if (!parts.isEmpty()) store.enqueueDigest(parts);
    }

    static JobOfferRecord digestEntry(NotificationCandidate candidate) {
        var offer = candidate.offer();
        return switch (candidate.eligibility()) {
            case REVIEW_REQUIRED -> offer.withTitle("[Do weryfikacji] " + offer.title());
            case EMERGENCY_ONLY -> offer.withTitle("[Tryb awaryjny] " + offer.title());
            case null, default -> offer;
        };
    }
}
