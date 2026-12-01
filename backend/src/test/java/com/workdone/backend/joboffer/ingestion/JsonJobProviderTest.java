package com.workdone.backend.joboffer.ingestion;

import com.workdone.backend.common.util.ProviderCallExecutor;
import com.workdone.backend.common.util.ProviderErrorMetrics;
import com.workdone.backend.common.util.ProviderRunMetrics;
import com.workdone.backend.joboffer.analysis.LocationGuard;
import com.workdone.backend.joboffer.analysis.TechStackExtractor;
import com.workdone.backend.joboffer.ingestion.jobicy.JobicyJobProvider;
import com.workdone.backend.joboffer.ingestion.jobicy.JobicyMapperImpl;
import com.workdone.backend.joboffer.ingestion.jobicy.JobicyProperties;
import com.workdone.backend.joboffer.ingestion.remotive.RemotiveJobProvider;
import com.workdone.backend.joboffer.ingestion.remotive.RemotiveMapperImpl;
import com.workdone.backend.joboffer.ingestion.remotive.RemotiveProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.time.Clock;
import java.util.List;

import static com.workdone.backend.common.util.ProviderRunMetrics.Counter.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class JsonJobProviderTest {
    private final AnnotationConfigApplicationContext mappers = new AnnotationConfigApplicationContext(
            TechStackExtractor.class, JobicyMapperImpl.class, RemotiveMapperImpl.class);
    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer http = MockRestServiceServer.bindTo(builder).build();
    private final ProviderCallExecutor executor = new ProviderCallExecutor(new ProviderErrorMetrics(), Clock.systemUTC());
    private final LocationGuard location = mock(LocationGuard.class);

    @AfterEach
    void closeContext() {
        mappers.close();
    }

    @Test
    void remotiveUsesItsApiBaseAndSkipsOnsiteContexts() {
        var provider = new RemotiveJobProvider(builder, new RemotiveProperties("https://remotive.example.test/api", true),
                mappers.getBean(RemotiveMapperImpl.class), location, executor);
        var metrics = new ProviderRunMetrics();
        var onsite = SearchContext.builder().remoteOnly(false).location("Fixture").build();
        var remote = SearchContext.builder().remoteOnly(true).location("Fixture").build();
        http.expect(requestTo("https://remotive.example.test/api/remote-jobs?category=software-dev"))
                .andRespond(withSuccess("""
                        {"jobs":[{"title":"Java","url":"https://jobs.example.test/1","description":"Java"}]}
                        """, MediaType.APPLICATION_JSON));
        assertThat(provider.fetchOffers(onsite, metrics)).isEmpty();
        assertThat(provider.fetchOffers(remote, metrics)).isEmpty();
        http.verify();
        assertThat(metrics.snapshot().get("REMOTIVE").total().counts())
                .containsEntry(REQUESTS, 1L).containsEntry(SUCCESSFUL_REQUESTS, 1L)
                .containsEntry(RECEIVED_OFFERS, 1L).containsEntry(LOCATION_FILTERED, 1L)
                .containsEntry(RETURNED_OFFERS, 0L);
        assertThat(provider.requestKey(remote)).isEqualTo(provider.requestKey(
                SearchContext.builder().remoteOnly(true).location("Other fixture").build()));
    }

    @Test
    void jobicyCountsItsKeywordRejectsAndSharesEquivalentContexts() {
        var provider = new JobicyJobProvider(builder,
                new JobicyProperties("https://jobicy.example.test/api/v2/remote-jobs", true),
                mappers.getBean(JobicyMapperImpl.class), location, executor);
        when(location.isAccepted(any())).thenReturn(true);
        var metrics = new ProviderRunMetrics();
        var context = SearchContext.builder().location("Fixture").keywords(List.of("java")).build();
        http.expect(requestTo("https://jobicy.example.test/api/v2/remote-jobs?count=50&geo=europe"))
                .andRespond(withSuccess("""
                        {"jobs":[{"jobTitle":"Java","jobDescription":"Spring","url":"https://jobs.example.test/1"},
                                 {"jobTitle":"Go","jobDescription":"Go","url":"https://jobs.example.test/2"}]}
                        """, MediaType.APPLICATION_JSON));
        assertThat(provider.fetchOffers(context, metrics)).singleElement()
                .satisfies(offer -> assertThat(offer.title()).isEqualTo("Java"));
        http.verify();
        assertThat(metrics.snapshot().get("JOBICY").total().counts())
                .containsEntry(REQUESTS, 1L).containsEntry(SUCCESSFUL_REQUESTS, 1L)
                .containsEntry(RECEIVED_OFFERS, 2L).containsEntry(KEYWORD_FILTERED, 1L)
                .containsEntry(RETURNED_OFFERS, 1L);
        assertThat(provider.requestKey(context)).isEqualTo(provider.requestKey(
                SearchContext.builder().remoteOnly(true).location("Other fixture").keywords(List.of("java")).build()));
    }
}
