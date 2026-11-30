package com.workdone.backend.joboffer.storage;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.model.OfferStatus;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Prosta baza danych w pamięci RAM, używana tylko w testach. 
 * Dzięki temu testy biegają błyskawicznie i nie potrzebują prawdziwego Postgresa.
 */
@Slf4j
@Component
@Profile("test")
public class InMemoryOfferStore implements OfferStore {

    private final Map<String, JobOfferRecord> bySourceUrl = new ConcurrentHashMap<>();
    private final Map<String, JobOfferRecord> byFingerprint = new ConcurrentHashMap<>();

    @Override
    public boolean existsBySourceOrFingerprint(JobOfferRecord offer) {
        // Sprawdzam, czy mam już taką ofertę w mapach
        return bySourceUrl.containsKey(offer.sourceUrl()) || byFingerprint.containsKey(offer.fingerprint());
    }

    @Override
    public synchronized boolean upsert(JobOfferRecord offer) {
        JobOfferRecord current = byFingerprint.get(offer.fingerprint());
        if (current != null) {
            if (!canUpdate(current, offer)) return false;
            bySourceUrl.remove(current.sourceUrl());
            offer = offer.withId(current.id());
        }
        bySourceUrl.put(offer.sourceUrl(), offer);
        byFingerprint.put(offer.fingerprint(), offer);
        return true;
    }

    private boolean canUpdate(JobOfferRecord current, JobOfferRecord incoming) {
        if (current.status() != OfferStatus.NEW && current.status() != OfferStatus.ANALYZED
                && current.status() != OfferStatus.ARCHIVED) return false;
        if (incoming.status() == OfferStatus.NEW && current.status() != OfferStatus.NEW) return false;
        return current.status() != incoming.status()
                || (incoming.priorityScore() != null
                    && (current.priorityScore() == null || current.priorityScore() < incoming.priorityScore()))
                || (incoming.status() == OfferStatus.NEW && !Objects.equals(current.matchingScore(), incoming.matchingScore()));
    }

    @Override
    public List<JobOfferRecord> findForDigest(LocalDate today) {
        return bySourceUrl.values().stream()
                .filter(offer -> offer.publishedAt() != null)
                .filter(offer -> offer.publishedAt().toLocalDate().equals(today))
                .toList();
    }

    @Override
    public synchronized boolean updateStatusBySourceUrl(String sourceUrl, OfferStatus newStatus) {
        JobOfferRecord current = bySourceUrl.get(sourceUrl);
        if (current == null || (newStatus == OfferStatus.SENT
                && current.status() != OfferStatus.NEW && current.status() != OfferStatus.ANALYZED)) return false;

        JobOfferRecord updated = current.withStatus(newStatus);
        bySourceUrl.put(sourceUrl, updated);
        byFingerprint.put(updated.fingerprint(), updated);
        return true;
    }

    @Override
    public Optional<JobOfferRecord> findBySourceUrl(String sourceUrl) {
        return Optional.ofNullable(bySourceUrl.get(sourceUrl));
    }

    @Override
    public List<JobOfferRecord> findByStatus(OfferStatus status) {
        return bySourceUrl.values().stream()
                .filter(offer -> offer.status() == status)
                .toList();
    }
}
