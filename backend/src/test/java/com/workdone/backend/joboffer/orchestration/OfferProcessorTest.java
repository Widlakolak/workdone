package com.workdone.backend.joboffer.orchestration;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.joboffer.analysis.*;
import com.workdone.backend.joboffer.storage.OfferVectorStore;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class OfferProcessorTest {
    private final OfferMatchingService matching = mock(OfferMatchingService.class);
    private final OfferPriorityService priority = mock(OfferPriorityService.class);
    private final OfferClassificationService classification = mock(OfferClassificationService.class);
    private final OfferAnalysisFacade experiment = mock(OfferAnalysisFacade.class);
    private final DynamicConfigService config = mock(DynamicConfigService.class);
    private final JobOfferRecord offer = JobOfferRecord.builder().sourceUrl("https://example.test/1").build();
    private final OfferProcessor processor = new OfferProcessor(new OfferVectorStore(null, null), classification,
            priority, experiment, matching, config);

    @Test
    void localCosineIsConvertedOnceAndMissingOrInvalidVectorsAreZero() {
        when(matching.passesMustHave(offer)).thenReturn(true);
        assertThat(processor.prepare(offer, new float[]{1, 0}, new float[]{1, 1}).matchingScore()).isCloseTo(70.71,
                org.assertj.core.data.Offset.offset(0.01));
        assertThat(processor.prepare(offer, null, null).matchingScore()).isZero();
        assertThat(processor.prepare(offer, new float[]{Float.NaN}, new float[]{1}).matchingScore()).isZero();
        assertThat(processor.prepare(offer, null, null).priorityScore()).isNull();
    }

    @Test
    void experimentalScoreCannotReplaceMatchOrPriority() {
        var staged = offer.withMatchingScore(50.0);
        when(priority.calculate(staged)).thenReturn(70.0);
        when(classification.classify(70.0)).thenReturn(MatchingBand.DIGEST);
        when(experiment.analyzeOffer(staged, null)).thenReturn(OfferScoringResult.localOnly());
        var graded = processor.grade(staged);
        assertThat(processor.band(graded)).isEqualTo(MatchingBand.DIGEST);
        assertThat(processor.analyze(staged, null).status()).isEqualTo(OfferScoringResult.Status.LOCAL_ONLY);
        assertThat(graded.matchingScore()).isEqualTo(50.0);
        assertThat(graded.priorityScore()).isEqualTo(70.0);
    }
}
