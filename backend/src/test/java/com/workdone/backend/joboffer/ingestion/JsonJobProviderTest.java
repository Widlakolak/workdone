package com.workdone.backend.joboffer.ingestion;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.util.ProviderCallExecutor;
import com.workdone.backend.common.util.ProviderErrorMetrics;
import com.workdone.backend.common.util.ProviderRunMetrics;
import com.workdone.backend.joboffer.analysis.TechStackExtractor;
import com.workdone.backend.joboffer.ingestion.jobicy.JobicyJobProvider;
import com.workdone.backend.joboffer.eligibility.RemunerationParser;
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
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class JsonJobProviderTest {
    private final AnnotationConfigApplicationContext mappers = new AnnotationConfigApplicationContext(
            TechStackExtractor.class, JobicyMapperImpl.class, RemotiveMapperImpl.class);
    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer http = MockRestServiceServer.bindTo(builder).build();
    private final ProviderCallExecutor executor = new ProviderCallExecutor(new ProviderErrorMetrics(), Clock.systemUTC());

    @AfterEach
    void closeContext() { mappers.close(); }

    @Test
    void remotiveUsesBroadQueryRetainsRestrictionsAndPollsOnce() {
        var provider = new RemotiveJobProvider(builder, new RemotiveProperties("https://remotive.example.test/api", true),
                mappers.getBean(RemotiveMapperImpl.class), executor);
        var metrics = new ProviderRunMetrics();
        var onsite = SearchContext.builder().remoteOnly(false).location("Fixture").build();
        var remote = SearchContext.builder().remoteOnly(true).location("Fixture").build();
        http.expect(requestTo("https://remotive.example.test/api/remote-jobs?limit=100"))
                .andRespond(withSuccess("""
                        {"jobs":[null,{"id":7,"title":"Support","url":"https://jobs.example.test/7","description":"Synthetic",
                            "candidate_required_location":"UK only","category":"Customer Service","job_type":"full_time",
                            "publication_date":"2025-01-02T03:04:05","salary":"£30k"}]}
                        """, MediaType.APPLICATION_JSON));
        assertThat(provider.fetchOffers(onsite, metrics)).isEmpty();
        assertThat(provider.fetchOffers(remote, metrics)).singleElement().satisfies(offer -> {
            assertThat(offer.sourcePlatform()).isEqualTo("REMOTIVE");
            assertThat(offer.sourceUrl()).isEqualTo("https://jobs.example.test/7");
            assertThat(offer.sourceMetadata().candidateLocation()).isEqualTo("UK only");
            assertThat(offer.sourceMetadata().categories()).containsExactly("Customer Service");
            assertThat(offer.sourceMetadata().employmentTypes()).containsExactly("full_time");
            assertThat(offer.publishedAt()).isNull();
            assertThat(offer.sourceDate()).isEqualTo("2025-01-02T03:04:05");
            assertThat(offer.salaryRange()).isEqualTo("£30k");
        });
        assertThat(provider.fetchOffers(new SearchContext(List.of(), "Elsewhere", true, null, null), metrics)).isEmpty();
        http.verify();
        assertThat(metrics.snapshot().get("REMOTIVE").total().counts())
                .containsEntry(REQUESTS, 1L).containsEntry(COOLDOWN_SKIPS, 1L).containsEntry(INVALID_OFFERS, 1L);
    }

    @Test
    void remotiveSupportsExplicitCategoryAndSearchWithEmptyResult() {
        var provider = new RemotiveJobProvider(builder,
                new RemotiveProperties("https://remotive.example.test/api", true, "data", "data quality", 25),
                mappers.getBean(RemotiveMapperImpl.class), executor);
        var context = new SearchContext(List.of("analyst"), null, true, 10, null);
        http.expect(requestTo("https://remotive.example.test/api/remote-jobs?limit=10&category=data&search=data%20quality"))
                .andRespond(withSuccess("{\"jobs\":[]}", MediaType.APPLICATION_JSON));
        var metrics = new ProviderRunMetrics();
        assertThat(provider.fetchOffers(context, metrics)).isEmpty();
        assertThat(metrics.snapshot().get("REMOTIVE").total().counts()).containsEntry(SUCCESSFUL_REQUESTS, 1L);
        http.verify();
    }

    @Test
    void jobicyUsesConfiguredParametersAndRetainsOffersAcrossKeywords() {
        var provider = new JobicyJobProvider(builder,
                new JobicyProperties("https://jobicy.example.test/api/v2/remote-jobs", true, 50, "europe", "engineering", "data analyst"),
                mappers.getBean(JobicyMapperImpl.class), executor);
        var metrics = new ProviderRunMetrics();
        var context = new SearchContext(List.of("java"), "Fixture", true, 2, null);
        http.expect(requestTo("https://jobicy.example.test/api/v2/remote-jobs?count=2&geo=europe&industry=engineering&tag=data%20analyst"))
                .andRespond(withSuccess("""
                        {"jobs":[{"id":1,"jobTitle":"Java","jobGeo":"Anywhere","jobType":["Full-Time"],"jobLevel":"Senior",
                            "salaryMin":40000,"salaryMax":50000,"salaryCurrency":"EUR","salaryPeriod":"annual",
                            "companyLogo":false,"url":"https://jobs.example.test/1"},
                            {"id":2,"jobTitle":"Go","jobGeo":"Germany","url":"https://jobs.example.test/2"},
                            {"id":3,"jobTitle":"Extra","url":"https://jobs.example.test/3"}]}
                        """, MediaType.APPLICATION_JSON));
        var results = provider.fetchOffers(context, metrics);
        assertThat(results).extracting(JobOfferRecord::title).containsExactly("Java", "Go");
        assertThat(results.getFirst().sourceMetadata().candidateLocation()).isEqualTo("Anywhere");
        assertThat(results.getFirst().sourceMetadata().employmentTypes()).containsExactly("Full-Time");
        assertThat(results.getFirst().sourceMetadata().seniority()).isEqualTo("Senior");
        assertThat(results.getFirst().rawSalary()).containsEntry("salaryPeriod", "annual").containsEntry("salaryMin", "40000")
                .containsEntry("salaryMax", "50000").containsEntry("salaryCurrency", "EUR");
        var pay = RemunerationParser.parse(results.getFirst());
        assertThat(pay.status()).isEqualTo(RemunerationParser.Status.PARTIAL);
        assertThat(pay.alternatives()).singleElement().satisfies(range -> {
            assertThat(range.source()).isEqualTo(RemunerationParser.Source.PROVIDER_FIELDS);
            assertThat(range.period().name()).isEqualTo("ANNUAL");
            assertThat(range.basis()).isNull();
            assertThat(range.contract()).isNull();
        });
        assertThat(results.getLast().sourceMetadata().candidateLocation()).isEqualTo("Germany");
        assertThat(results.getLast().rawSalary()).isNull();
        var other = new SearchContext(List.of("data analyst"), "Elsewhere", true, 2, null);
        assertThat(provider.requestKey(context)).isEqualTo(provider.requestKey(other));
        assertThat(provider.fetchOffers(other, metrics)).isEmpty();
        assertThat(metrics.snapshot().get("JOBICY").total().counts()).containsEntry(OFFERS_OMITTED, 1L)
                .containsEntry(COOLDOWN_SKIPS, 1L).containsEntry(REQUESTS, 1L);
        http.verify();
    }
}
