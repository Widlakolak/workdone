package com.workdone.backend.joboffer.orchestration;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.model.OfferStatus;
import com.workdone.backend.joboffer.analysis.AiExecutionPolicy.RunBudget;
import com.workdone.backend.joboffer.analysis.DynamicConfigService;
import com.workdone.backend.joboffer.analysis.MatchingBand;
import com.workdone.backend.joboffer.analysis.OfferAnalysisFacade;
import com.workdone.backend.joboffer.analysis.OfferClassificationService;
import com.workdone.backend.joboffer.analysis.OfferMatchingService;
import com.workdone.backend.joboffer.analysis.OfferPriorityService;
import com.workdone.backend.joboffer.analysis.OfferScoringResult;
import com.workdone.backend.joboffer.notification.DiscordNotifier;
import com.workdone.backend.joboffer.storage.OfferStore;
import com.workdone.backend.joboffer.storage.OfferVectorStore;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

@Slf4j
@Service
@RequiredArgsConstructor
public class OfferProcessor {

    private final OfferStore store;
    private final DiscordNotifier notifier;
    private final OfferVectorStore vectorStore;
    private final OfferClassificationService classificationService;
    private final OfferPriorityService priorityService;
    private final OfferAnalysisFacade aiAnalysisFacade;
    private final OfferMatchingService matchingService;
    private final DynamicConfigService dynamicConfig;

    public ProcessingResult preProcess(JobOfferRecord offer, float[] candidateVector, float[] offerVector) {
        double similarity = vectorStore.calculateCosineSimilarity(candidateVector, offerVector);
        double localScore = Double.isFinite(similarity) ? Math.clamp(similarity, 0, 1) * 100 : 0;

        boolean strictMustHave = matchingService.passesMustHave(offer);
        boolean coreMustHave = matchingService.passesCoreMustHave(offer);
        if (!strictMustHave && !coreMustHave && localScore < dynamicConfig.getThresholds().semantic()) {
            return ProcessingResult.skipped();
        }

        if (!strictMustHave) localScore *= 0.90;
        JobOfferRecord staged = offer.toBuilder().matchingScore(localScore).priorityScore(null)
                .status(OfferStatus.NEW).build();
        return new ProcessingResult(staged, null, persist(staged), null);
    }

    public ProcessingResult complete(JobOfferRecord offer, RunBudget budget) {
        double priority = priorityService.calculate(offer);
        MatchingBand band = classificationService.classify(priority);
        JobOfferRecord finalOffer = offer.toBuilder().priorityScore(priority)
                .status(classificationService.toStatus(band)).build();
        Outcome outcome = persist(finalOffer);
        if (outcome != Outcome.PROCESSED) {
            return new ProcessingResult(finalOffer, band, outcome, null);
        }

        if (band == MatchingBand.INSTANT) {
            notifier.sendInstant(finalOffer);
        }
        // An offer-only assessment cannot replace the local match, priority or notification decision.
        return new ProcessingResult(finalOffer, band, outcome, aiAnalysisFacade.analyzeOffer(offer, budget));
    }

    private Outcome persist(JobOfferRecord offer) {
        try {
            return store.upsert(offer) ? Outcome.PROCESSED : Outcome.UNCHANGED;
        } catch (DataAccessException | IllegalArgumentException e) {
            log.warn("Offer write failed for status {} ({})", offer.status(), e.getClass().getSimpleName());
            return Outcome.WRITE_FAILED;
        }
    }

    public enum Outcome { PROCESSED, FILTERED, WRITE_FAILED, UNCHANGED }

    public record ProcessingResult(JobOfferRecord offer, MatchingBand band, Outcome outcome,
                                   OfferScoringResult analysis) {
        public boolean processed() {
            return outcome == Outcome.PROCESSED;
        }

        public static ProcessingResult skipped() {
            return new ProcessingResult(null, null, Outcome.FILTERED, null);
        }
    }
}
