package com.workdone.backend.joboffer.orchestration;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.model.OfferStatus;
import com.workdone.backend.joboffer.analysis.*;
import com.workdone.backend.joboffer.notification.DiscordNotifier;
import com.workdone.backend.joboffer.storage.OfferStore;
import com.workdone.backend.joboffer.storage.OfferVectorStore;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class OfferProcessorTest {

    private final OfferStore store = mock(OfferStore.class);
    private final DiscordNotifier notifier = mock(DiscordNotifier.class);
    private final OfferClassificationService classification = mock(OfferClassificationService.class);
    private final OfferPriorityService priority = mock(OfferPriorityService.class);
    private final OfferAnalysisFacade experiment = mock(OfferAnalysisFacade.class);
    private final OfferMatchingService matching = mock(OfferMatchingService.class);
    private final DynamicConfigService config = mock(DynamicConfigService.class);
    private final OfferProcessor processor = new OfferProcessor(store, notifier, new OfferVectorStore(null, null),
            classification, priority, experiment, matching, config);
    private final JobOfferRecord offer = JobOfferRecord.builder().sourceUrl("https://fixture.test/job").build();

    @Test
    void localCosineIsConvertedOnceAndMissingOrInvalidVectorsAreZero() {
        when(matching.passesMustHave(offer)).thenReturn(true);
        when(store.upsert(any())).thenReturn(true);
        float[] local = {1, 0};

        assertThat(processor.preProcess(offer, local, new float[]{1, 1}).offer().matchingScore())
                .isCloseTo(70.71, org.assertj.core.data.Offset.offset(0.01));
        for (float[] invalid : new float[][]{null, {0, 0}, {-1, 0}, {Float.NaN, 0}}) {
            assertThat(processor.preProcess(offer, local, invalid).offer().matchingScore()).isZero();
        }
        assertThat(processor.preProcess(offer, local, local).offer().matchingScore()).isEqualTo(100);
    }

    @Test
    void failedStagingIsReportedAndPriorityRemainsUnset() {
        when(matching.passesMustHave(offer)).thenReturn(true);
        when(store.upsert(any())).thenThrow(new DataAccessResourceFailureException("private synthetic details"));

        var result = processor.preProcess(offer, null, null);

        assertThat(result.outcome()).isEqualTo(OfferProcessor.Outcome.WRITE_FAILED);
        assertThat(result.processed()).isFalse();
        assertThat(result.offer().priorityScore()).isNull();
        verifyNoInteractions(experiment, notifier);
    }

    @Test
    void experimentalScoreCannotReplaceMatchOrPriority() {
        JobOfferRecord staged = offer.withMatchingScore(50.0).withStatus(OfferStatus.NEW);
        when(store.upsert(any())).thenReturn(true);
        when(priority.calculate(staged)).thenReturn(70.0);
        when(classification.classify(70.0)).thenReturn(MatchingBand.DIGEST);
        when(classification.toStatus(MatchingBand.DIGEST)).thenReturn(OfferStatus.ANALYZED);
        when(experiment.analyzeOffer(staged, null)).thenReturn(new OfferScoringResult(
                OfferScoringResult.Status.AI, null, com.workdone.backend.ai.model.OfferAiClient.Id.GROQ,
                "synthetic-model", 100.0));

        var result = processor.complete(staged, null);

        assertThat(result.offer().matchingScore()).isEqualTo(50.0);
        assertThat(result.offer().priorityScore()).isEqualTo(70.0);
        assertThat(result.analysis().score()).isEqualTo(100.0);
        verify(store).upsert(result.offer());
        verifyNoInteractions(notifier);
    }
}
