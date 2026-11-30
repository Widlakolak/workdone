package com.workdone.backend.joboffer.analysis;

import com.workdone.backend.ai.storage.EmbeddingCacheStore;
import com.workdone.backend.common.util.OfferContentBuilder;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingModel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class PipelineFallbackIntegrationTest {

    @Test
    void shouldReturnEmbeddingFromModel() {
        EmbeddingModel model = mock(EmbeddingModel.class);
        var embeddingService = new OfferEmbeddingService(model, new OfferContentBuilder(), mock(EmbeddingCacheStore.class));
        float[] expected = {0.5f};
        when(model.embed("test")).thenReturn(expected);

        assertThat(embeddingService.embed("test")).isEqualTo(expected);
        verify(model).embed("test");
    }
}
