package com.workdone.backend.joboffer.notification;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.util.OfferContentBuilder;
import com.workdone.backend.configuration.SearchProfile.Key;
import com.workdone.backend.joboffer.analysis.MatchingBand;
import com.workdone.backend.joboffer.storage.OfferStore;
import com.workdone.backend.joboffer.storage.OfferStore.NotificationCandidate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;

import static com.workdone.backend.configuration.NotificationSettings.MAX_OFFERS;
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
        for (var candidate : store.notificationCandidates(null)) {
            store.reserveNotification(UUID.fromString(candidate.offer().id()), candidate.revisionId(), PENDING);
        }
    }

    /** Returns the number of selected offers, or null when the global digest is disabled. */
    public Integer digest() {
        if (!digestEnabled) return null;
        var selected = store.notificationCandidates(MatchingBand.DIGEST).stream()
                .sorted(Comparator.comparing(c -> c.offer().priorityScore(), Comparator.nullsLast(Comparator.reverseOrder())))
                .limit(MAX_OFFERS).toList();
        var byProfile = new LinkedHashMap<Key, List<NotificationCandidate>>();
        for (var item : selected) byProfile.computeIfAbsent(item.profile(), key -> new ArrayList<>()).add(item);
        var parts = byProfile.values().stream().flatMap(items -> digestParts(items).stream()).toList();
        if (!parts.isEmpty()) store.enqueueDigest(parts);
        return selected.size();
    }

    List<List<NotificationCandidate>> digestParts(List<NotificationCandidate> items) {
        var parts = new ArrayList<List<NotificationCandidate>>();
        if (items.isEmpty()) return parts;
        String header = digestHeader(items.getFirst().profile());
        int length = header.length();
        for (var candidate : items) {
            int size = Math.min(OfferContentBuilder.MESSAGE_LIMIT - header.length(), 3 +
                    content.digestLine(digestEntry(candidate), header).length()
                            + (candidate.profile() == null ? 0 : OfferContentBuilder.DIGEST_DETAILS));
            if (parts.isEmpty() || parts.getLast().size() == 5 || length + size > OfferContentBuilder.MESSAGE_LIMIT) {
                parts.add(new ArrayList<>());
                length = header.length();
            }
            parts.getLast().add(candidate);
            length += size;
        }
        return parts;
    }

    static String profileLabel(Key profile) {
        return profile == null ? "" : "**Profil: " + profile.name() + "**\n";
    }

    static String digestHeader(Key profile) {
        return profileLabel(profile) + OfferContentBuilder.DIGEST_HEADER;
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
