package com.workdone.backend.joboffer.matching;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.joboffer.storage.AssessmentHistory;
import com.workdone.backend.profile.storage.CandidateStore;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class NotificationRecommendation {
    private final CandidateStore candidates;
    private final AssessmentHistory history;
    private final Clock clock;

    public record Snapshot(String status, Instant selectedAt, Integer candidateVersion, UUID documentId,
                           UUID revisionId, Integer parserVersion, String label, String gaps, int review) {}

    // Savepoint chroni rezerwację także po błędzie odczytu dokumentów z PostgreSQL.
    @Transactional(propagation = Propagation.NESTED)
    public Snapshot select(JobOfferRecord offer, long revision, long batch) {
        var assessment = history.selection(UUID.fromString(offer.id()), revision, batch).orElseThrow();
        if (assessment.status() != AssessmentBatch.Status.RECOMMENDATION) throw new IllegalStateException();
        var documents = candidates.applicationDocuments();
        var result = CvRecommendation.recommend(offer, documents, candidates.version(assessment.candidateVersion()).entries(),
                assessment.evaluatedAt().atOffset(ZoneOffset.UTC).toLocalDate());
        var cv = result.cv();
        var selected = cv == null ? null : documents.stream()
                .filter(doc -> doc.revision().id().equals(cv.revisionId())).findFirst().orElseThrow();
        var gaps = result.gaps().stream().map(CvRecommendation.Finding::requirement)
                .distinct().limit(3).collect(Collectors.joining(", "));
        String label = selected == null ? "zaktualizuj CV" : "nr " + (documents.indexOf(selected) + 1)
                + " " + cv.language() + " " + selected.metadata().focus().stream().limit(2)
                .map(Enum::name).collect(Collectors.joining(", "));
        return new Snapshot(result.status().name(), clock.instant(), assessment.candidateVersion(),
                cv == null ? null : cv.documentId(), cv == null ? null : cv.revisionId(),
                selected == null ? null : selected.revision().parserVersion(), label.strip(), gaps,
                result.classificationReview().size());
    }
}
