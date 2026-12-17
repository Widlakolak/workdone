package com.workdone.backend.profile.storage;

import com.workdone.backend.profile.domain.CandidateDocuments.Observation;
import com.workdone.backend.profile.domain.CandidateDocuments.ApplicationDocument;
import com.workdone.backend.profile.domain.CandidateDocuments.Classification;
import com.workdone.backend.profile.domain.CandidateDocuments.Revision;
import com.workdone.backend.profile.domain.CandidateDocuments.ScanResult;
import com.workdone.backend.profile.domain.CandidateDocuments.Source;
import com.workdone.backend.profile.domain.CandidateReview;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CandidateStore {
    record Draft(long revision, int schemaVersion, Instant updatedAt, List<CandidateReview.Entry> entries,
                 List<CandidateReview.Conflict> conflicts) {}

    record Version(int version, int schemaVersion, int representationVersion, Instant createdAt,
                   List<CandidateReview.Entry> entries) {}
    record Summary(int version, int schemaVersion, Instant createdAt) {}
    record Pointer(int version, long activationVersion) {}

    record Edit(Long expectedRevision, List<CandidateReview.Entry> entries) {
        public Edit { precondition(expectedRevision); }
    }
    record Approval(Long expectedRevision, Long expectedActivationVersion) {
        public Approval {
            precondition(expectedRevision);
            precondition(expectedActivationVersion);
        }
    }
    record Restore(Long expectedActivationVersion) {
        public Restore { precondition(expectedActivationVersion); }
    }

    private static void precondition(Long value) {
        if (value == null || value < 0) throw new CandidateConflict(CandidateConflict.Reason.VALIDATION);
    }

    Optional<Draft> draft();
    Draft edit(Edit edit);
    ScanResult saveScan(long expectedRevision, List<Observation> observations);
    boolean hasRevision(String hash);
    List<Source> sources(int limit, int offset);
    Revision documentRevision(UUID id);
    List<ApplicationDocument> applicationDocuments();
    void confirmClassification(UUID revisionId, Classification classification);
    Pointer approve(Approval approval);
    Pointer restore(int version, Restore restore);
    Optional<Pointer> active();
    Version version(int version);
    List<Summary> history(int limit, int before);
}
