package com.workdone.backend.joboffer.ingestion.solidjobs;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.util.ProviderCallExecutor;
import com.workdone.backend.common.util.ProviderErrorMetrics;
import com.workdone.backend.common.util.ProviderErrorType;
import com.workdone.backend.common.util.ProviderRunMetrics;
import com.workdone.backend.configuration.Preferences;
import com.workdone.backend.configuration.Preferences.Contract;
import com.workdone.backend.configuration.SearchProfile;
import com.workdone.backend.configuration.Preferences.Period;
import com.workdone.backend.joboffer.eligibility.EligibilityEvaluator;
import com.workdone.backend.joboffer.eligibility.RemunerationParser;
import com.workdone.backend.joboffer.ingestion.SearchContext;
import com.workdone.backend.joboffer.ingestion.SearchPlanner;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.web.client.RestClient;

import java.net.SocketTimeoutException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import static com.workdone.backend.common.util.ProviderRunMetrics.Counter.*;
import static com.workdone.backend.configuration.Preferences.WorkMode.HYBRID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class SolidJobsProviderTest {
    private static final String BASE = "https://solid-fixture.test/public-api";
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-03-01T10:00:00Z"), ZoneOffset.UTC);
    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer http = MockRestServiceServer.bindTo(builder).build();
    private final ProviderCallExecutor executor = new ProviderCallExecutor(new ProviderErrorMetrics(), CLOCK);
    private final ProviderRunMetrics metrics = new ProviderRunMetrics();

    @Test
    void deduplicatesPolandCountryCodeWithoutSendingItAsACity() {
        var provider = provider(List.of("IT"), List.of(), List.of());
        http.expect(request -> assertThat(request.getURI().getQuery()).doesNotContain("search.cities"))
                .andRespond(page(0, 0, ""));
        var criteria = List.of(new SearchContext(List.of("qa"), "PL", true, 25, null),
                new SearchContext(List.of("qa"), "Poland", false, 25, null));
        var request = new SearchPlanner.Request(provider, criteria);
        assertThat(provider.fetchPlanned(request, metrics)).isEmpty();
        assertThat(row().counts()).containsEntry(REQUESTS, 1L).containsEntry(DEDUPLICATED_REQUESTS, 1L);
        http.verify();
    }

    @Test
    void interleavesDivisionsAndRecordsEquivalentProfilesOnlyWhenThePollRuns() {
        var provider = provider(List.of("IT", "Engineering", "Marketing", "Sales"), List.of("qa"), List.of());
        expect("IT", 0, page(0, 0, ""));
        expect("IT", 0, page(0, 0, ""), "search.cities=Warsaw");
        expect("Engineering", 0, page(0, 0, ""));
        expect("Engineering", 0, page(0, 0, ""), "search.cities=Warsaw");
        var criteria = List.of(
                structured(SearchProfile.Key.JAVA_BACKEND, "PL"),
                structured(SearchProfile.Key.QA_TESTING, "Poland"),
                structured(SearchProfile.Key.TECHNICAL_SUPPORT, "Warsaw"));
        var request = SearchPlanner.plan(List.of(provider), criteria, metrics).getFirst();

        provider.fetchPlanned(request, metrics);
        http.verify();
        assertThat(row().counts()).containsEntry(REQUESTS, 4L).containsEntry(ATTEMPTED_SEARCHES, 4L)
                .containsEntry(DEDUPLICATED_REQUESTS, 2L);
        assertThat(row().attemptedProfiles()).containsOnly(
                java.util.Map.entry(SearchProfile.Key.JAVA_BACKEND, 2L),
                java.util.Map.entry(SearchProfile.Key.QA_TESTING, 2L),
                java.util.Map.entry(SearchProfile.Key.TECHNICAL_SUPPORT, 2L));

        var next = new ProviderRunMetrics();
        provider.fetchPlanned(SearchPlanner.plan(List.of(provider), criteria, next).getFirst(), next);
        var blocked = next.snapshot().get(SolidJobsProvider.SOURCE).total();
        assertThat(blocked.counts()).containsEntry(REQUESTS, 0L).containsEntry(ATTEMPTED_SEARCHES, 0L)
                .containsEntry(COOLDOWN_SKIPS, 1L);
        assertThat(blocked.attemptedProfiles()).isEmpty();
        assertThat(blocked.counts()).containsEntry(PLANNED_SEARCHES_MAIN, 4L)
                .containsEntry(ATTEMPTED_SEARCHES_MAIN, 0L).containsEntry(ATTEMPTED_SEARCHES_OTHER, 0L);
    }

    @Test
    void splitsLogicalSearchesEvenlyAfterExpandingDivisions() {
        var provider = provider(List.of("IT", "Engineering"), List.of("qa"), List.of());
        var criteria = List.of(
                structured(SearchProfile.Key.JAVA_BACKEND, "Lodz"),
                structured(SearchProfile.Key.QA_TESTING, "Warsaw", Preferences.Priority.MEDIUM),
                structured(SearchProfile.Key.DATA_ANALYST, "Krakow", Preferences.Priority.MEDIUM),
                structured(SearchProfile.Key.TECHNICAL_SUPPORT, "Gdansk", Preferences.Priority.LOW));
        expect("IT", 0, page(0, 0, ""), "search.cities=Lodz");
        expect("IT", 0, page(0, 0, ""), "search.cities=Warsaw");
        expect("Engineering", 0, page(0, 0, ""), "search.cities=Lodz");
        expect("IT", 0, page(0, 0, ""), "search.cities=Krakow");

        provider.fetchPlanned(SearchPlanner.plan(List.of(provider), criteria, metrics).getFirst(), metrics);
        http.verify();
        assertThat(row().counts()).containsEntry(PLANNED_REQUESTS, 4L).containsEntry(ATTEMPTED_SEARCHES, 4L)
                .containsEntry(PLANNED_SEARCHES_MAIN, 2L).containsEntry(PLANNED_SEARCHES_OTHER, 2L)
                .containsEntry(ATTEMPTED_SEARCHES_MAIN, 2L).containsEntry(ATTEMPTED_SEARCHES_OTHER, 2L);
    }

    private static SearchContext structured(SearchProfile.Key profile, String market) {
        return structured(profile, market, Preferences.Priority.MAIN);
    }

    private static SearchContext structured(SearchProfile.Key profile, String market, Preferences.Priority priority) {
        return new SearchContext(List.of("qa"), market, false, 25, null, SearchContext.Target.EMPLOYMENT,
                profile, priority, 0);
    }

    @Test
    void mapsPayAlternativesAndRetainsPolishSourceFacts() {
        var provider = provider(List.of("IT"), List.of(), List.of("Regular", "Senior"));
        expect("IT", 0, page(0, 1, """
                {
                  "jobOfferKey":"qa-1","title":"Inżynier testów","company":"Spółka Źródło",
                  "division":"IT","category":"Tester","subCategory":"TestAutomationEngineer",
                  "salary":{"from":10000,"to":14000,"currency":"PLN","period":"Month","employmentType":"UoP"},
                  "secondarySalary":{"from":105,"to":125,"currency":"PLN","period":"Hour","employmentType":"B2B"},
                  "locations":["Łódź"],"isRemote":false,"isHybrid":true,"experienceLevel":"Regular",
                  "description":"Praca dla kandydatów z Polski. QA automation. Biuro: Łódź.",
                  "skills":[{"name":"Playwright","level":"Advanced"},{"name":"SQL","level":"NiceToHave","future":1}],
                  "contractTime":"full_time","validFrom":"2026-02-02T10:00:00+01:00",
                  "validTo":"2026-04-02T10:00:00+01:00","updatedAt":"2026-02-05T10:00:00+01:00",
                  "url":"https://solid.jobs/offer/qa-1?ref=source#details","future":{}
                },
                {"jobOfferKey":"bad","url":{"malformed":true}},
                {"jobOfferKey":"data-2","title":"Data analyst","url":"https://solid.jobs/offer/data-2","isRemote":true},
                {"jobOfferKey":"bad-link","title":"QA automation","url":"https://other.example.test/1"}
                """), "search.cities=%C5%81%C3%B3d%C5%BA", "search.experiences=Regular", "search.experiences=Senior",
                "search.searchTerm=qa%20automation", "search.searchTerm=data%20analyst");
        var offers = provider.fetchOffers(new SearchContext(List.of("QA automation", "Data analyst"), "Łódź", false, 25, null), metrics);
        assertThat(offers).extracting(JobOfferRecord::title).containsExactly("Inżynier testów", "Data analyst");
        var offer = offers.getFirst();
        assertThat(offer.externalId()).isEqualTo("qa-1");
        assertThat(offer.sourcePlatform()).isEqualTo(SolidJobsProvider.SOURCE);
        assertThat(offer.sourceUrl()).isEqualTo("https://solid.jobs/offer/qa-1?ref=source#details");
        assertThat(offer.publishedAt()).isEqualTo(Instant.parse("2026-02-02T09:00:00Z"));
        assertThat(offer.location()).isEqualTo("Łódź");
        assertThat(offer.sourceMetadata().candidateLocation()).isNull();
        assertThat(offer.sourceMetadata().listing().workload()).isEqualTo("full_time");
        assertThat(offer.sourceMetadata().listing().skills().getLast().level()).isEqualTo("NiceToHave");
        assertThat(offer.sourceMetadata().updated()).isEqualTo("2026-02-05T09:00:00Z");
        assertThat(offer.techStack()).containsExactly("Playwright", "SQL");
        var salary = RemunerationParser.parse(offer);
        assertThat(salary.status()).isEqualTo(RemunerationParser.Status.PARTIAL);
        assertThat(salary.alternatives()).extracting(RemunerationParser.Range::contract)
                .containsExactly(Contract.EMPLOYMENT, Contract.BUSINESS_TO_BUSINESS);
        assertThat(salary.alternatives()).extracting(RemunerationParser.Range::period)
                .containsExactly(Period.MONTHLY, Period.HOURLY);
        assertThat(salary.alternatives()).allSatisfy(range -> {
            assertThat(range.basis()).isNull();
            assertThat(range.vat()).isNull();
            assertThat(range.workload().kind()).isEqualTo(RemunerationParser.WorkloadKind.FULL_TIME);
        });
        var profile = new SearchProfile.Settings(1, "Synthetic QA", true, Preferences.Priority.MAIN,
                List.of(SearchProfile.Key.QA_TESTING), new Preferences.Criteria(null, null, null, null), Preferences.EMPTY);
        var preview = EligibilityEvaluator.evaluate(offer, profile,
                new EligibilityEvaluator.Context(LocalDate.now(CLOCK), null, 7));
        assertThat(preview.work().modes()).containsExactly(HYBRID);
        assertThat(offers.getLast().publishedAt()).isNull();
        assertThat(offers.getLast().sourceMetadata().workMode()).isEqualTo("REMOTE");
        assertThat(RemunerationParser.parse(offers.getLast()).status()).isEqualTo(RemunerationParser.Status.MISSING);
        assertThat(row().counts()).containsEntry(INVALID_OFFERS, 2L).containsEntry(RETURNED_OFFERS, 2L);
        http.verify();
    }

    @Test
    void retainsEarlierPagesWhenTheNextPageFailsOrRepeats() {
        var provider = provider(List.of("IT", "Engineering"), List.of("automation"), List.of());
        expect("IT", 0, page(0, 99, listing("qa", "QA automation", true)), "pageSize=25");
        expect("IT", 1, withStatus(HttpStatus.BAD_GATEWAY));
        expect("Engineering", 0, page(0, 99, listing("eng", "Automation systems", true)));
        expect("Engineering", 1, page(1, 99, listing("eng", "Automation systems", true)));
        assertThat(provider.fetchOffers(context(50), metrics)).extracting(JobOfferRecord::externalId).containsExactly("qa", "eng");
        assertThat(row().counts()).containsEntry(REQUESTS, 4L).containsEntry(PAGES_FETCHED, 3L)
                .containsEntry(FAILED_REQUESTS, 1L).containsEntry(OFFERS_OMITTED, 1L);
        http.verify();
    }

    @Test
    void excludesExpiredListingsAndFalseTermMatchesButKeepsUnknownArrangement() {
        var provider = provider(List.of("IT"), List.of("java"), List.of());
        expect("IT", 0, page(0, 1, String.join(",",
                listing("wrong", "JavaScript Developer", true),
                listing("remote-unknown", "Java Developer", null),
                listing("hybrid", "Java hybrid", false),
                listing("expired", "Java Engineer", true).replaceFirst("\\}$", ",\"validTo\":\"2025-01-01T00:00:00Z\"}"))),
                "search.searchTerm=java");
        assertThat(provider.fetchOffers(context(50), metrics)).extracting(JobOfferRecord::externalId).containsExactly("remote-unknown");
        assertThat(row().counts()).containsEntry(KEYWORD_FILTERED, 1L).containsEntry(LOCATION_FILTERED, 1L)
                .containsEntry(OFFERS_OMITTED, 1L);
        http.verify();
    }

    @Test
    void deduplicatesPlannedQueriesAndBoundsRequestsAcrossConfiguredProfilesAndDivisions() {
        var provider = provider(List.of("IT", "Engineering"), List.of("automation"), List.of());
        var criteria = new ArrayList<SearchContext>();
        for (String city : List.of("Łódź", "Warszawa", "Kraków", "Wrocław", "Radom")) {
            criteria.add(new SearchContext(List.of("automation"), city, true, 50, null));
            criteria.add(new SearchContext(List.of("testing"), city, false, 50, null));
        }
        var plan = SearchPlanner.plan(List.of(provider), criteria, metrics);
        assertThat(plan).hasSize(1);
        for (String city : List.of("%C5%81%C3%B3d%C5%BA", "Warszawa")) {
            for (String division : List.of("IT", "Engineering")) {
                for (int page = 0; page < 2; page++) {
                    expect(division, page, page(page, 99, listing(division + city + page, "Automation", false)),
                            "search.cities=" + city);
                }
            }
        }
        assertThat(provider.fetchPlanned(plan.getFirst(), metrics)).hasSize(8);
        assertThat(row().counts()).containsEntry(REQUESTS, 8L).containsEntry(PLANNED_REQUESTS, 4L)
                .containsEntry(REQUESTS_OMITTED, 12L).containsEntry(DEDUPLICATED_REQUESTS, 4L);
        http.verify();
    }

    @Test
    void returnsAtMostRequestedResultsAndCountsOversizedPages() {
        var provider = provider(List.of("IT"), List.of("automation"), List.of());
        expect("IT", 0, page(0, 20, String.join(",", IntStream.range(0, 4)
                .mapToObj(index -> listing("entry" + index, "Automation", true)).toList())), "pageSize=1");
        assertThat(provider.fetchOffers(context(1), metrics)).hasSize(1);
        assertThat(row().counts()).containsEntry(REQUESTS, 1L).containsEntry(RECEIVED_OFFERS, 4L)
                .containsEntry(OFFERS_OMITTED, 3L);
        http.verify();
    }

    @Test
    void treatsAnEmptyPageAsSuccess() {
        expect("IT", 0, page(0, 0, ""));
        assertThat(provider(List.of("IT"), List.of(), List.of()).fetchOffers(context(25), metrics)).isEmpty();
        assertThat(row().counts()).containsEntry(EMPTY_RESPONSES, 1L).containsEntry(SUCCESSFUL_REQUESTS, 1L);
        http.verify();
    }

    @Test
    void rejectsMalformedEnvelopeAndUnexpectedPageProgression() {
        expect("IT", 0, withSuccess("{\"pageIndex\":0,\"jobs\":{}}", MediaType.APPLICATION_JSON));
        expect("Engineering", 0, page(1, 4, listing("unexpected", "Automation", true)));
        expect("HR", 0, withSuccess("{\"jobs\":[", MediaType.APPLICATION_JSON));
        assertThat(provider(List.of("IT", "Engineering", "HR"), List.of(), List.of())
                .fetchOffers(context(25), metrics)).isEmpty();
        assertThat(row().errors()).containsEntry(ProviderErrorType.INVALID_RESPONSE, 3L);
        http.verify();
    }

    @Test
    void limitsResponsesAndRejectsUnexpectedTypes() {
        expect("IT", 0, withSuccess("private unused HTML", MediaType.TEXT_HTML));
        expect("Engineering", 0, withSuccess(" ".repeat(1024 * 1024 + 1), MediaType.APPLICATION_JSON));
        assertThat(provider(List.of("IT", "Engineering"), List.of(), List.of()).fetchOffers(context(25), metrics)).isEmpty();
        assertThat(row().errors()).containsEntry(ProviderErrorType.UNEXPECTED_CONTENT_TYPE, 1L)
                .containsEntry(ProviderErrorType.RESPONSE_TOO_LARGE, 1L);
        http.verify();
    }

    @Test
    void handlesTimeoutWithoutRetryAndIsolatesQueries() {
        expect("IT", 0, withException(new SocketTimeoutException("synthetic transport timeout")));
        expect("Engineering", 0, page(0, 1, listing("eng", "Automation", true)));
        assertThat(provider(List.of("IT", "Engineering"), List.of("automation"), List.of())
                .fetchOffers(context(25), metrics)).extracting(JobOfferRecord::externalId).containsExactly("eng");
        assertThat(row().errors()).containsEntry(ProviderErrorType.TIMEOUT, 1L);
        assertThat(row().counts()).containsEntry(REQUESTS, 2L).containsEntry(SUCCESSFUL_REQUESTS, 1L);
        http.verify();
    }

    @Test
    void rateLimitStopsFurtherRequestsAndOpenPollSuppressesAnotherRun() {
        expect("IT", 0, withStatus(HttpStatus.TOO_MANY_REQUESTS).header("Retry-After", "90"));
        var provider = provider(List.of("IT", "Engineering"), List.of(), List.of());
        assertThat(provider.fetchOffers(context(25), metrics)).isEmpty();
        assertThat(provider.fetchOffers(context(25), metrics)).isEmpty();
        assertThat(row().errors()).containsEntry(ProviderErrorType.RATE_LIMITED, 1L)
                .containsEntry(ProviderErrorType.RATE_LIMIT_COOLDOWN, 2L);
        assertThat(row().counts()).containsEntry(REQUESTS, 1L);
        http.verify();
    }

    @Test
    void springPropertiesKeepBlankOptionalFiltersOutOfRequests() {
        expect("IT", 0, page(0, 0, ""));
        new ApplicationContextRunner()
                .withUserConfiguration(SolidJobsProvider.class)
                .withBean("jobProviderRestClientBuilder", RestClient.Builder.class, () -> builder)
                .withBean(ProviderCallExecutor.class, () -> executor)
                .withBean(Clock.class, () -> CLOCK)
                .withPropertyValues(
                        "workdone.providers.solid-jobs.enabled=true",
                        "workdone.providers.solid-jobs.base-url=" + BASE,
                        "workdone.providers.solid-jobs.campaign=workdone-test",
                        "workdone.providers.solid-jobs.divisions=IT",
                        "workdone.providers.solid-jobs.search-terms=",
                        "workdone.providers.solid-jobs.experiences=")
                .run(context -> {
                    assertThat(context.getStartupFailure()).isNull();
                    assertThat(context.getBean(SolidJobsProvider.class).fetchOffers(context(25), metrics)).isEmpty();
                });
        assertThat(row().counts()).containsEntry(EMPTY_RESPONSES, 1L);
        http.verify();
    }

    @Test
    void invalidConfigurationStaysLocal() {
        var provider = new SolidJobsProvider(builder, new SolidJobsProperties(BASE, "Bad campaign", List.of("IT"), null, null),
                executor, CLOCK);
        assertThat(provider.fetchOffers(context(25), metrics)).isEmpty();
        assertThat(row().errors()).containsEntry(ProviderErrorType.INVALID_CONFIGURATION, 1L);
        assertThat(row().counts()).containsEntry(REQUESTS, 0L);
        http.verify();
    }

    private SolidJobsProvider provider(List<String> divisions, List<String> terms, List<String> experiences) {
        return new SolidJobsProvider(builder, new SolidJobsProperties(BASE, "workdone-test", divisions, terms, experiences),
                executor, CLOCK);
    }

    private static SearchContext context(int limit) {
        return new SearchContext(List.of(), SearchContext.REMOTE_GLOBAL, true, limit, null);
    }

    private ProviderRunMetrics.Summary row() {
        return metrics.snapshot().get(SolidJobsProvider.SOURCE).total();
    }

    private void expect(String division, int index, ResponseCreator response, String... params) {
        http.expect(request -> {
            assertThat(request.getMethod()).isEqualTo(HttpMethod.GET);
            assertThat(request.getURI().getPath()).isEqualTo("/public-api/offers/" + division);
            assertThat(request.getHeaders().getFirst("X-Api-Version")).isEqualTo("1.0");
            assertThat(request.getURI().getRawQuery()).contains("campaign=workdone-test", "pageIndex=" + index);
            for (String param : params) assertThat(request.getURI().getRawQuery()).contains(param);
        }).andRespond(response);
    }

    private static ResponseCreator page(int index, int totalPages, String jobs) {
        return withSuccess("""
                {"pageIndex":%d,"totalPages":%d,"jobs":[%s],"extra":"allowed"}
                """.formatted(index, totalPages, jobs), MediaType.APPLICATION_JSON);
    }

    private static String listing(String id, String title, Boolean remote) {
        return """
                {"jobOfferKey":"%s","title":"%s","url":"https://solid.jobs/offer/%s","isRemote":%s}
                """.formatted(id, title, id, remote).strip();
    }
}
