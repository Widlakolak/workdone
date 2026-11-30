package com.workdone.backend.profile.service;

import com.workdone.backend.ai.embedding.LocalHashEmbeddingModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(OutputCaptureExtension.class)
class CandidateProfileServiceTest {

    @Test
    void refreshBuildsLocalVectorAndDoesNotLogProfileOrParserErrors(CapturedOutput output) {
        CvAggregationService aggregation = mock(CvAggregationService.class);
        var local = new LocalHashEmbeddingModel();
        var service = new CandidateProfileService(aggregation, local);

        String synthetic = "synthetic-person@example.test Java Spring";
        when(aggregation.buildMergedProfile()).thenReturn(synthetic)
                .thenThrow(new IllegalArgumentException("private-file-name and private parser content"));

        assertThat(service.refreshProfile()).isTrue();
        assertThat(service.getCandidateVector()).containsExactly(local.embed(synthetic));
        assertThat(service.getSuggestedKeywords()).isEmpty();
        assertThat(service.refreshProfile()).isFalse();
        assertThat(output.getAll()).contains("Local profile refresh failed")
                .doesNotContain(synthetic, "private-file-name", "private parser content");
    }
}
