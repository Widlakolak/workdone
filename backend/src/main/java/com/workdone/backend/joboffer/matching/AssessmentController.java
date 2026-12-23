package com.workdone.backend.joboffer.matching;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.configuration.ConfigurationException;
import com.workdone.backend.joboffer.matching.semantic.SemanticService;
import com.workdone.backend.joboffer.storage.AssessmentHistory;
import com.workdone.backend.joboffer.storage.OfferStore;
import com.workdone.backend.profile.storage.CandidateConflict;
import com.workdone.backend.profile.storage.CandidateStore;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.List;
import java.util.UUID;
import java.time.ZoneOffset;

@RestController
@RequestMapping("/api/admin/assessments")
@RequiredArgsConstructor
public class AssessmentController {
    private final OfferStore offers;
    private final StructuredMatching matching;
    private final AssessmentHistory history;
    private final CandidateStore candidates;

    @ModelAttribute
    void disableCache(HttpServletResponse response) { response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store"); }

    public record Evaluation(UUID offerId, long offerRevision, Long savedId, AssessmentBatch assessment) {}
    public record Application(UUID offerId, long offerRevision, long assessmentId, CvRecommendation.Result recommendation) {}
    public record Error(String code) {}

    @GetMapping("/review")
    public List<AssessmentHistory.Review> review(@RequestParam(required = false) Long before,
                                                  @RequestParam(defaultValue = "10") int limit,
                                                  @RequestParam(defaultValue = "false") boolean includeCurrent) {
        return history.review(cursor(before, limit), limit, includeCurrent);
    }

    @PostMapping("/{offerId}/revisions/{offerRevision}/reassess")
    @ResponseStatus(HttpStatus.CREATED)
    public Evaluation reassess(@PathVariable UUID offerId, @PathVariable long offerRevision) {
        var batch = matching.reassess(offer(offerId, offerRevision))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT));
        long id = history.saveReview(offerId, offerRevision, batch)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT));
        return new Evaluation(offerId, offerRevision, id, batch);
    }

    @GetMapping("/semantic")
    public SemanticService.Health semanticHealth() {
        return matching.semanticHealth();
    }

    @GetMapping("/{offerId}")
    public AssessmentHistory.Current current(@PathVariable UUID offerId) {
        return history.current(offerId).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @GetMapping("/{offerId}/revisions/{offerRevision}")
    public List<AssessmentHistory.Reference> history(@PathVariable UUID offerId, @PathVariable long offerRevision,
                                                       @RequestParam(required = false) Long before,
                                                       @RequestParam(defaultValue = "10") int limit) {
        offer(offerId, offerRevision);
        return history.history(offerId, offerRevision, cursor(before, limit), limit);
    }

    @GetMapping("/{offerId}/revisions/{offerRevision}/cv-recommendation")
    public Application recommendCv(@PathVariable UUID offerId, @PathVariable long offerRevision,
                                   @RequestParam long assessmentId) {
        if (assessmentId < 1) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        var offer = offer(offerId, offerRevision);
        var assessment = history.selection(offerId, offerRevision, assessmentId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (assessment.status() != AssessmentBatch.Status.RECOMMENDATION)
            throw new ResponseStatusException(HttpStatus.CONFLICT);
        var approved = candidates.version(assessment.candidateVersion());
        var result = CvRecommendation.recommend(offer, candidates.applicationDocuments(), approved.entries(),
                assessment.evaluatedAt().atOffset(ZoneOffset.UTC).toLocalDate());
        return new Application(offerId, offerRevision, assessment.id(), result);
    }

    @GetMapping("/{offerId}/legacy")
    public List<AssessmentHistory.Legacy> legacy(@PathVariable UUID offerId, @RequestParam(required = false) Long before,
                                                 @RequestParam(defaultValue = "10") int limit) {
        current(offerId);
        return history.legacy(offerId, cursor(before, limit), limit);
    }

    @PostMapping("/{offerId}/revisions/{offerRevision}/preview")
    public Evaluation preview(@PathVariable UUID offerId, @PathVariable long offerRevision,
                              @RequestParam int configurationRevision, @RequestParam int candidateVersion,
                              @RequestParam(defaultValue = "false") boolean semantic) {
        var offer = offer(offerId, offerRevision);
        return new Evaluation(offerId, offerRevision, null,
                evaluate(offer, offerRevision, configurationRevision, candidateVersion, semantic));
    }

    @PostMapping("/{offerId}/revisions/{offerRevision}/evaluate")
    @ResponseStatus(HttpStatus.CREATED)
    public Evaluation save(@PathVariable UUID offerId, @PathVariable long offerRevision,
                           @RequestParam int configurationRevision, @RequestParam int candidateVersion) {
        var offer = offer(offerId, offerRevision);
        var assessment = evaluate(offer, offerRevision, configurationRevision, candidateVersion, false);
        return new Evaluation(offerId, offerRevision, history.saveManual(offerId, offerRevision, assessment), assessment);
    }

    @PostMapping("/{offerId}/revisions/{offerRevision}/requeue")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void requeue(@PathVariable UUID offerId, @PathVariable long offerRevision) {
        offer(offerId, offerRevision);
        if (!offers.requeue(offerId, offerRevision)) throw new ResponseStatusException(HttpStatus.CONFLICT);
    }

    private JobOfferRecord offer(UUID offerId, long revision) {
        if (revision < 1) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        return offers.findRevision(offerId, revision).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    private AssessmentBatch evaluate(JobOfferRecord offer, long offerRevision, int configurationRevision,
                                     int candidateVersion, boolean semantic) {
        if (configurationRevision < 1 || candidateVersion < 1) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        try {
            return semantic ? matching.semanticPreview(offer, offerRevision, configurationRevision, candidateVersion)
                    : matching.preview(offer, configurationRevision, candidateVersion);
        } catch (ConfigurationException error) {
            throw new ResponseStatusException(error.reason() == ConfigurationException.Reason.NOT_FOUND
                    ? HttpStatus.NOT_FOUND : HttpStatus.BAD_REQUEST);
        } catch (CandidateConflict error) {
            throw new ResponseStatusException(error.reason() == CandidateConflict.Reason.MISSING
                    ? HttpStatus.NOT_FOUND : HttpStatus.BAD_REQUEST);
        }
    }

    private static long cursor(Long before, int limit) {
        if (before != null && before < 1 || limit < 1 || limit > 20) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        return before == null ? Long.MAX_VALUE : before;
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<Error> status(ResponseStatusException error) {
        var status = HttpStatus.valueOf(error.getStatusCode().value());
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(new Error(status.name()));
    }

    @ExceptionHandler({MissingServletRequestParameterException.class, MethodArgumentTypeMismatchException.class})
    ResponseEntity<Error> invalidRequest() {
        return status(new ResponseStatusException(HttpStatus.BAD_REQUEST));
    }

    @ExceptionHandler({DataAccessException.class, IllegalStateException.class})
    ResponseEntity<Error> unavailable() {
        return status(new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE));
    }
}
