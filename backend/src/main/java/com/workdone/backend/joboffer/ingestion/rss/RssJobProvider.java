package com.workdone.backend.joboffer.ingestion.rss;

import com.rometools.rome.feed.synd.SyndEntry;
import com.rometools.rome.io.FeedException;
import com.rometools.rome.io.SyndFeedInput;
import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.model.OfferStatus;
import com.workdone.backend.common.util.ProviderCallExecutor;
import com.workdone.backend.common.util.ProviderCallExecutor.RequestFailure;
import com.workdone.backend.common.util.ProviderRunMetrics;
import com.workdone.backend.common.util.ProviderRunMetrics.Row;
import com.workdone.backend.joboffer.analysis.LocationGuard;
import com.workdone.backend.joboffer.ingestion.JobProvider;
import com.workdone.backend.joboffer.ingestion.SearchContext;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static com.workdone.backend.common.util.ProviderErrorType.*;

@Component
@ConditionalOnProperty(prefix = "workdone.providers.rss", name = "enabled", havingValue = "true")
public class RssJobProvider implements JobProvider {

    private static final String PROVIDER = "RSS_AGGREGATOR";
    private static final Set<String> FEED_CONTENT_TYPES = Set.of(
            "application/rss+xml", "application/atom+xml", "application/rdf+xml", "application/xml", "text/xml");

    private final RssProperties properties;
    private final LocationGuard locationGuard;
    private final ProviderCallExecutor executor;
    private final CloseableHttpClient client;

    public RssJobProvider(RssProperties properties, LocationGuard locationGuard, ProviderCallExecutor executor,
            @Qualifier("jobProviderHttpClient") CloseableHttpClient client) {
        this.properties = properties;
        this.locationGuard = locationGuard;
        this.executor = executor;
        this.client = client;
    }

    @Override public String sourceName() { return PROVIDER; }
    @Override public Scope scope() { return Scope.GLOBAL; }
    @Override public String requestKey(SearchContext context) { return PROVIDER; }
    @Override public String sourceOf(JobOfferRecord offer) { return offer.sourcePlatform(); }

    @Override
    public List<JobOfferRecord> fetchOffers(SearchContext context, ProviderRunMetrics metrics) {
        // Keep a provider summary even when every configured source is disabled.
        metrics.row(PROVIDER, null);
        var offers = new ArrayList<JobOfferRecord>();
        for (var source : properties.sources()) {
            if (Thread.currentThread().isInterrupted()) break;
            if (source.enabled()) offers.addAll(fetchSource(source, metrics.row(PROVIDER, source.name())));
        }
        return offers;
    }

    private List<JobOfferRecord> fetchSource(RssProperties.RssSource source, Row row) {
        String identity = PROVIDER + "/" + source.name();
        long started = System.nanoTime();
        try {
            URI uri = httpUri(source.url());
            if (uri == null || uri.getRawFragment() != null || ("http".equalsIgnoreCase(uri.getScheme()) && !"127.0.0.1".equals(uri.getHost()))) {
                executor.recordError(identity, row, INVALID_CONFIGURATION);
                return List.of();
            }
            List<SyndEntry> entries;
            try {
                entries = executor.execute(identity, row, false, () -> parse(fetchWithinDeadline(uri)));
            } catch (Exception e) {
                return List.of();
            }
            return JobProvider.collectOffers(entries, entry -> toRecord(entry, source.name()),
                    offer -> true, locationGuard::isAccepted, row);
        } catch (RuntimeException e) {
            executor.recordError(identity, row, OTHER);
            return List.of();
        } finally {
            row.addElapsed(started);
        }
    }

    private byte[] fetchWithinDeadline(URI uri) throws Exception {
        var request = new HttpGet(uri);
        request.setHeader("Accept", "application/rss+xml, application/atom+xml, application/xml, text/xml");
        var exchange = new FutureTask<>(() -> readFeed(request));
        Thread.ofVirtual().start(exchange);
        try {
            return exchange.get(properties.requestTimeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException | TimeoutException e) {
            request.cancel();
            exchange.cancel(true);
            throw e;
        } catch (ExecutionException e) {
            if (e.getCause() instanceof Exception failure) throw failure;
            throw new IllegalStateException("RSS exchange failed");
        }
    }

    private byte[] readFeed(HttpGet request) throws IOException {
        try (var response = client.executeOpen(null, request, null)) {
            int status = response.getCode();
            if (status != 200) {
                request.cancel();
                var retryAfter = response.getFirstHeader("Retry-After");
                throw RequestFailure.http(status, retryAfter == null ? null : retryAfter.getValue());
            }
            var contentType = response.getFirstHeader("Content-Type");
            if (contentType == null
                    || !FEED_CONTENT_TYPES.contains(contentType.getValue().split(";", 2)[0].strip().toLowerCase(Locale.ROOT))) {
                request.cancel();
                throw new RequestFailure(UNEXPECTED_CONTENT_TYPE);
            }
            var entity = response.getEntity();
            if (entity == null) throw new RequestFailure(INVALID_FEED);
            int limit = properties.maxResponseBytes();
            if (entity.getContentLength() > limit) {
                request.cancel();
                throw new RequestFailure(RESPONSE_TOO_LARGE);
            }
            try (var stream = entity.getContent()) {
                byte[] body = stream.readNBytes(limit + 1);
                if (body.length > limit) {
                    request.cancel();
                    throw new RequestFailure(RESPONSE_TOO_LARGE);
                }
                return body;
            }
        }
    }

    private List<SyndEntry> parse(byte[] body) {
        try (var input = new ByteArrayInputStream(body)) {
            var factory = DocumentBuilderFactory.newDefaultInstance();
            factory.setNamespaceAware(true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            factory.setAttribute("jdk.xml.maxElementDepth", "64");
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            var parser = factory.newDocumentBuilder();
            parser.setErrorHandler(new DefaultHandler());
            return new SyndFeedInput().build(parser.parse(input)).getEntries();
        } catch (FeedException | IOException | SAXException | ParserConfigurationException | IllegalArgumentException e) {
            throw new RequestFailure(INVALID_FEED);
        }
    }

    private JobOfferRecord toRecord(SyndEntry entry, String platform) {
        if (httpUri(entry.getLink()) == null) return null;
        return JobOfferRecord.builder()
                .id(UUID.randomUUID().toString())
                .title(entry.getTitle() == null ? "Bez tytułu" : entry.getTitle().replaceAll("\\s+", " ").trim())
                .companyName(entry.getAuthor() == null || entry.getAuthor().isBlank() ? platform : entry.getAuthor().trim())
                .sourceUrl(entry.getLink())
                .location("Remote")
                .rawDescription(entry.getDescription() == null ? "" : entry.getDescription().getValue())
                .techStack(List.of())
                .status(OfferStatus.NEW)
                .publishedAt(entry.getPublishedDate() == null ? null
                        : entry.getPublishedDate().toInstant().atZone(ZoneId.systemDefault()).toLocalDateTime())
                .sourcePlatform(platform)
                .build();
    }

    private static URI httpUri(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            URI uri = URI.create(value);
            if (uri.getHost() != null && uri.getRawUserInfo() == null
                    && ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))) {
                return uri;
            }
        } catch (IllegalArgumentException ignored) {
            // A configured URL or a feed entry may contain private data.
        }
        return null;
    }
}
