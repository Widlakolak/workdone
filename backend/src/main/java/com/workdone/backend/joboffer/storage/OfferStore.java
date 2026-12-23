package com.workdone.backend.joboffer.storage;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.configuration.SearchProfile;
import com.workdone.backend.joboffer.analysis.MatchingBand;
import com.workdone.backend.joboffer.eligibility.Eligibility;
import com.workdone.backend.joboffer.matching.AssessmentBatch;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OfferStore {
    int BATCH_SIZE = 32;

    Observation observe(JobOfferRecord offer);

    default boolean markProviderUnavailable(String sourceUrl, String namespace) { return false; }

    Optional<JobOfferRecord> findRevision(UUID offerId, long revisionId);

    List<Claim> claimPending();

    Completion finish(Claim claim, ProcessingResult result);

    default Completion finishStructured(Claim claim, AssessmentBatch assessment) {
        throw new UnsupportedOperationException();
    }

    boolean fail(Claim claim);

    boolean requeue(UUID offerId, long revisionId);

    boolean decide(String sourceUrl, Decision decision);

    boolean decideById(UUID offerId, Decision decision);

    List<NotificationCandidate> notificationCandidates(MatchingBand band);

    void enqueueDigest(List<List<NotificationCandidate>> parts);

    List<NotificationCandidate> profileDigestCandidates(DigestCycle cycle, int limit);

    boolean enqueueProfileDigest(DigestCycle cycle, List<List<NotificationCandidate>> parts);

    List<NotificationCandidate> lockForDelivery(long notificationId, NotificationRoute route);

    boolean reserveNotification(UUID offerId, long revisionId);

    default boolean reserveNotification(UUID offerId, long revisionId, NotificationRoute route) {
        return reserveNotification(offerId, revisionId);
    }

    enum ObservationState { CREATED, UPDATED, UNCHANGED, CONFLICT, INVALID }

    enum Decision { APPLIED, REJECTED }
    enum NotificationRoute { INSTANT, PENDING, DIGEST, LEGACY_FALLBACK }

    enum Completion {
        STALE, STORED, NOTIFICATION_ELIGIBLE;

        public boolean stored() {
            return this != STALE;
        }
    }

    record Observation(ObservationState state, UUID offerId, long revisionId) {
        public static Observation ignored(ObservationState state) {
            return new Observation(state, null, 0);
        }
    }

    record Claim(UUID offerId, long revisionId, UUID token, int attempt, JobOfferRecord offer, java.time.Instant leaseUntil) {
        public Claim(UUID offerId, long revisionId, UUID token, int attempt, JobOfferRecord offer) {
            this(offerId, revisionId, token, attempt, offer, null);
        }
    }

    record DigestCycle(UUID profileId, long activationVersion, LocalDate date, Instant dueAt) {}

    record NotificationCandidate(long revisionId, JobOfferRecord offer, Eligibility.Outcome eligibility,
                                 SearchProfile.Key profile, String cv, String evidence) {
        public NotificationCandidate(long revisionId, JobOfferRecord offer, Eligibility.Outcome eligibility,
                                     SearchProfile.Key profile) {
            this(revisionId, offer, eligibility, profile, "", "");
        }

        public NotificationCandidate(long revisionId, JobOfferRecord offer, Eligibility.Outcome eligibility) {
            this(revisionId, offer, eligibility, null);
        }

        public NotificationCandidate(long revisionId, JobOfferRecord offer) { this(revisionId, offer, null); }
    }

    record ProcessingResult(Double match, Double priority, MatchingBand band, boolean filtered) {
        public static ProcessingResult rejected() {
            return new ProcessingResult(null, null, null, true);
        }
    }
}
