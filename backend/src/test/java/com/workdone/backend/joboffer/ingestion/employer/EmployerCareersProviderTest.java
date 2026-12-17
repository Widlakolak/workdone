package com.workdone.backend.joboffer.ingestion.employer;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.model.Opportunity;
import com.workdone.backend.common.model.SourceMetadata;
import com.workdone.backend.common.util.ProviderCallExecutor;
import com.workdone.backend.common.util.ProviderErrorMetrics;
import com.workdone.backend.common.util.ProviderErrorType;
import com.workdone.backend.common.util.ProviderRunMetrics;
import com.workdone.backend.common.util.RestClientConfig;
import com.workdone.backend.configuration.Preferences;
import com.workdone.backend.configuration.SearchProfile;
import com.workdone.backend.joboffer.eligibility.Eligibility;
import com.workdone.backend.joboffer.eligibility.EligibilityEvaluator;
import com.workdone.backend.joboffer.eligibility.OfferText;
import com.workdone.backend.joboffer.eligibility.RemunerationParser;
import com.workdone.backend.joboffer.ingestion.SearchContext;
import com.workdone.backend.joboffer.ingestion.SearchPlanner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.web.client.RestClient;

import java.net.SocketTimeoutException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static com.workdone.backend.common.util.ProviderRunMetrics.Counter.*;
import static com.workdone.backend.joboffer.ingestion.employer.EmployerBoardRegistry.*;
import static com.workdone.backend.joboffer.ingestion.employer.EmployerCareersProvider.SOURCE;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class EmployerCareersProviderTest {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-01T10:00:00Z"), ZoneOffset.UTC);
    private static final OffsetDateTime NOW = OffsetDateTime.now(CLOCK);
    private static final SearchContext EMPLOYMENT = new SearchContext(List.of("Programista", "API integrations"),
            "Poland", false, 100, null, SearchContext.Target.EMPLOYMENT);
    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer http = MockRestServiceServer.bindTo(builder).build();
    private final EmployerBoardPollStore polls = mock(EmployerBoardPollStore.class);
    private final ProviderCallExecutor executor = new ProviderCallExecutor(new ProviderErrorMetrics(), CLOCK);
    private final ProviderRunMetrics metrics = new ProviderRunMetrics();

    @BeforeEach
    void configurePolls() {
        when(polls.due(anyList())).thenAnswer(call -> call.<List<Board>>getArgument(0).stream()
                .sorted(Comparator.comparing(Board::key)).toList());
        when(polls.reserve(any())).thenReturn(new EmployerBoardPollStore.Reservation(NOW, 0));
        when(polls.originReady(any())).thenReturn(true);
    }

    @Test
    void escapedHtmlKeepsCompleteBlocksAndRejectsOversizedInput() {
        String fragment = "&lt;p&gt;Zażółć &amp;lt; 5 lat&lt;/p&gt;"
                + "&lt;script&gt;hidden&lt;/script&gt;&lt;p&gt;dev@example.org&lt;/p&gt;";
        assertThat(OfferText.escapedHtmlDescription(fragment + "x".repeat(24_000)))
                .isEqualTo("Zażółć < 5 lat\n[…]");
        assertThat(OfferText.escapedHtmlDescription("x".repeat(256 * 1024 + 1))).isNull();
    }

    @Test
    void greenhouseBoundsVisibleTextAfterRemovingLongTags() {
        String style = "padding: 0; ".repeat(30);
        String content = "&lt;h2&gt;Wymagania&lt;/h2&gt;&lt;ul&gt;"
                + ("&lt;li style=&quot;" + style + "&quot;&gt;Java lub Kotlin&lt;/li&gt;").repeat(65)
                + "&lt;/ul&gt;&lt;h3&gt;Mile widziane&lt;/h3&gt;"
                + "&lt;p&gt;Znajomość C&amp;#43;&amp;#43; &amp;amp; SQL&lt;/p&gt;";
        expect("https://boards-api.greenhouse.io/v1/boards/synthetic/jobs?content=true", """
                {"jobs":[{"id":123,"title":"Developer","absolute_url":"https://example.org/jobs/123",
                "content":"%s"}]}
                """.formatted(content));
        var offer = provider(board("a", "GREENHOUSE", "synthetic", "", 50)).fetchOffers(EMPLOYMENT, metrics).getFirst();
        assertThat(offer.rawDescription().lines().map(String::strip).filter(s -> !s.isEmpty()).toList())
                .hasSize(68).startsWith("Wymagania", "Java lub Kotlin")
                .endsWith("Java lub Kotlin", "Mile widziane", "Znajomość C++ & SQL");
        assertThat(offer.rawDescription()).doesNotContain("<", "style", "padding");
    }

    @Test
    void mapsGreenhouseAndReadsOnlyTheDocumentedList() {
        expect("https://boards-api.greenhouse.io/v1/boards/synthetic/jobs?content=true", """
                {"jobs":[{"id":123456789012345678901234567890,"internal_job_id":654321,"title":"Java Backend Developer",
                   "updated_at":"2026-11-20T10:00:00Z","location":{"name":"Warsaw, Poland"},
                   "absolute_url":"https://boards.greenhouse.io/example/jobs/123456",
                   "content":"&lt;h2&gt;Responsibilities&lt;/h2&gt;&lt;script&gt;hidden-script&lt;/script&gt;&lt;ul&gt;&lt;li&gt;Build APIs&lt;/li&gt;&lt;li&gt;Maintain services&lt;/li&gt;&lt;/ul&gt;&lt;a href='http://127.0.0.1:8080/private'&gt;Details&lt;/a&gt;",
                   "departments":[{"name":"Engineering"}],"offices":[{"name":"Warsaw"}],"unknownField":true},
                   {"id":25,"title":"Missing URL"},{"title":"Missing ID","absolute_url":"https://jobs.test/missing"}],
                 "meta":{"total":3}}
                """);
        var offer = provider(board("a", "GREENHOUSE", "synthetic", "", 50)).fetchOffers(EMPLOYMENT, metrics).getFirst();
        assertThat(offer.externalId()).isEqualTo("123456789012345678901234567890");
        assertThat(offer.sourceUrl()).isEqualTo("https://boards.greenhouse.io/example/jobs/123456");
        assertThat(offer.companyName()).isEqualTo("Synthetic employer");
        assertThat(offer.opportunityType()).isEqualTo(Opportunity.Type.EMPLOYMENT);
        assertThat(offer.publishedAt()).isNull();
        assertThat(offer.sourceMetadata().updated()).isEqualTo("2026-11-20T10:00:00Z");
        assertThat(offer.sourceMetadata().employerPosting().departments()).containsExactly("Engineering");
        assertThat(offer.sourceMetadata().employerPosting().offices()).containsExactly("Warsaw");
        assertThat(offer.sourceMetadata().candidateLocation()).isNull();
        assertThat(offer.rawDescription()).contains("Responsibilities", "Build APIs", "Maintain services", "\n")
                .doesNotContain("hidden-script", "127.0.0.1", "<li>");
        assertThat(RemunerationParser.parse(offer).status()).isEqualTo(RemunerationParser.Status.MISSING);
        assertThat(total().counts()).containsEntry(INVALID_OFFERS, 2L).containsEntry(REQUESTS, 1L);
        http.verify();
    }

    @Test
    void leverUsesBothOriginsAndRotatesBeyondTheFirstPage() {
        when(polls.reserve(argThat(board -> board != null && board.key().equals("a"))))
                .thenReturn(new EmployerBoardPollStore.Reservation(NOW, 50));
        expect(lever("api.lever.co", "global", 0), leverPage(0, 50));
        expect(lever("api.lever.co", "global", 50), """
                [{"id":"shared","text":"Integration Engineer","hostedUrl":"https://jobs.lever.co/global/shared",
                  "applyUrl":"https://jobs.lever.co/global/shared/apply","descriptionPlain":"Preferred plain description.",
                  "description":"<p>Ignored HTML fallback.</p>","lists":[{"text":"Requirements","content":"<li>Java</li><li>REST</li>"}],
                  "additional":"<p>Flexible work</p>","workplaceType":"remote","categories":{"commitment":"Full-time",
                  "department":"Engineering","location":"Poland","team":"Platform"},
                  "salaryRange":{"min":80.25,"max":100,"currency":"EUR","interval":"per-hour"}}]
                """);
        expect(lever("api.eu.lever.co", "europe", 0), """
                [{"id":"shared","text":"Consulting Contractor","hostedUrl":"https://jobs.eu.lever.co/europe/shared",
                  "description":"<p>HTML fallback</p>","additionalPlain":"Public benefits","workplaceType":"hybrid"}]
                """);
        var offers = provider(board("a", "LEVER", "global", "", 1), board("b", "LEVER", "europe", ",\"region\":\"EU\"", 1))
                .fetchOffers(EMPLOYMENT, metrics);
        assertThat(offers).extracting(JobOfferRecord::externalId).containsExactly("shared", "shared");
        var first = offers.getFirst();
        assertThat(first.sourceUrl()).isEqualTo("https://jobs.lever.co/global/shared");
        assertThat(first.rawDescription()).contains("Preferred plain description.", "Requirements", "Java", "REST", "Flexible work")
                .doesNotContain("Ignored HTML fallback.");
        assertThat(first.sourceMetadata().employerPosting().commitment()).isEqualTo("Full-time");
        assertThat(first.sourceMetadata().employerPosting().team()).isEqualTo("Platform");
        assertThat(first.sourceMetadata().workMode()).isEqualTo("REMOTE");
        assertThat(first.publishedAt()).isNull();
        var pay = RemunerationParser.parse(first).alternatives().getFirst();
        assertThat(pay.minimum()).isEqualByComparingTo("80.25");
        assertThat(pay.period()).isEqualTo(Preferences.Period.HOURLY);
        assertThat(pay.basis()).isNull();
        assertThat(pay.contract()).isNull();
        assertThat(offers.getLast().rawDescription()).contains("HTML fallback", "Public benefits");
        assertThat(offers.getLast().opportunityType()).isEqualTo(Opportunity.Type.UNKNOWN);
        assertThat(total().counts()).containsEntry(REQUESTS, 3L).containsEntry(PAGES_FETCHED, 3L);
        http.verify();
    }

    @Test
    void ashbySeparatesCompensationAndTreatsOnlyExplicitListingAsPublic() {
        expect("https://api.ashbyhq.com/posting-api/job-board/synthetic?includeCompensation=true", """
                {"jobs":[{"title":"Backend Engineer","jobUrl":"https://jobs.ashbyhq.com/example/listing",
                   "applyUrl":"https://jobs.ashbyhq.com/example/listing/application","id":"undocumented","isListed":true,
                   "publishedAt":"2026-11-20T10:00:00Z","isRemote":false,"workplaceType":"Remote","location":"Europe",
                   "descriptionHtml":"<h2>Benefits</h2><p>Learning budget</p>","employmentType":"FullTime",
                   "compensation":{"compensationTierSummary":"EUR 50000 - EUR 70000","summaryComponents":[
                      {"compensationType":"Salary","minValue":50000,"maxValue":70000,"currencyCode":"EUR","interval":"1 YEAR"},
                      {"compensationType":"Hourly","minValue":80,"currencyCode":"USD"},
                      {"compensationType":"Bonus","minValue":2000,"currencyCode":"EUR","interval":"1 YEAR"},
                      {"compensationType":"Equity","minValue":10},
                      {"compensationType":"Commission","minValue":10},
                      {"compensationType":"UnknownBenefit","minValue":20}]}},
                 {"title":"Unlisted","isListed":false,"jobUrl":"https://jobs.ashbyhq.com/example/no"},
                 {"title":"Missing flag","jobUrl":"https://jobs.ashbyhq.com/example/unknown"},
                 {"title":"Sparse","isListed":true,"jobUrl":"https://jobs.ashbyhq.com/example/sparse","isRemote":false}]}
                """);
        var provider = provider(board("a", "ASHBY", "synthetic", "", 50));
        var result = provider.discover(new SearchPlanner.Request(provider, List.of(EMPLOYMENT)), metrics);
        assertThat(result.unavailable()).singleElement().satisfies(notice ->
                assertThat(notice.sourceUrl()).isEqualTo("https://jobs.ashbyhq.com/example/no"));
        assertThat(result.offers()).hasSize(2).allMatch(offer -> offer.externalId() == null);
        var first = result.offers().getFirst();
        assertThat(first.publishedAt()).isEqualTo(Instant.parse("2026-11-20T10:00:00Z"));
        assertThat(first.sourceUrl()).isEqualTo("https://jobs.ashbyhq.com/example/listing");
        assertThat(first.rawDescription()).contains("Benefits", "Learning budget");
        var metadata = first.sourceMetadata();
        assertThat(metadata.employerPosting().compensationSummary()).isEqualTo("EUR 50000 - EUR 70000");
        assertThat(metadata.employerPosting().compensation()).extracting(SourceMetadata.Compensation::kind)
                .containsExactly(SourceMetadata.CompensationKind.SALARY, SourceMetadata.CompensationKind.HOURLY,
                        SourceMetadata.CompensationKind.BONUS, SourceMetadata.CompensationKind.EQUITY,
                        SourceMetadata.CompensationKind.OTHER, SourceMetadata.CompensationKind.UNKNOWN);
        var salary = RemunerationParser.parse(first).alternatives();
        assertThat(salary).hasSize(2).allMatch(pay -> pay.basis() == null && pay.contract() == null);
        assertThat(salary.getFirst().period()).isEqualTo(Preferences.Period.ANNUAL);
        assertThat(salary.getLast().period()).isNull();
        assertThat(result.offers().getLast().sourceMetadata().workMode()).isNull();
        var profile = new SearchProfile.Settings(1, "Próba", true, Preferences.Priority.MAIN,
                List.of(SearchProfile.Key.JAVA_BACKEND), new Preferences.Criteria(null, null, null, null), Preferences.EMPTY);
        var eligibility = EligibilityEvaluator.evaluate(first, profile,
                new EligibilityEvaluator.Context(LocalDate.of(2026, 12, 1), null, 0));
        assertThat(eligibility.findings()).anyMatch(finding -> finding.reason() == Eligibility.Reason.MODE_CONFLICT);
        assertThat(eligibility.work().candidateLocation()).isNull();
        assertThat(total().counts()).containsEntry(UNLISTED_OFFERS, 2L);
        http.verify();
    }

    @Test
    void keepsEarlierResultsOnPageFailureAndContinuesWithUnaffectedOrigin() {
        when(polls.reserve(any())).thenReturn(new EmployerBoardPollStore.Reservation(NOW, 49));
        expect(lever("api.lever.co", "first", 0), leverPage(0, 50));
        expect(lever("api.lever.co", "first", 50),
                withTooManyRequests().header(HttpHeaders.RETRY_AFTER, "14400"));
        when(polls.reserve(argThat(board -> board != null && board.key().equals("b")))).thenReturn(null);
        expect(lever("api.eu.lever.co", "second", 0), leverPage(100, 1));
        var offers = provider(board("a", "LEVER", "first", "", 2), board("b", "LEVER", "same-origin", "", 2),
                board("c", "LEVER", "second", ",\"region\":\"EU\"", 2)).fetchOffers(EMPLOYMENT, metrics);
        assertThat(offers).extracting(JobOfferRecord::externalId).containsExactly("49", "0", "100");
        verify(polls).defer(Origin.LEVER_GLOBAL, 14_400);
        assertThat(total().counts()).containsEntry(INCOMPLETE_SNAPSHOTS, 1L).containsEntry(COOLDOWN_BOARDS, 1L);
        assertThat(total().errors()).containsEntry(ProviderErrorType.RATE_LIMITED, 1L);
        http.verify();
    }

    @Test
    void rejectsOversizeTimeoutRedirectAndMissingJobsWhileAcceptingEmptyBoards() {
        String base = "https://boards-api.greenhouse.io/v1/boards/";
        expect(base + "empty/jobs?content=true", "{\"jobs\":[]}");
        expect(base + "missing/jobs?content=true", "{\"meta\":{\"total\":0}}");
        expect(base + "oversize/jobs?content=true", withSuccess(" ".repeat(4 * 1024 * 1024 + 1), MediaType.APPLICATION_JSON));
        expect(base + "redirect/jobs?content=true", withStatus(org.springframework.http.HttpStatus.TEMPORARY_REDIRECT)
                .header(HttpHeaders.LOCATION, "http://127.0.0.1:1234/private"));
        expect(base + "timeout/jobs?content=true", withException(new SocketTimeoutException("fixture")));
        assertThat(provider(List.of("empty", "missing", "oversize", "redirect", "timeout").stream()
                .map(slug -> board(slug, "GREENHOUSE", slug, "", 50)).toArray(String[]::new)).fetchOffers(EMPLOYMENT, metrics)).isEmpty();
        assertThat(total().errors()).containsEntry(ProviderErrorType.INVALID_RESPONSE, 1L)
                .containsEntry(ProviderErrorType.RESPONSE_TOO_LARGE, 1L).containsEntry(ProviderErrorType.REDIRECT, 1L)
                .containsEntry(ProviderErrorType.TIMEOUT, 1L);
        assertThat(total().counts()).containsEntry(EMPTY_RESPONSES, 1L).containsEntry(SUCCESSFUL_REQUESTS, 1L);
        http.verify();
    }

    @Test
    void productionTransportDoesNotFollowRedirects() throws Exception {
        var wouldFollow = new AtomicInteger();
        var server = com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/boards/synthetic/jobs", exchange -> {
            try (exchange) {
                exchange.getResponseHeaders().set("Location", "/forbidden");
                exchange.sendResponseHeaders(302, -1);
            }
        });
        server.createContext("/forbidden", exchange -> {
            try (exchange) {
                wouldFollow.incrementAndGet();
                exchange.sendResponseHeaders(200, -1);
            }
        });
        server.start();
        try (var context = new AnnotationConfigApplicationContext(RestClientConfig.class)) {
            var actual = context.getBean("jobProviderRestClientBuilder", RestClient.Builder.class);
            var local = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
            var config = "[" + board("a", "GREENHOUSE", "synthetic", "", 50) + "]";
            var provider = new EmployerCareersProvider(actual, config, polls, executor, CLOCK, local);
            assertThat(provider.fetchOffers(EMPLOYMENT, metrics)).isEmpty();
            assertThat(total().errors()).containsEntry(ProviderErrorType.REDIRECT, 1L);
            assertThat(wouldFollow.get()).isZero();
        } finally {
            server.stop(0);
        }
    }

    @Test
    void validatesRegistryAndSkipsFreelanceOnlyAndUnconfirmedBoards() {
        new ApplicationContextRunner().withUserConfiguration(EmployerCareersProvider.class)
                .withPropertyValues("workdone.providers.employer-careers.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(EmployerCareersProvider.class));
        assertThat(provider().fetchOffers(EMPLOYMENT, metrics)).isEmpty();
        var invalid = """
                [{"key":"disabled","ats":"LEVER","employer":"Synthetic","slug":"off"},
                 {"key":"wait","ats":"LEVER","employer":"Synthetic","slug":"wait","enabled":true},
                 {"key":"dup1","ats":"LEVER","employer":"Synthetic","slug":"Same","enabled":true,"accessConfirmed":true},
                 {"key":"dup2","ats":"LEVER","employer":"Synthetic","slug":"same"},
                 {"key":"Bad","ats":"LEVER","employer":"Synthetic","slug":"key"},
                 {"key":"url","ats":"LEVER","employer":"Synthetic","slug":"http://127.0.0.1"},
                 {"key":"path","ats":"LEVER","employer":"Synthetic","slug":"../private"},
                 {"key":"query","ats":"LEVER","employer":"Synthetic","slug":"a?limit=999"},
                 {"key":"wrong","ats":"OTHER","employer":"Synthetic","slug":"y"},
                 {"key":"region","ats":"LEVER","employer":"Synthetic","slug":"y","region":"US"}]
                """;
        var config = EmployerBoardRegistry.parse(invalid);
        assertThat(config.invalid()).isEqualTo(8);
        assertThat(config.disabled()).isEqualTo(1);
        assertThat(config.unconfirmed()).isEqualTo(1);
        assertThat(config.ready()).isEmpty();
        assertThat(EmployerBoardRegistry.parse(IntStream.range(0, 25).mapToObj(i -> "{}")
                .collect(Collectors.joining(",", "[", "]"))).invalid()).isEqualTo(25);
        var comparator = provider(board("a", "ASHBY", "safe", "", 50));
        var freelance = new SearchContext(List.of("backend"), null, false, 100, null, SearchContext.Target.FREELANCE);
        assertThat(SearchPlanner.plan(List.of(comparator), List.of(freelance), metrics)).isEmpty();
        verify(polls, never()).reserve(any());
        assertThatThrownBy(() -> new EmployerBoardClient(builder, URI.create("http://192.168.1.1")))
                .isInstanceOf(IllegalArgumentException.class);
        http.verify();
    }

    @Test
    void usesAtMostSixBoardsAndTwelveRequestsAndDetectsRepeatedPages() {
        when(polls.reserve(any())).thenReturn(new EmployerBoardPollStore.Reservation(NOW, 50));
        var configuration = new ArrayList<String>();
        for (int i = 1; i <= 7; i++) {
            configuration.add(board("board" + i, "LEVER", "site" + i, "", 1));
            if (i <= 6) {
                expect(lever("api.lever.co", "site" + i, 0), leverPage(0, 50));
                expect(lever("api.lever.co", "site" + i, 50), i == 1 ? leverPage(0, 50) : leverPage(50, 1));
            }
        }
        var provider = provider(configuration.toArray(String[]::new));
        var another = new SearchContext(List.of("private candidate text"), null, false, 100, null, SearchContext.Target.BOTH);
        var planned = SearchPlanner.plan(List.of(provider), List.of(EMPLOYMENT, another), metrics);
        assertThat(planned).hasSize(1);
        assertThat(provider.fetchPlanned(planned.getFirst(), metrics)).hasSize(6);
        assertThat(total().counts()).containsEntry(REQUESTS, 12L).containsEntry(SELECTED_BOARDS, 6L)
                .containsEntry(OMITTED_BOARDS, 1L).containsEntry(DEDUPLICATED_REQUESTS, 1L);
        http.verify();
    }

    @Test
    void respectsGlobalAndBoardResultLimitsAndLocalRotation() {
        when(polls.reserve(any())).thenReturn(new EmployerBoardPollStore.Reservation(NOW, 50));
        var config = new ArrayList<String>();
        for (int i = 1; i <= 5; i++) {
            config.add(board("board" + i, "GREENHOUSE", "site" + i, "", i == 1 ? 25 : 50));
            if (i <= 4) {
                expect("https://boards-api.greenhouse.io/v1/boards/site" + i + "/jobs?content=true",
                        IntStream.range(0, 110).mapToObj(id -> """
                                {"id":%d,"title":"Engineer %d","absolute_url":"https://jobs.example/jobs/%d"}
                                """.formatted(id + 1, id, id)).collect(Collectors.joining(",", "{\"jobs\":[", "]}")));
            }
        }
        var offers = provider(config.toArray(String[]::new)).fetchOffers(EMPLOYMENT, metrics);
        assertThat(offers).hasSize(150);
        assertThat(offers.getFirst().title()).isEqualTo("Engineer 50");
        assertThat(total().counts()).containsEntry(REQUESTS, 4L).containsEntry(OMITTED_BOARDS, 1L);
        assertThat(metrics.snapshot().get(SOURCE).sources().get("board1").counts()).containsEntry(RETURNED_OFFERS, 25L);
        http.verify();
    }

    private ProviderRunMetrics.Summary total() {
        return metrics.snapshot().get(SOURCE).total();
    }

    private EmployerCareersProvider provider(String... boards) {
        return new EmployerCareersProvider(builder, "[" + String.join(",", boards) + "]", polls, executor, CLOCK);
    }

    private void expect(String uri, String body) { expect(uri, withSuccess(body, MediaType.APPLICATION_JSON)); }

    private void expect(String uri, ResponseCreator response) {
        http.expect(request -> {
            assertThat(request.getURI()).isEqualTo(URI.create(uri));
            assertThat(request.getMethod()).isEqualTo(org.springframework.http.HttpMethod.GET);
            assertThat(request.getHeaders().getAccept()).containsExactly(MediaType.APPLICATION_JSON);
            assertThat(request.getHeaders().getFirst(HttpHeaders.AUTHORIZATION)).isNull();
            assertThat(request.getHeaders().getFirst(HttpHeaders.COOKIE)).isNull();
        }).andRespond(response);
    }

    static String board(String key, String ats, String slug, String region, int limit) {
        return """
                {"key":"%s","ats":"%s","employer":"Synthetic employer","slug":"%s","enabled":true,
                 "accessConfirmed":true,"maxResults":%d%s}
                """.formatted(key, ats, slug, limit, region);
    }

    private static String lever(String api, String slug, int offset) {
        return "https://" + api + "/v0/postings/" + slug + "?mode=json&skip=" + offset + "&limit=50";
    }

    private static String leverPage(int start, int count) {
        return IntStream.range(start, start + count).mapToObj(id -> """
                {"id":"%d","text":"Engineer %d","hostedUrl":"https://jobs.lever.co/synthetic/%d"}
                """.formatted(id, id, id)).collect(Collectors.joining(",", "[", "]"));
    }
}
