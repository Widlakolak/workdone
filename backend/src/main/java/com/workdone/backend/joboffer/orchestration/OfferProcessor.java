package com.workdone.backend.joboffer.orchestration;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.joboffer.analysis.AiExecutionPolicy.RunBudget;
import com.workdone.backend.joboffer.analysis.DynamicConfigService;
import com.workdone.backend.joboffer.analysis.MatchingBand;
import com.workdone.backend.joboffer.analysis.OfferAnalysisFacade;
import com.workdone.backend.joboffer.analysis.OfferClassificationService;
import com.workdone.backend.joboffer.analysis.OfferMatchingService;
import com.workdone.backend.joboffer.analysis.OfferPriorityService;
import com.workdone.backend.joboffer.analysis.OfferScoringResult;
import com.workdone.backend.joboffer.storage.OfferVectorStore;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class OfferProcessor {
    private final OfferVectorStore vectorStore;
    private final OfferClassificationService classification;
    private final OfferPriorityService priority;
    private final OfferAnalysisFacade aiAnalysis;
    private final OfferMatchingService matching;
    private final DynamicConfigService config;

    public JobOfferRecord prepare(JobOfferRecord offer, float[] candidateVector, float[] offerVector) {
        double similarity = vectorStore.calculateCosineSimilarity(candidateVector, offerVector);
        double localScore = Double.isFinite(similarity) ? Math.clamp(similarity, 0, 1) * 100 : 0;
        boolean strict = matching.passesMustHave(offer);
        if (!strict && !matching.passesCoreMustHave(offer) && localScore < config.getThresholds().semantic()) {
            return null;
        }
        if (!strict) localScore *= 0.90;
        return offer.withMatchingScore(localScore).withPriorityScore(null);
    }

    public JobOfferRecord grade(JobOfferRecord offer) {
        return offer.withPriorityScore(priority.calculate(offer));
    }

    public MatchingBand band(JobOfferRecord graded) {
        return classification.classify(graded.priorityScore());
    }

    public OfferScoringResult analyze(JobOfferRecord offer, RunBudget budget) {
        var metadata = offer.sourceMetadata();
        if (metadata != null && metadata.employerPosting() != null) return OfferScoringResult.localOnly();
        return aiAnalysis.analyzeOffer(offer, budget);
    }
}
