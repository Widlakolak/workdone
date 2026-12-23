package com.workdone.backend.joboffer.ingestion.rss;

import com.rometools.rome.feed.synd.SyndEntry;
import com.rometools.rome.io.FeedException;
import com.rometools.rome.io.SyndFeedInput;
import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.model.SourceMetadata;
import com.workdone.backend.common.util.ProviderCallExecutor;
import com.workdone.backend.common.util.ProviderCallExecutor.RequestFailure;
import com.workdone.backend.common.util.ProviderRunMetrics;
import com.workdone.backend.common.util.ProviderRunMetrics.Row;
import com.workdone.backend.joboffer.eligibility.Geography;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static com.workdone.backend.common.util.ProviderErrorType.*;
import static com.workdone.backend.common.util.ProviderRunMetrics.Counter.*;

@Component
@ConditionalOnProperty(prefix = "workdone.providers.rss", name = "enabled", havingValue = "true")
public class RssJobProvider implements JobProvider {

    private static final String PROVIDER = "RSS_AGGREGATOR";
    private static final Set<String> FEED_CONTENT_TYPES = Set.of(
            "application/rss+xml", "application/atom+xml", "application/rdf+xml", "application/xml", "text/xml");

    private final RssProperties properties;
    private final Set<URI> retired = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final ProviderCallExecutor executor;
    private final CloseableHttpClient client;

    public RssJobProvider(RssProperties properties, ProviderCallExecutor executor,
            @Qualifier("jobProviderHttpClient") CloseableHttpClient client) {
        this.properties = properties;
        this.executor = executor;
        this.client = client;
    }

    @Override public String sourceName() { return PROVIDER; }
    @Override public Scope scope() { return Scope.GLOBAL; }
    @Override public String requestKey(SearchContext context) { return PROVIDER; }
    @Override public String sourceOf(JobOfferRecord offer) {
        var metadata = offer.sourceMetadata();
        return metadata != null && metadata.wwr() != null ? metadata.wwr().feed() : offer.sourcePlatform();
    }

    @Override
    public List<JobOfferRecord> fetchOffers(SearchContext context, ProviderRunMetrics metrics) {
        // Keep a provider summary even when every configured source is disabled.
        metrics.row(PROVIDER, null);
        var offers = new ArrayList<JobOfferRecord>();
        var seen = new java.util.HashSet<URI>();
        boolean broad = properties.sources().stream().filter(RssProperties.RssSource::enabled)
                .map(source -> httpUri(source.url())).anyMatch(uri -> isWwr(uri) && "/remote-jobs.rss".equals(uri.getPath())
                        && uri.getRawQuery() == null);
        int limit = context.resultLimit(100, 100);
        for (var source : properties.sources()) {
            if (Thread.currentThread().isInterrupted()) break;
            if (!source.enabled()) continue;
            var row = metrics.row(PROVIDER, source.name());
            URI uri = httpUri(source.url());
            if (uri != null && (!seen.add(uri.normalize()) || broad && isWwr(uri) && uri.getPath().startsWith("/categories/"))) {
                row.increment(DEDUPLICATED_REQUESTS);
                continue;
            }
            if (offers.size() == limit) {
                row.increment(REQUESTS_OMITTED);
                continue;
            }
            offers.addAll(fetchSource(source, uri, limit - offers.size(), row));
        }
        return offers;
    }

    private static boolean isWwr(URI uri) {
        return uri != null && ("weworkremotely.com".equalsIgnoreCase(uri.getHost())
                || "www.weworkremotely.com".equalsIgnoreCase(uri.getHost()));
    }

    private List<JobOfferRecord> fetchSource(RssProperties.RssSource source, URI uri, int limit, Row row) {
        String identity = PROVIDER + "/" + source.name();
        long started = System.nanoTime();
        try {
            if (uri == null || uri.getRawFragment() != null || ("http".equalsIgnoreCase(uri.getScheme()) && !"127.0.0.1".equals(uri.getHost()))) {
                executor.recordError(identity, row, INVALID_CONFIGURATION);
                return List.of();
            }
            if (retired.contains(uri)) {
                row.increment(COOLDOWN_SKIPS);
                row.error(HTTP_GONE);
                return List.of();
            }
            List<SyndEntry> entries;
            try {
                entries = executor.execute(identity, row, false, () -> parse(fetchWithinDeadline(uri)));
            } catch (RequestFailure e) {
                if (e.type() == HTTP_GONE) retired.add(uri);
                return List.of();
            } catch (Exception e) {
                return List.of();
            }
            row.increment(PAGES_FETCHED);
            var ids = new java.util.HashSet<String>();
            var urls = new java.util.HashSet<String>();
            var unique = new ArrayList<SyndEntry>();
            for (var entry : entries) {
                boolean uniqueId = entry.getUri() == null || ids.add(entry.getUri());
                boolean uniqueUrl = entry.getLink() == null || urls.add(entry.getLink());
                if (uniqueId && uniqueUrl) unique.add(entry);
            }
            int duplicates = entries.size() - unique.size();
            row.add(RECEIVED_OFFERS, duplicates);
            row.add(OFFERS_OMITTED, duplicates);
            row.add(DUPLICATES, duplicates);
            var offers = JobProvider.collectOffers(unique, entry -> toRecord(entry, source.name(), uri), limit, row);
            var now = java.time.Instant.now();
            for (var offer : offers) {
                if (offer.companyName() != null) row.covered("company");
                var meta = offer.sourceMetadata();
                if (meta != null && meta.employerLocation() != null) row.covered("headquarters");
                if (Geography.hasCandidateScope(offer)) row.covered("candidateScope");
                if (offer.publishedAt() != null) {
                    row.covered("published");
                    var age = java.time.Duration.between(offer.publishedAt(), now);
                    row.covered(age.isNegative() ? "future" : age.toHours() < 24 ? "last24h"
                            : age.toDays() < 7 ? "oneToSevenDays" : "sevenDaysOrOlder");
                }
            }
            return offers;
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

    private JobOfferRecord toRecord(SyndEntry entry, String platform, URI feed) {
        if (httpUri(entry.getLink()) == null) return null;
        boolean remoteOk = "remoteok.com".equalsIgnoreCase(feed.getHost())
                || "www.remoteok.com".equalsIgnoreCase(feed.getHost());
        String source = isWwr(feed) ? "WeWorkRemotely" : remoteOk ? "RemoteOK" : platform;
        String remote = isWwr(feed) || remoteOk ? "REMOTE" : null;
        String uri = entry.getUri();
        String id = uri != null && !uri.equals(entry.getLink()) && uri.length() <= 255 ? uri : null;
        var offer = JobOfferRecord.builder()
                .externalId(id)
                .title(entry.getTitle())
                .sourceUrl(entry.getLink())
                .sourceMetadata(remote == null ? null : SourceMetadata.reported(null, remote, null, null, null))
                .rawDescription(entry.getDescription() == null ? "" : entry.getDescription().getValue())
                .techStack(List.of())
                .publishedAt(entry.getPublishedDate() == null ? null
                        : entry.getPublishedDate().toInstant())
                .sourcePlatform(source)
                .build();
        return isWwr(feed) ? WwrMapper.normalize(offer, platform) : offer;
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
