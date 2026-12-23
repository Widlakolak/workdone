package com.workdone.backend.joboffer.ingestion.rss;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.workdone.backend.common.util.ProviderCallExecutor;
import com.workdone.backend.common.util.ProviderErrorMetrics;
import com.workdone.backend.common.util.ProviderErrorType;
import com.workdone.backend.common.util.ProviderRunMetrics;
import com.workdone.backend.common.util.RestClientConfig;
import com.workdone.backend.joboffer.ingestion.SearchContext;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static com.workdone.backend.common.util.ProviderErrorType.*;
import static com.workdone.backend.common.util.ProviderRunMetrics.Counter.*;
import static org.assertj.core.api.Assertions.assertThat;

class RssJobProviderTest {

    private static final String PROVIDER = "RSS_AGGREGATOR";
    private static final String FEED = """
            <?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0"><channel><title>Fixture</title>
            <link>https://jobs.example.test</link><description>Remote jobs</description>
            <item><title>Java developer</title><link>https://jobs.example.test/1</link>
            <description>Some Java</description></item></channel></rss>
            """;
    private final Map<String, AtomicInteger> requests = new ConcurrentHashMap<>();
    private final Map<String, Response> responses = new ConcurrentHashMap<>();
    private final MutableClock clock = new MutableClock();
    private final ProviderErrorMetrics errors = new ProviderErrorMetrics();
    private final ProviderCallExecutor executor = new ProviderCallExecutor(errors, clock);
    private final CountDownLatch releaseBody = new CountDownLatch(1);
    private final CountDownLatch startedBody = new CountDownLatch(1);

    private HttpServer server;
    private AnnotationConfigApplicationContext clients;
    private java.util.concurrent.ExecutorService serverThreads;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        serverThreads = Executors.newVirtualThreadPerTaskExecutor();
        server.setExecutor(serverThreads);
        server.createContext("/", this::reply);
        server.start();
        clients = new AnnotationConfigApplicationContext(RestClientConfig.class);
    }

    @AfterEach
    void stopServer() {
        releaseBody.countDown();
        server.stop(0);
        serverThreads.close();
        clients.close();
    }

    @ParameterizedTest
    @CsvSource({"410,HTTP_GONE", "429,RATE_LIMITED", "503,HTTP_5XX", "302,REDIRECT"})
    void classifiesStatusWithoutParsingOrRetrying(int status, ProviderErrorType type) {
        responses.put("/fixture", new Response(status, "text/html", "<html>Unparseable response", false));
        var metrics = new ProviderRunMetrics();
        assertThat(provider(Duration.ofSeconds(3), 4096, source("fixture", true))
                .fetchOffers(context(), metrics)).isEmpty();
        assertFailure(metrics, "fixture", type);
        assertThat(calls("/fixture")).isOne();
        assertThat(calls("/other")).isZero();
        assertThat(errors.snapshot().get(PROVIDER + "/fixture")).containsEntry(type, 1L);
    }

    @Test
    void rejectsHtmlEvenWithSuccessStatusAndRejectsMalformedXml() {
        responses.put("/html", new Response(200, "text/html", FEED, false));
        responses.put("/broken", new Response(200, "application/rss+xml", "<rss><channel>", false));
        var metrics = new ProviderRunMetrics();
        assertThat(provider(Duration.ofSeconds(3), 4096, source("html", true), source("broken", true))
                .fetchOffers(context(), metrics)).isEmpty();
        assertFailure(metrics, "html", UNEXPECTED_CONTENT_TYPE);
        assertFailure(metrics, "broken", INVALID_FEED);
    }

    @Test
    void rejectsDoctypeWithoutFetchingExternalResources() {
        String doctype = "<!DOCTYPE rss SYSTEM \"" + base() + "/external-dtd\">";
        String feed = FEED.replace("<rss version", doctype + "<rss version");
        responses.put("/unsafe", new Response(200, "application/rss+xml", feed, false));
        var metrics = new ProviderRunMetrics();
        assertThat(provider(Duration.ofSeconds(3), 4096, source("unsafe", true))
                .fetchOffers(context(), metrics)).isEmpty();
        assertFailure(metrics, "unsafe", INVALID_FEED);
        assertThat(calls("/external-dtd")).isZero();
    }

    @Test
    void capsChunkedResponsesAndContinuesPastAStalledResponseBody() {
        responses.put("/slow", new Response(200, "application/rss+xml", FEED, true));
        responses.put("/large", new Response(200, "application/rss+xml", FEED.repeat(20), false));
        responses.put("/working", new Response(200, "application/rss+xml", FEED, false));
        var metrics = new ProviderRunMetrics();
        var result = provider(Duration.ofMillis(600), 1000, source("slow", true), source("large", true),
                source("working", true)).fetchOffers(context(), metrics);

        assertThat(startedBody.getCount()).isZero();
        assertFailure(metrics, "slow", TIMEOUT);
        assertFailure(metrics, "large", RESPONSE_TOO_LARGE);
        assertThat(calls("/slow")).isOne();
        assertThat(result).singleElement().satisfies(offer -> assertThat(offer.sourcePlatform()).isEqualTo("working"));
    }

    @Test
    void retainsEntriesWithoutUnsupportedEligibilityAssumptions() {
        String feed = FEED.replace("</channel>", """
                <item><title>Filtered role</title><link>https://jobs.example.test/2</link></item>
                </channel>
                """);
        responses.put("/working", new Response(200, "application/rss+xml; charset=utf-8", feed, false));
        var metrics = new ProviderRunMetrics();
        var result = provider(Duration.ofSeconds(3), 4096, source("disabled", false), source("working", true))
                .fetchOffers(context(), metrics);
        assertThat(calls("/disabled")).isZero();
        assertThat(result).hasSize(2);
        assertThat(result.getFirst()).satisfies(offer -> {
            assertThat(offer.title()).isEqualTo("Java developer");
            assertThat(offer.sourceUrl()).isEqualTo("https://jobs.example.test/1");
            assertThat(offer.companyName()).isNull();
            assertThat(offer.location()).isNull();
        });
        var report = metrics.snapshot().get(PROVIDER);
        assertThat(report.sources()).containsOnlyKeys("working");
        assertThat(report.sources().get("working").counts())
                .containsEntry(REQUESTS, 1L).containsEntry(SUCCESSFUL_REQUESTS, 1L)
                .containsEntry(RECEIVED_OFFERS, 2L).containsEntry(LOCATION_FILTERED, 0L)
                .containsEntry(RETURNED_OFFERS, 2L);
        assertThat(report.total()).isEqualTo(report.sources().get("working"));
    }

    @Test
    void rateLimitedSourceWaitsForRetryAfterWhileOtherSourcesContinue() {
        responses.put("/limited", new Response(429, "text/html", "not now", false));
        responses.put("/working", new Response(200, "application/rss+xml", FEED, false));
        var provider = provider(Duration.ofSeconds(3), 4096, source("limited", true), source("working", true));
        provider.fetchOffers(context(), new ProviderRunMetrics());
        var next = new ProviderRunMetrics();
        assertThat(provider.fetchOffers(context(), next)).hasSize(1);
        assertThat(sourceMetrics(next, "limited").counts()).containsEntry(REQUESTS, 0L);
        assertThat(sourceMetrics(next, "limited").errors()).containsEntry(RATE_LIMIT_COOLDOWN, 1L);
        assertThat(calls("/limited")).isOne();
        assertThat(calls("/working")).isEqualTo(2);
        clock.now = clock.now.plusSeconds(5);
        responses.put("/limited", new Response(200, "application/rss+xml", FEED, false));
        assertThat(provider.fetchOffers(context(), new ProviderRunMetrics())).hasSize(2);
    }

    @Test
    void atomKeepsStableSourceIdAndDeduplicatesEntriesAndIdenticalFeedUrls() {
        String item = """
                <entry><title>Fixture role</title><id>tag:jobs.example.test,2025:1</id>
                  <link href="https://jobs.example.test/1"/><updated>2025-01-01T00:00:00Z</updated></entry>
                """;
        String atom = """
                <feed xmlns="http://www.w3.org/2005/Atom"><title>Fixture feed</title>
                  <id>https://jobs.example.test/feed</id><updated>2025-01-01T00:00:00Z</updated>
                """ + item + item + "</feed>";
        responses.put("/atom", new Response(200, "application/atom+xml", atom, false));
        var metrics = new ProviderRunMetrics();
        var provider = provider(Duration.ofSeconds(3), 4096, source("atom", true),
                new RssProperties.RssSource("alias", base() + "/atom", true));
        assertThat(provider.fetchOffers(context(), metrics)).singleElement().satisfies(offer -> {
            assertThat(offer.externalId()).isEqualTo("tag:jobs.example.test,2025:1");
            assertThat(offer.sourcePlatform()).isEqualTo("atom");
            assertThat(offer.companyName()).isNull();
        });
        assertThat(calls("/atom")).isOne();
        assertThat(sourceMetrics(metrics, "alias").counts()).containsEntry(DEDUPLICATED_REQUESTS, 1L);
        assertThat(sourceMetrics(metrics, "atom").counts()).containsEntry(RECEIVED_OFFERS, 2L)
                .containsEntry(OFFERS_OMITTED, 1L).containsEntry(DUPLICATES, 1L);
    }

    @Test
    void retiredFeedIsSkippedOnLaterRuns() {
        responses.put("/gone", new Response(410, "text/plain", "fixture", false));
        var provider = provider(Duration.ofSeconds(3), 4096, source("gone", true));
        assertThat(provider.fetchOffers(context())).isEmpty();
        var metrics = new ProviderRunMetrics();
        assertThat(provider.fetchOffers(context(), metrics)).isEmpty();
        assertThat(calls("/gone")).isOne();
        assertThat(sourceMetrics(metrics, "gone").counts()).containsEntry(COOLDOWN_SKIPS, 1L)
                .containsEntry(REQUESTS, 0L);
    }

    @Test
    void broadWwrFeedAvoidsFetchingAnOverlappingCategory() throws Exception {
        var client = org.mockito.Mockito.mock(CloseableHttpClient.class);
        var response = new org.apache.hc.core5.http.message.BasicClassicHttpResponse(200);
        response.setHeader("Content-Type", "application/rss+xml");
        String fixture = FEED.replace("Java developer", "Example Labs: Java developer")
                .replace("Some Java</description>", """
                        <![CDATA[<strong>Headquarters:</strong> London,&nbsp; UK / USA ; Poland<br>URL: example.test]]>
                        </description><pubDate>Mon, 01 Jan 2024 12:00:00 GMT</pubDate>""");
        response.setEntity(new org.apache.hc.core5.http.io.entity.StringEntity(fixture));
        org.mockito.Mockito.when(client.executeOpen(org.mockito.ArgumentMatchers.isNull(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.isNull())).thenReturn(response);
        var category = new RssProperties.RssSource("category",
                "https://weworkremotely.com/categories/remote-back-end-programming-jobs.rss", true);
        var broad = new RssProperties.RssSource("general", "https://weworkremotely.com/remote-jobs.rss", true);
        var provider = new RssJobProvider(new RssProperties(true, Duration.ofSeconds(3), 4096, List.of(category, broad)),
                executor, client);
        var metrics = new ProviderRunMetrics();
        assertThat(provider.fetchOffers(context(), metrics)).singleElement().satisfies(offer -> {
            assertThat(offer.sourcePlatform()).isEqualTo("WeWorkRemotely");
            assertThat(provider.sourceOf(offer)).isEqualTo("general");
            assertThat(offer.title()).isEqualTo("Java developer");
            assertThat(offer.companyName()).isEqualTo("Example Labs");
            assertThat(offer.sourceMetadata().wwr().rawTitle()).isEqualTo("Example Labs: Java developer");
            assertThat(offer.sourceMetadata().employerLocation()).isEqualTo("London, GB, US, PL");
            assertThat(offer.location()).isNull();
            assertThat(offer.rawDescription()).contains("<strong>Headquarters:");
            assertThat(offer.publishedAt()).isEqualTo(Instant.parse("2024-01-01T12:00:00Z"));
            assertThat(offer.sourceMetadata().workMode()).isEqualTo("REMOTE");
            assertThat(offer.sourceMetadata().candidateLocation()).isNull();
        });
        assertThat(sourceMetrics(metrics, "category").counts()).containsEntry(DEDUPLICATED_REQUESTS, 1L)
                .containsEntry(REQUESTS, 0L);
        assertThat(sourceMetrics(metrics, "general").counts()).containsEntry(REQUESTS, 1L);
        assertThat(sourceMetrics(metrics, "general").coverage()).containsEntry("company", 1L)
                .containsEntry("headquarters", 1L).containsEntry("published", 1L)
                .containsEntry("sevenDaysOrOlder", 1L).doesNotContainKey("candidateScope");
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"Engineer", "Remote: Engineer", "WWR: Engineer",
            "Example: Backend: Java", ": Engineer", "Example:", "---: Engineer", "Example: ???"})
    void keepsUncertainTitleAndDoesNotGuessHeadquarters(String title) {
        var entry = com.workdone.backend.common.model.JobOfferRecord.builder().title(title).build();
        for (String html : List.of("", "<b>Headquarters:</b><br>URL: example.test",
                "Headquarters: USA<br>Headquarters: Poland")) {
            var offer = WwrMapper.normalize(entry.withRawDescription(html), "general");
            assertThat(offer.title()).isEqualTo(title);
            assertThat(offer.companyName()).isNull();
            assertThat(offer.sourceMetadata().employerLocation()).isNull();
            assertThat(offer.sourceMetadata().candidateLocation()).isNull();
        }
    }

    @Test
    void genericFeedDoesNotInheritWwrRules() {
        responses.put("/generic", new Response(200, "application/rss+xml",
                FEED.replace("Java developer", "Example: Engineer").replace("Some Java", "Headquarters: USA"), false));
        var offer = provider(Duration.ofSeconds(3), 4096, source("generic", true)).fetchOffers(context()).getFirst();
        assertThat(offer.title()).isEqualTo("Example: Engineer");
        assertThat(offer.companyName()).isNull();
        assertThat(offer.sourceMetadata()).isNull();
    }

    private RssJobProvider provider(Duration timeout, int limit, RssProperties.RssSource... sources) {
        return new RssJobProvider(new RssProperties(true, timeout, limit, List.of(sources)),
                executor, clients.getBean("jobProviderHttpClient", CloseableHttpClient.class));
    }

    private RssProperties.RssSource source(String name, boolean enabled) {
        return new RssProperties.RssSource(name, base() + "/" + name, enabled);
    }

    private static SearchContext context() {
        return SearchContext.builder().build();
    }

    private String base() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private int calls(String path) {
        var count = requests.get(path);
        return count == null ? 0 : count.get();
    }

    private void assertFailure(ProviderRunMetrics metrics, String source, ProviderErrorType type) {
        var stats = sourceMetrics(metrics, source);
        assertThat(stats.counts()).containsEntry(REQUESTS, 1L).containsEntry(SUCCESSFUL_REQUESTS, 0L)
                .containsEntry(FAILED_REQUESTS, 1L).containsEntry(RETURNED_OFFERS, 0L);
        assertThat(stats.errors()).containsOnlyKeys(type).containsEntry(type, 1L);
    }

    private ProviderRunMetrics.Summary sourceMetrics(ProviderRunMetrics metrics, String source) {
        return metrics.snapshot().get(PROVIDER).sources().get(source);
    }

    private void reply(HttpExchange exchange) throws IOException {
        try (exchange) {
            String path = exchange.getRequestURI().getPath();
            requests.computeIfAbsent(path, ignored -> new AtomicInteger()).incrementAndGet();
            var response = responses.getOrDefault(path, new Response(500, "text/plain", "Unexpected request", false));
            exchange.getResponseHeaders().set("Content-Type", response.contentType());
            if (response.status() == 429) exchange.getResponseHeaders().set("Retry-After", "5");
            if (response.status() == 302) exchange.getResponseHeaders().set("Location", base() + "/other");
            byte[] body = response.body().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(response.status(), 0);
            if (response.stall()) {
                exchange.getResponseBody().write(body, 0, 5);
                exchange.getResponseBody().flush();
                startedBody.countDown();
                try {
                    releaseBody.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            } else {
                exchange.getResponseBody().write(body);
            }
        }
    }

    private record Response(int status, String contentType, String body, boolean stall) {}

    private static final class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-01-01T00:00:00Z");
        @Override public Instant instant() { return now; }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
    }
}
