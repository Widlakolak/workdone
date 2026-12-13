package com.workdone.backend.joboffer.storage;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.joboffer.analysis.MatchingBand;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

@Component
@Profile("test")
public class InMemoryOfferStore implements OfferStore {
    private final Map<String, Entry> exact = new HashMap<>();
    private final Map<String, Entry> canonicals = new HashMap<>();
    private final Map<List<String>, Entry> identities = new HashMap<>();
    private final Map<UUID, Entry> entries = new HashMap<>();
    private final Map<Long, JobOfferRecord> revisions = new HashMap<>();
    private long revision;

    @Override
    public synchronized Observation observe(JobOfferRecord offer) {
        var identity = OfferIdentity.of(offer.sourceUrl(), offer.sourcePlatform(), offer.externalId());
        if (identity == null) return Observation.ignored(ObservationState.INVALID);
        var key = identity.externalId() == null ? null : List.of(identity.namespace(), identity.externalId());
        Entry byUrl = exact.getOrDefault(offer.sourceUrl(), canonicals.get(identity.canonicalUrl()));
        Entry byId = key == null ? null : identities.get(key);
        if (byUrl != null && byId != null && byUrl != byId) return Observation.ignored(ObservationState.CONFLICT);
        Entry entry = byId == null ? byUrl : byId;
        ObservationState result = ObservationState.CREATED;
        if (entry == null) {
            entry = new Entry(UUID.randomUUID());
            entries.put(entry.id, entry);
        } else {
            String owner = OfferIdentity.namespace(entry.offer.sourcePlatform());
            if ((owner != null && identity.namespace() != null && !owner.equals(identity.namespace()))
                    || (key != null && entry.key != null && !entry.key.equals(key))) {
                return Observation.ignored(ObservationState.CONFLICT);
            }
            result = Objects.equals(content(offer), content(entry.offer)) ? ObservationState.UNCHANGED : ObservationState.UPDATED;
        }
        exact.put(offer.sourceUrl(), entry);
        canonicals.put(identity.canonicalUrl(), entry);
        if (key != null) {
            identities.put(key, entry);
            entry.key = key;
        }
        if (result != ObservationState.UNCHANGED) {
            entry.revision = ++revision;
            entry.reset();
            entry.allowed = result == ObservationState.CREATED;
            entry.offer = offer.withId(entry.id.toString());
            revisions.put(entry.revision, entry.offer);
        } else {
            entry.offer = entry.offer.withSourceUrl(offer.sourceUrl());
        }
        return new Observation(result, entry.id, entry.revision);
    }

    private JobOfferRecord content(JobOfferRecord offer) {
        return offer.toBuilder().id(null).externalId(null).matchingScore(null).priorityScore(null)
                .sourceUrl(null).fingerprint(null).ingestionProvider(null).title(lineEndings(offer.title()))
                .companyName(lineEndings(offer.companyName())).location(lineEndings(offer.location()))
                .rawDescription(lineEndings(offer.rawDescription())).build();
    }

    private String lineEndings(String value) {
        return value == null ? null : value.replace("\r\n", "\n").replace('\r', '\n');
    }

    @Override
    public synchronized Optional<JobOfferRecord> findRevision(UUID offerId, long revisionId) {
        return Optional.ofNullable(revisions.get(revisionId)).filter(offer -> offerId.toString().equals(offer.id()));
    }

    @Override
    public synchronized List<Claim> claimPending() {
        Instant now = Instant.now();
        var ready = entries.values().stream().filter(entry -> entry.due != null && !entry.due.isAfter(now))
                .sorted(Comparator.comparing((Entry entry) -> entry.due).thenComparing(entry -> entry.id))
                .limit(BATCH_SIZE).toList();
        var claims = new ArrayList<Claim>();
        for (Entry entry : ready) {
            entry.token = null;
            entry.due = null;
            if (entry.attempt > 0) entry.allowed = false;
            if (entry.attempt == 3) continue;
            entry.attempt++;
            entry.token = UUID.randomUUID();
            entry.due = now.plusSeconds(600);
            claims.add(new Claim(entry.id, entry.revision, entry.token, entry.attempt, entry.offer));
        }
        return claims;
    }

    @Override
    public synchronized Completion finish(Claim claim, ProcessingResult result) {
        Entry entry = entries.get(claim.offerId());
        if (entry == null || !entry.matches(claim) || !entry.due.isAfter(Instant.now())) return Completion.STALE;
        entry.token = null;
        entry.due = null;
        entry.offer = entry.offer.withMatchingScore(result.match()).withPriorityScore(result.priority());
        entry.band = result.band();
        entry.processed = !result.filtered();
        entry.allowed = entry.allowed && entry.processed && entry.attempt == 1 && entry.decision == null && !entry.attempted;
        return entry.allowed ? Completion.NOTIFICATION_ELIGIBLE : Completion.STORED;
    }

    @Override
    public synchronized boolean fail(Claim claim) {
        Entry entry = entries.get(claim.offerId());
        if (entry == null || !entry.matches(claim)) return false;
        entry.token = null;
        entry.allowed = false;
        entry.due = switch (entry.attempt) {
            case 1 -> Instant.now().plusSeconds(60);
            case 2 -> Instant.now().plusSeconds(300);
            default -> null;
        };
        return true;
    }

    @Override
    public synchronized boolean requeue(UUID offerId, long revisionId) {
        Entry entry = entries.get(offerId);
        if (entry == null || entry.revision != revisionId || entry.token != null || entry.attempt == 0) return false;
        entry.reset();
        entry.offer = entry.offer.withMatchingScore(null).withPriorityScore(null);
        return true;
    }

    @Override
    public synchronized boolean decide(String url, Decision decision) {
        return decide(exact.get(url), decision);
    }

    @Override
    public synchronized boolean decideById(UUID offerId, Decision decision) {
        return decide(entries.get(offerId), decision);
    }

    private boolean decide(Entry entry, Decision decision) {
        if (entry == null) return false;
        entry.decision = decision;
        entry.allowed = false;
        return true;
    }

    @Override
    public synchronized List<NotificationCandidate> notificationCandidates(MatchingBand band) {
        return entries.values().stream().filter(entry -> entry.eligible() && entry.band != MatchingBand.ARCHIVED)
                .filter(entry -> band == null || entry.band == band)
                .sorted(Comparator.comparing((Entry entry) -> entry.offer.priorityScore(), Comparator.nullsFirst(Comparator.naturalOrder()))
                        .reversed().thenComparing(entry -> entry.id))
                .limit(20).map(entry -> new NotificationCandidate(entry.revision, entry.offer)).toList();
    }

    @Override
    public synchronized void enqueueDigest(List<List<NotificationCandidate>> parts) {
        parts.forEach(part -> part.forEach(item -> reserveNotification(UUID.fromString(item.offer().id()), item.revisionId())));
    }

    @Override
    public List<NotificationCandidate> profileDigestCandidates(DigestCycle cycle, int limit) {
        throw new UnsupportedOperationException();
    }

    @Override
    public boolean enqueueProfileDigest(DigestCycle cycle, List<List<NotificationCandidate>> parts) {
        throw new UnsupportedOperationException();
    }

    @Override
    public List<NotificationCandidate> lockForDelivery(long notificationId, NotificationRoute route) {
        throw new UnsupportedOperationException("Dispatch requires PostgreSQL");
    }

    @Override
    public synchronized boolean reserveNotification(UUID id, long revisionId) {
        Entry entry = entries.get(id);
        if (entry == null || entry.revision != revisionId || !entry.eligible()) return false;
        entry.attempted = true;
        return true;
    }

    private static class Entry {
        private final UUID id;
        private JobOfferRecord offer;
        private final Map<Long, JobOfferRecord> revisions = new HashMap<>();
    private long revision;
        private List<String> key;
        private Decision decision;
        private Instant due;
        private int attempt;
        private UUID token;
        private MatchingBand band;
        private boolean allowed;
        private boolean processed;
        private boolean attempted;

        Entry(UUID id) { this.id = id; }

        void reset() {
            token = null;
            attempt = 0;
            band = null;
            allowed = false;
            processed = false;
            due = Instant.now();
        }

        boolean matches(Claim claim) { return revision == claim.revisionId() && Objects.equals(token, claim.token()); }
        boolean eligible() { return processed && allowed && !attempted && decision == null; }
    }
}
