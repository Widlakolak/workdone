package com.workdone.backend.joboffer.ingestion.freelancehunt;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.model.Opportunity;
import com.workdone.backend.common.util.ProviderCallExecutor;
import com.workdone.backend.common.util.ProviderErrorMetrics;
import com.workdone.backend.common.util.ProviderErrorType;
import com.workdone.backend.common.util.ProviderRunMetrics;
import com.workdone.backend.configuration.LegacySettings;
import com.workdone.backend.configuration.Preferences;
import com.workdone.backend.configuration.SearchProfile;
import com.workdone.backend.configuration.SettingsSnapshot;
import com.workdone.backend.joboffer.analysis.ScoreThresholds;
import com.workdone.backend.joboffer.eligibility.RemunerationParser;
import com.workdone.backend.joboffer.ingestion.SearchContext;
import com.workdone.backend.joboffer.ingestion.SearchPlanner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.web.client.RestClient;

import java.net.SocketTimeoutException;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static com.workdone.backend.common.util.ProviderRunMetrics.Counter.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

@ExtendWith(OutputCaptureExtension.class)
class FreelancehuntProviderTest {
    private static final String TOKEN = "synthetic-fh-token";
    private static final SearchContext LEGACY = new SearchContext(List.of("java"), "Poland", true, 100, null);
    private static final SearchContext PROJECTS = new SearchContext(List.of("wdrożenie CRM", "API integration"), null,
            false, 100, null, SearchContext.Target.FREELANCE);

    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer http = MockRestServiceServer.bindTo(builder).build();
    private final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-01T10:00:00Z"));
    private final Clock clock = new Clock() {
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId zone) { return Clock.fixed(instant(), zone); }
        public Instant instant() { return now.get(); }
    };
    private final ProviderCallExecutor executor = new ProviderCallExecutor(new ProviderErrorMetrics(), clock);
    private final ProviderRunMetrics metrics = new ProviderRunMetrics();

    @Test
    void validatesOriginAndBuildsDocumentedRequestsWithoutFollowingNext() {
        assertThatIllegalArgumentException().isThrownBy(() -> new FreelancehuntProvider(builder, properties("true", TOKEN, "", "3", "30"),
                executor, clock, URI.create("https://other.example.test/v2")));
        expect(1, "69,99", page(open("922337203685477580812345", "123", """
                ,"description":"Opis aplikacji. Contact: recruiter@example.test. Telefon: +48 500 123 456",
                "skills":[{"id":101,"name":"API integration"}],"is_remote_job":true,
                "budget":{"amount":500.1234,"currency":"EUR"},"bid_count":3,
                "published_at":"2026-11-20T10:00:00+02:00","expired_at":"2026-12-10T10:00:00+02:00",
                "employer":{"login":"private-login","avatar":"private-avatar"}
                """), "https://foreign.example.test/stolen?arbitrary=7"));
        expect(2, "69,99", page(open("\"abc-987\"", "234", """
                ,"description_html":"<p>Text only</p><script>drop private JavaScript</script>",
                "is_remote_job":false,"budget":{"amount":1200,"currency":"PLN"}
                """), null));
        var offers = provider("true", TOKEN, "99,69,69", "3", "30").fetchOffers(LEGACY, metrics);
        assertThat(offers).extracting(JobOfferRecord::externalId).containsExactly("922337203685477580812345", "abc-987");
        var first = offers.getFirst();
        assertThat(first.sourceUrl()).isEqualTo("https://freelancehunt.com/project/example/123.html?ref=source#details");
        assertThat(first.companyName()).isNull();
        assertThat(first.rawDescription()).contains("Opis aplikacji").doesNotContain("example.test", "500 123 456");
        assertThat(first.techStack()).containsExactly("API integration");
        assertThat(first.publishedAt()).isEqualTo(Instant.parse("2026-11-20T08:00:00Z"));
        assertThat(first.sourceMetadata().workMode()).isEqualTo("REMOTE");
        assertThat(first.sourceMetadata().candidateLocation()).isNull();
        assertThat(first.opportunity().project().applicationDeadline()).isEqualTo("2026-12-10T08:00:00Z");
        assertThat(first.opportunity().project().deliveryDeadline()).isNull();
        assertThat(first.opportunity().project().proposalCount()).isEqualTo(3);
        assertThat(first.opportunityType()).isEqualTo(Opportunity.Type.FREELANCE_PROJECT);
        var salary = RemunerationParser.parse(first).alternatives().getFirst();
        assertThat(salary.minimum()).isEqualByComparingTo("500.1234");
        assertThat(salary.currency()).isEqualTo("EUR");
        assertThat(salary.period()).isNull();
        assertThat(salary.basis()).isNull();
        assertThat(salary.source()).isEqualTo(RemunerationParser.Source.ADVERTISED_PROJECT_BUDGET);
        assertThat(offers.getLast().rawDescription()).isEqualTo("Text only");
        assertThat(offers.getLast().sourceMetadata().workMode()).isNull();
        assertThat(offers.getLast().opportunity().project().remoteReported()).isFalse();
        assertThat(offers.getLast().opportunity().project().advertisedBudget().currency()).isEqualTo("PLN");
        http.verify();
    }

    @Test
    void rejectsPrivateAndInvalidResourcesKeepsRestrictedAndUnknownEvidence() {
        String known = open("1", "1", "");
        String hidden = open("2", "2", "").replace("\"is_personal\":false", "\"is_personal\":true");
        String plus = open("3", "3", "").replace("\"is_only_for_plus\":false", "\"is_only_for_plus\":true");
        String unknown = open("4", "4", "").replace(",\"is_only_for_plus\":false", "");
        String invalidLink = open("5", "5", "").replace("https://freelancehunt.com/", "https://api.freelancehunt.com/");
        String noWeb = open("6", "6", "").replace("\"web\"", "\"api\"");
        expect(1, null, page(String.join(",", known, hidden, plus, unknown, invalidLink, noWeb,
                "[]", "{\"id\":{},\"type\":\"project\"}"), null));
        var offers = provider("true", TOKEN, "", "3", "30").fetchOffers(PROJECTS, metrics);
        assertThat(offers).extracting(JobOfferRecord::externalId).containsExactly("1", "3", "4");
        assertThat(offers.get(1).opportunity().project().plusOnly()).isTrue();
        assertThat(offers.get(2).opportunity().project().plusOnly()).isNull();
        assertThat(offers.get(1).opportunity().restrictsNotification()).isTrue();
        assertThat(offers.getFirst().opportunity().restrictsNotification()).isFalse();
        assertThat(RemunerationParser.parse(offers.getFirst()).status()).isEqualTo(RemunerationParser.Status.MISSING);
        assertThat(summary().counts()).containsEntry(INVALID_OFFERS, 4L).containsEntry(ACCESS_RESTRICTED, 3L);
        http.verify();
    }

    @Test
    void stopsOnRepeatedPages() {
        String project = open("44", "44", "");
        expect(1, null, page(project, "untrusted"));
        expect(2, null, page(project, "untrusted"));
        assertThat(provider("true", TOKEN, "", "3", "30").fetchOffers(PROJECTS, metrics)).hasSize(1);
        assertThat(summary().counts()).containsEntry(REQUESTS, 2L).containsEntry(OFFERS_OMITTED, 1L);
        http.verify();
    }

    @Test
    void enforcesPageAndObservationBudgetsAcrossOneFeed() {
        for (int page = 1; page <= 3; page++)
            expect(page, null, page(open("" + page, "" + page, ""), "https://foreign.test/next"));
        assertThat(provider("true", TOKEN, "", "3", "30").fetchOffers(PROJECTS, metrics)).hasSize(3);
        assertThat(summary().counts()).containsEntry(REQUESTS, 3L);
        http.verify();
    }

    @Test
    void capsObservationsEvenWhenThereIsAnotherPage() {
        var items = IntStream.rangeClosed(1, 34).mapToObj(value -> open("" + value, "" + value, ""))
                .collect(Collectors.joining(","));
        expect(1, null, page(items, "untrusted"));
        assertThat(provider("true", TOKEN, "", "3", "30").fetchOffers(PROJECTS, metrics)).hasSize(30);
        assertThat(summary().counts()).containsEntry(RECEIVED_OFFERS, 34L).containsEntry(OFFERS_OMITTED, 4L);
        http.verify();
    }

    @ParameterizedTest
    @CsvSource({"401,HTTP_UNAUTHORIZED", "403,HTTP_FORBIDDEN", "404,HTTP_NOT_FOUND",
            "410,HTTP_GONE", "429,RATE_LIMITED", "503,HTTP_5XX", "302,REDIRECT"})
    void preservesEarlierResultsAndStopsOnHttpErrors(int status, ProviderErrorType type, CapturedOutput output) {
        expect(1, null, page(open("1", "1", ""), "untrusted"));
        expect(2, null, withStatus(HttpStatus.valueOf(status)).body("Unsafe body including " + TOKEN));
        assertThat(provider("true", TOKEN, "", "3", "30").fetchOffers(PROJECTS, metrics)).hasSize(1);
        assertThat(summary().errors()).containsEntry(type, 1L);
        assertThat(summary().counts()).containsEntry(REQUESTS, 2L);
        assertThat(output.getAll()).doesNotContain(TOKEN, "Unsafe body");
        http.verify();
    }

    @Test
    void honorsRetryAfterBeyondTheNormalPollInterval() {
        expect(1, null, withStatus(HttpStatus.TOO_MANY_REQUESTS).header("Retry-After", "10800"));
        expect(1, null, page("", null));
        var provider = provider("true", TOKEN, "", "3", "30");
        assertThat(provider.fetchOffers(PROJECTS, metrics)).isEmpty();
        now.updateAndGet(value -> value.plus(Duration.ofMinutes(121)));
        assertThat(provider.fetchOffers(PROJECTS, metrics)).isEmpty();
        assertThat(summary().counts()).containsEntry(REQUESTS, 1L).containsEntry(COOLDOWN_SKIPS, 1L);
        now.updateAndGet(value -> value.plus(Duration.ofMinutes(60)));
        assertThat(provider.fetchOffers(PROJECTS, metrics)).isEmpty();
        assertThat(summary().counts()).containsEntry(REQUESTS, 2L).containsEntry(EMPTY_RESPONSES, 1L);
        http.verify();
    }

    @Test
    void acceptsStandardLimitHeadersAndStopsPagination() {
        expect(1, null, withSuccess(envelope(open("1", "1", ""), "untrusted"), MediaType.APPLICATION_JSON)
                .header("RateLimit-Remaining", "0").header("RateLimit-Reset", "10800"));
        var provider = provider("true", TOKEN, "", "3", "30");
        assertThat(provider.fetchOffers(PROJECTS, metrics)).hasSize(1);
        now.updateAndGet(value -> value.plus(Duration.ofMinutes(121)));
        assertThat(provider.fetchOffers(PROJECTS, metrics)).isEmpty();
        assertThat(summary().counts()).containsEntry(REQUESTS, 1L).containsEntry(COOLDOWN_SKIPS, 1L);
        http.verify();
    }

    @Test
    void rejectsTimeoutOversizeMalformedJsonAndOtherMedia() {
        var cases = List.of(withException(new SocketTimeoutException("redacted")),
                withSuccess(" ".repeat(2 * 1024 * 1024 + 1), MediaType.APPLICATION_JSON),
                withSuccess("{\"data\":[", MediaType.APPLICATION_JSON), withSuccess("HTML", MediaType.TEXT_HTML));
        var types = List.of(ProviderErrorType.TIMEOUT, ProviderErrorType.RESPONSE_TOO_LARGE,
                ProviderErrorType.INVALID_RESPONSE, ProviderErrorType.UNEXPECTED_CONTENT_TYPE);
        var provider = provider("true", TOKEN, "", "3", "30");
        cases.forEach(response -> expect(1, null, response));
        for (int i = 0; i < cases.size(); i++) {
            assertThat(provider.fetchOffers(PROJECTS, metrics)).isEmpty();
            assertThat(summary().errors()).containsEntry(types.get(i), 1L);
            now.updateAndGet(value -> value.plus(Duration.ofHours(3)));
        }
        http.verify();
    }

    @Test
    void gatesRequestsOnConsentAndCredentialsAndBoundsConfiguration() {
        assertThat(provider("false", TOKEN, "1", "3", "30").fetchOffers(LEGACY, metrics)).isEmpty();
        assertThat(provider("true", "", "1", "3", "30").fetchOffers(LEGACY, metrics)).isEmpty();
        assertThat(provider("true", "token\r\nheader: injected", "1", "3", "30").fetchOffers(LEGACY, metrics)).isEmpty();
        assertThat(provider("true", TOKEN, "", "3", "30").fetchOffers(LEGACY, metrics)).isEmpty();
        assertThat(provider("true", TOKEN, "0", "3", "30").fetchOffers(PROJECTS, metrics)).isEmpty();
        assertThat(provider("true", TOKEN, "1", "4", "30").fetchOffers(PROJECTS, metrics)).isEmpty();
        assertThat(provider("true", TOKEN, "1", "3", "31").fetchOffers(PROJECTS, metrics)).isEmpty();
        assertThat(summary().errors()).containsEntry(ProviderErrorType.ACCESS_UNCONFIRMED, 1L)
                .containsEntry(ProviderErrorType.MISSING_AUTHORIZATION, 2L)
                .containsEntry(ProviderErrorType.INVALID_CONFIGURATION, 4L);
        assertThat(summary().counts()).containsEntry(REQUESTS, 0L);
        assertThat(properties("true", TOKEN, "1", "3", "30").toString()).doesNotContain(TOKEN);
        http.verify();
    }

    @Test
    void springConfigurationIsOptIn() {
        new ApplicationContextRunner().withUserConfiguration(FreelancehuntProvider.class)
                .withPropertyValues("workdone.providers.freelancehunt.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(FreelancehuntProvider.class));
    }

    @Test
    void usesOneFeedForExplicitStructuredProjectsAndSkipsEmploymentOnly() {
        var legacy = new LegacySettings(ScoreThresholds.DEFAULTS, List.of(), List.of(), true, false, "mid");
        var settings = new SettingsSnapshot(1, legacy, Preferences.EMPTY, null);
        var markets = List.of(new SearchPlanner.Market("Warsaw", true), new SearchPlanner.Market("London", false));
        var employment = profile(SearchProfile.Key.JAVA_BACKEND, true, "backend");
        var disabled = profile(SearchProfile.Key.FREELANCE_DEVELOPER, false, "design");
        var freelance = profile(SearchProfile.Key.FREELANCE_DEVELOPER, true, "integracja usług");
        var provider = provider("true", TOKEN, "", "3", "30");
        assertThat(SearchPlanner.plan(List.of(provider), SearchPlanner.structured(settings, List.of(employment, disabled), markets),
                metrics)).isEmpty();
        var plan = SearchPlanner.plan(List.of(provider), SearchPlanner.structured(settings, List.of(employment, freelance), markets),
                metrics);
        assertThat(plan).hasSize(1);
        assertThat(plan.getFirst().criteria()).extracting(SearchContext::target)
                .containsExactly(SearchContext.Target.FREELANCE, SearchContext.Target.FREELANCE);
        expect(1, null, page("", null));
        assertThat(provider.fetchPlanned(plan.getFirst(), metrics)).isEmpty();
        assertThat(summary().counts()).containsEntry(DEDUPLICATED_REQUESTS, 1L).containsEntry(REQUESTS, 1L);
        http.verify();
    }

    private static SearchProfile.Revision profile(SearchProfile.Key key, boolean enabled, String query) {
        return new SearchProfile.Revision(key, UUID.randomUUID(), Instant.EPOCH, 1, Instant.EPOCH,
                new SearchProfile.Settings(1, "Fixture", enabled, Preferences.Priority.MAIN, List.of(key),
                        new Preferences.Criteria(List.of(query), null, null, null), Preferences.EMPTY));
    }

    private FreelancehuntProvider provider(String consent, String token, String skills, String pages, String results) {
        return new FreelancehuntProvider(builder, properties(consent, token, skills, pages, results), executor, clock);
    }

    private static FreelancehuntProperties properties(String consent, String token, String skills, String pages, String results) {
        return new FreelancehuntProperties(consent, token, skills, pages, results, "120");
    }

    private ProviderRunMetrics.Summary summary() {
        return metrics.snapshot().get(FreelancehuntProvider.SOURCE).total();
    }

    private void expect(int number, String filter, ResponseCreator response) {
        http.expect(request -> {
            assertThat(request.getURI().toASCIIString()).startsWith("https://api.freelancehunt.com/v2/projects?");
            assertThat(request.getMethod()).isEqualTo(HttpMethod.GET);
            assertThat(request.getURI().getQuery()).isEqualTo("page[number]=" + number
                    + (filter == null ? "" : "&filter[skill_id]=" + filter));
            assertThat(request.getHeaders().getFirst(HttpHeaders.AUTHORIZATION)).isEqualTo("Bearer " + TOKEN);
            assertThat(request.getHeaders().getFirst(HttpHeaders.ACCEPT_LANGUAGE)).isEqualTo("en");
            assertThat(request.getHeaders().getAccept()).containsExactly(MediaType.APPLICATION_JSON);
        }).andRespond(response);
    }

    private static ResponseCreator page(String items, String next) {
        return withSuccess(envelope(items, next), MediaType.parseMediaType("application/vnd.api+json"));
    }

    private static String envelope(String items, String next) {
        return "{\"data\":[" + items + "],\"links\":{\"next\":" + (next == null ? "null" : "\"" + next + "\"")
                + "},\"meta\":{\"unknown\":true}}";
    }

    private static String open(String id, String path, String extras) {
        return """
                {"id":%s,"type":"project","attributes":{"name":"REST API integration",
                   "status":{"id":11,"name":"Open for proposals"},"is_personal":false,"is_only_for_plus":false%s},
                 "links":{"self":{"web":"https://freelancehunt.com/project/example/%s.html?ref=source#details"}}}
                """.formatted(id, extras, path);
    }
}
