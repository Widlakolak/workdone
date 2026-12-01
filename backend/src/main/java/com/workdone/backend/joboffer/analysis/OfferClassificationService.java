package com.workdone.backend.joboffer.analysis;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class OfferClassificationService {

    private final DynamicConfigService dynamicConfig;

    public MatchingBand classify(Double score) {
        if (score == null || !Double.isFinite(score) || score < 0 || score > 100) return MatchingBand.ARCHIVED;
        ScoreThresholds thresholds = dynamicConfig.getThresholds();
        if (score >= thresholds.instant()) return MatchingBand.INSTANT;
        if (score >= thresholds.digest()) return MatchingBand.DIGEST;
        if (score >= thresholds.archive()) return MatchingBand.TRACKING;
        return MatchingBand.ARCHIVED;
    }
}
