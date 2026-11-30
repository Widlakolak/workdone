package com.workdone.backend.joboffer.analysis;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.joboffer.analysis.AiExecutionPolicy.RunBudget;
import org.springframework.stereotype.Service;

import java.util.Optional;

@Service
public class OfferAnalysisFacade {

    private final Optional<OfferScoringService> scorer;

    public OfferAnalysisFacade(Optional<OfferScoringService> scorer) {
        this.scorer = scorer;
    }

    public OfferScoringResult analyzeOffer(JobOfferRecord offer, RunBudget budget) {
        // Historical fingerprint-only cache entries are not valid for this assessment.
        return scorer.map(service -> service.score(offer, budget)).orElseGet(OfferScoringResult::localOnly);
    }
}
