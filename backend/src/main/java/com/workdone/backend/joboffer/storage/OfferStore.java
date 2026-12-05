package com.workdone.backend.joboffer.storage;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.joboffer.analysis.MatchingBand;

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

    boolean fail(Claim claim);

    boolean requeue(UUID offerId, long revisionId);

    boolean decide(String sourceUrl, Decision decision);

    boolean decideById(UUID offerId, Decision decision);

    List<NotificationCandidate> notificationCandidates(MatchingBand band);

    boolean reserveNotification(UUID offerId, long revisionId);

    enum ObservationState { CREATED, UPDATED, UNCHANGED, CONFLICT, INVALID }

    enum Decision { APPLIED, REJECTED }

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

    record Claim(UUID offerId, long revisionId, UUID token, int attempt, JobOfferRecord offer) {}

    record NotificationCandidate(long revisionId, JobOfferRecord offer) {}

    record ProcessingResult(Double match, Double priority, MatchingBand band, boolean filtered) {
        public static ProcessingResult rejected() {
            return new ProcessingResult(null, null, null, true);
        }
    }
}
