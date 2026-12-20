package com.workdone.backend.joboffer.ingestion.jooble;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.util.ProviderCallExecutor;
import com.workdone.backend.common.util.ProviderErrorMetrics;
import com.workdone.backend.common.util.ProviderRunMetrics;
import com.workdone.backend.common.util.ProviderPollStore;
import com.workdone.backend.configuration.Preferences.Priority;
import com.workdone.backend.configuration.SearchProfile.Key;
import com.workdone.backend.joboffer.ingestion.SearchPlanner;
import com.workdone.backend.joboffer.analysis.TechStackExtractor;
import com.workdone.backend.joboffer.ingestion.SearchContext;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mapstruct.factory.Mappers;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static com.workdone.backend.common.util.ProviderRunMetrics.Counter.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

@ExtendWith(OutputCaptureExtension.class)
class JoobleJobProviderTest {

    private JoobleJobProvider joobleProvider;
    private MockRestServiceServer mockServer;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final JoobleMapper joobleMapper = Mappers.getMapper(JoobleMapper.class);
    private final TechStackExtractor techStackExtractor = new TechStackExtractor(); // Prawdziwy ekstraktor, bo jest bezstanowy
    private final ProviderCallExecutor callExecutor = new ProviderCallExecutor(new ProviderErrorMetrics(), Clock.systemUTC());

    @BeforeEach
    void setUp() {
        // Ręcznie wstrzykujemy zależność do mapera MapStructa, bo w teście jednostkowym Spring go nie zestawia
        ReflectionTestUtils.setField(joobleMapper, "techStackExtractor", techStackExtractor);

        JoobleProperties.Filters filters = new JoobleProperties.Filters(List.of("java"), "Lodz", true);
        JoobleProperties properties = new JoobleProperties(true, "dummy-key-123", "https://jooble.example.test/api/", null, filters);
        

        RestClient.Builder restClientBuilder = RestClient.builder();
        mockServer = MockRestServiceServer.bindTo(restClientBuilder).build();

        joobleProvider = new JoobleJobProvider(restClientBuilder, properties, joobleMapper, callExecutor);
    }

    @Test
    void rotatesAcrossActualFirstPagesWhenPaginationConsumesTheHttpBudget() {
        var history = new java.util.HashMap<String, ProviderPollStore.SearchAttempt>();
        var store = org.mockito.Mockito.mock(ProviderPollStore.class);
        org.mockito.Mockito.when(store.searchAttempts("JOOBLE")).thenAnswer(call -> Map.copyOf(history));
        var order = new java.util.ArrayList<SearchContext>();
        for (var profile : Key.values()) {
            var priority = profile == Key.QA_TESTING ? Priority.MAIN : Priority.LOW;
            for (int slot = 0; slot < 2; slot++) {
                order.add(new SearchContext(List.of(profile.name(), "related role"), "City " + slot,
                        false, 100, null, SearchContext.Target.EMPLOYMENT, profile, priority, slot));
            }
        }
        // One successful logical search uses three pages even when few results are mapped.
        var attempted = new java.util.HashSet<String>();
        var tick = new java.util.concurrent.atomic.AtomicLong();
        org.mockito.Mockito.doAnswer(call -> {
            Map<String, String> attempts = call.getArgument(1);
            var time = java.time.Instant.EPOCH.plusSeconds(tick.incrementAndGet());
            attempts.forEach((slot, signature) -> {
                history.put(slot, new ProviderPollStore.SearchAttempt(signature, time));
                if (slot.contains("/")) attempted.add(slot);
            });
            return null;
        }).when(store).recordSearchAttempts(org.mockito.ArgumentMatchers.eq("JOOBLE"), org.mockito.ArgumentMatchers.anyMap());

        for (int cycle = 0; cycle < 2 * (Key.values().length - 1); cycle++) {
            mockServer.reset();
            var metrics = new ProviderRunMetrics();
            var plan = SearchPlanner.plan(List.of(joobleProvider), order, metrics, store);
            assertThat(plan).hasSize(4);
            if (cycle == 0) assertThat(plan.getFirst().query().profile()).isEqualTo(Key.QA_TESTING);
            assertThat(plan).extracting(request -> request.criteria().getFirst().priority())
                    .containsExactly(Priority.MAIN, Priority.LOW, Priority.MAIN, Priority.LOW);
            for (var request : plan.subList(0, 2)) {
                var query = request.query();
                for (int page = 1; page <= 3; page++) {
                    mockServer.expect(requestTo("https://jooble.example.test/api/dummy-key-123"))
                            .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.content().json("""
                                    {"keywords":"%s, related role","location":"%s","page":%d,"ResultOnPage":50}
                                    """.formatted(query.keywords().getFirst(), query.location(), page)))
                            .andRespond(withSuccess("""
                                    {"totalCount":100,"jobs":[{"id":%d,"title":"Fixture","link":"https://jobs.example.test/%d"}]}
                                    """.formatted(page, page), MediaType.APPLICATION_JSON));
                }
            }
            plan.forEach(request -> joobleProvider.fetchPlanned(request, metrics));
            mockServer.verify();
            assertThat(metrics.snapshot().get("JOOBLE").total().counts()).containsEntry(REQUESTS, 6L)
                    .containsEntry(ATTEMPTED_SEARCHES, 2L);
        }
        assertThat(attempted).hasSize(Key.values().length * 2);
        var changed = new SearchContext(List.of("new QA criteria"), "New market", false, 100, null,
                SearchContext.Target.EMPLOYMENT, Key.QA_TESTING, Priority.MAIN, 1);
        var changedCriteria = List.of(order.get(Key.QA_TESTING.ordinal() * 2), changed);
        var changedPlan = SearchPlanner.plan(List.of(joobleProvider), changedCriteria, new ProviderRunMetrics(), store);
        assertThat(changedPlan).extracting(SearchPlanner.Request::query).containsExactly(changed, changedCriteria.getFirst());
    }

    @Test
    void shouldFailFastWhenEnabledAndUrlMissing() {
        JoobleProperties.Filters filters = new JoobleProperties.Filters(List.of("java"), "Lodz", true);
        JoobleProperties broken = new JoobleProperties(true, "dummy-key-123", null, null, filters);

        JoobleJobProvider provider = new JoobleJobProvider(RestClient.builder(), broken, joobleMapper, callExecutor);

        assertThatThrownBy(provider::validateConfiguration)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("URL is missing");
    }

    @Test
    void doesNotLogFailureUrlOrResponseBody(CapturedOutput output) throws Exception {
        String responseSecret = "synthetic-provider-secret";
        mockServer.expect(requestTo("https://jooble.example.test/api/dummy-key-123"))
                .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators
                        .withServerError().body(responseSecret));

        SearchContext context = SearchContext.builder().keywords(List.of("java")).location("Lodz").build();
        assertThat(joobleProvider.fetchOffers(context)).isEmpty();
        assertThat(output.getAll()).contains("Provider JOOBLE failed (HTTP_5XX)")
                .doesNotContain("dummy-key-123", responseSecret);
    }

    @Test
    void preservesOffersAcrossCandidateLocations() throws Exception {
        // Given
        SearchContext context = SearchContext.builder()
                .keywords(List.of("java"))
                .location("Lodz")
                .remoteOnly(true)
                .build();

        JoobleResponse.JoobleJob acceptedJob = new JoobleResponse.JoobleJob(
                "1", "Java Dev", "Firm", "Lodz", "Desc", "10k", "https://jobs.example.test/1", "Jooble", "remote", "2026-04-18"
        );
        JoobleResponse.JoobleJob rejectedJob = new JoobleResponse.JoobleJob(
                "2", "Java Dev", "Firm", "Berlin", "Office only", "10k", "https://jobs.example.test/2", "Jooble", "office", "2026-04-18"
        );
        JoobleResponse mockResponse = new JoobleResponse(2, List.of(acceptedJob, rejectedJob));

        mockServer.expect(requestTo("https://jooble.example.test/api/dummy-key-123"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(objectMapper.writeValueAsString(mockResponse), MediaType.APPLICATION_JSON));

        var metrics = new ProviderRunMetrics();
        List<JobOfferRecord> offers = joobleProvider.fetchOffers(context, metrics);
        assertThat(metrics.snapshot().get("JOOBLE").total().counts())
                .containsEntry(REQUESTS, 1L).containsEntry(SUCCESSFUL_REQUESTS, 1L)
                .containsEntry(RECEIVED_OFFERS, 2L).containsEntry(LOCATION_FILTERED, 0L)
                .containsEntry(RETURNED_OFFERS, 2L);

        // Then
        mockServer.verify();
        assertThat(offers).hasSize(2);
        assertThat(offers.get(0).location()).isEqualTo("Lodz");
        // Sprawdzam czy tech stack się wyciągnął, żeby mieć pewność że maper działa
        assertThat(offers.get(0).techStack()).contains("java");
    }
    @Test
    void keepsEarlierResultsWhenLaterPageFails() {
        mockServer.expect(requestTo("https://jooble.example.test/api/dummy-key-123"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.content().json(
                        """
                        {"keywords":"data analyst","location":"Warsaw","page":1,"ResultOnPage":3}
                        """))
                .andRespond(withSuccess("""
                        {"totalCount":5,"extra":true,"jobs":[
                          {"id":41,"title":"Analyst","link":"https://jobs.example.test/41"},
                          {"id":"42","title":"Analyst","link":"https://jobs.example.test/42","company":null},
                          {"id":[],"title":"Bad item"}, null
                        ]}
                        """, MediaType.APPLICATION_JSON));
        mockServer.expect(requestTo("https://jooble.example.test/api/dummy-key-123"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.content().json(
                        """
                        {"keywords":"data analyst","location":"Warsaw","page":2,"ResultOnPage":3}
                        """))
                .andRespond(withSuccess("{\"jobs\":{}}", MediaType.APPLICATION_JSON));
        var metrics = new ProviderRunMetrics();
        var context = new SearchContext(List.of("DATA Analyst"), "Warsaw", true, 3, null);
        assertThat(joobleProvider.fetchOffers(context, metrics)).extracting(JobOfferRecord::externalId)
                .containsExactly("41", "42");
        assertThat(metrics.snapshot().get("JOOBLE").total().counts()).containsEntry(PAGES_FETCHED, 1L)
                .containsEntry(FAILED_REQUESTS, 1L).containsEntry(INVALID_OFFERS, 2L);
        mockServer.verify();
    }

    @Test
    void stopsOnRepeatedPage() {
        String body = """
                {"totalCount":100,"jobs":[{"id":"job-1","title":"Analyst","link":"https://jobs.example.test/1"}]}
                """;
        mockServer.expect(org.springframework.test.web.client.ExpectedCount.times(2),
                requestTo("https://jooble.example.test/api/dummy-key-123"))
                .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
        assertThat(joobleProvider.fetchOffers(new SearchContext(List.of("analyst"), "Warsaw", true, 5, null))).hasSize(1);
        mockServer.verify();
    }

    @Test
    void distinguishesEmptyResponsesAndRateLimitSkips() {
        var context = new SearchContext(List.of("analyst"), "Warsaw", true, 5, null);
        var metrics = new ProviderRunMetrics();
        mockServer.expect(requestTo("https://jooble.example.test/api/dummy-key-123"))
                .andRespond(withSuccess("{\"totalCount\":0,\"jobs\":[]}", MediaType.APPLICATION_JSON));
        mockServer.expect(requestTo("https://jooble.example.test/api/dummy-key-123"))
                .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators
                        .withStatus(org.springframework.http.HttpStatus.TOO_MANY_REQUESTS).header("Retry-After", "90"));
        assertThat(joobleProvider.fetchOffers(context, metrics)).isEmpty();
        assertThat(joobleProvider.fetchOffers(context, metrics)).isEmpty();
        assertThat(joobleProvider.fetchOffers(context, metrics)).isEmpty();
        assertThat(metrics.snapshot().get("JOOBLE").total().counts()).containsEntry(SUCCESSFUL_REQUESTS, 1L)
                .containsEntry(FAILED_REQUESTS, 1L).containsEntry(COOLDOWN_SKIPS, 1L);
        mockServer.verify();
    }
    @Test
    void rejectsUnexpectedMediaAndClassifiesTimeoutWithoutRetry() {
        var query = new SearchContext(List.of("analyst"), "Warsaw", true, 5, null);
        var metrics = new ProviderRunMetrics();
        mockServer.expect(requestTo("https://jooble.example.test/api/dummy-key-123"))
                .andRespond(withSuccess("{\"jobs\":[]}", MediaType.TEXT_HTML));
        mockServer.expect(requestTo("https://jooble.example.test/api/dummy-key-123"))
                .andRespond(request -> { throw new java.net.SocketTimeoutException("fixture"); });
        assertThat(joobleProvider.fetchOffers(query, metrics)).isEmpty();
        assertThat(joobleProvider.fetchOffers(query, metrics)).isEmpty();
        assertThat(metrics.snapshot().get("JOOBLE").total().errors())
                .containsEntry(com.workdone.backend.common.util.ProviderErrorType.UNEXPECTED_CONTENT_TYPE, 1L)
                .containsEntry(com.workdone.backend.common.util.ProviderErrorType.TIMEOUT, 1L);
        mockServer.verify();
    }
    @Test
    void groupsMatchingFirstPageQueriesAndSelectsLargestResultBudget() {
        var shortQuery = new SearchContext(List.of("data analyst"), "Warsaw", true, 50, null);
        var longQuery = new SearchContext(List.of("Data Analyst"), "Warsaw", false, 100, null);
        var distinct = new SearchContext(List.of("data analyst"), "London", true, 100, null);
        var plan = com.workdone.backend.joboffer.ingestion.SearchPlanner.plan(List.of(joobleProvider),
                List.of(shortQuery, longQuery, distinct), new ProviderRunMetrics());
        assertThat(plan).hasSize(2);
        assertThat(plan.getFirst().criteria()).containsExactly(shortQuery, longQuery);
        assertThat(plan.getFirst().query()).isEqualTo(longQuery);
    }
    @Test
    void stopsAtRequestedResultLimitEvenIfPageContainsMoreItems() {
        var query = new SearchContext(List.of("analyst"), "Warsaw", true, 1, null);
        mockServer.expect(requestTo("https://jooble.example.test/api/dummy-key-123"))
                .andRespond(withSuccess("""
                        {"totalCount":100,"jobs":[
                          {"id":1,"title":"First","link":"https://jobs.example.test/1"},
                          {"id":2,"title":"Second","link":"https://jobs.example.test/2"}
                        ]}
                        """, MediaType.APPLICATION_JSON));
        var metrics = new ProviderRunMetrics();
        assertThat(joobleProvider.fetchOffers(query, metrics)).extracting(JobOfferRecord::externalId).containsExactly("1");
        assertThat(metrics.snapshot().get("JOOBLE").total().counts()).containsEntry(OFFERS_OMITTED, 1L);
        mockServer.verify();
    }
}
