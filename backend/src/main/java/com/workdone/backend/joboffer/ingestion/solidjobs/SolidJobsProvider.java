package com.workdone.backend.joboffer.ingestion.solidjobs;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.util.ProviderCallExecutor;
import com.workdone.backend.common.util.ProviderCallExecutor.RequestFailure;
import com.workdone.backend.common.util.ProviderRunMetrics;
import com.workdone.backend.common.util.ProviderRunMetrics.Row;
import com.workdone.backend.joboffer.analysis.OfferMatchingService;
import com.workdone.backend.joboffer.ingestion.JobProvider;
import com.workdone.backend.joboffer.ingestion.ProviderJson;
import com.workdone.backend.joboffer.ingestion.SearchContext;
import com.workdone.backend.joboffer.ingestion.SearchPlanner;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.HtmlUtils;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;

import static com.workdone.backend.common.util.ProviderErrorType.INVALID_CONFIGURATION;
import static com.workdone.backend.common.util.ProviderErrorType.INVALID_RESPONSE;
import static com.workdone.backend.common.util.ProviderRunMetrics.Counter.*;

@Component
@EnableConfigurationProperties(SolidJobsProperties.class)
@ConditionalOnProperty(prefix = "workdone.providers.solid-jobs", name = "enabled", havingValue = "true")
public class SolidJobsProvider implements JobProvider {
    public static final String SOURCE = "SOLID_JOBS";
    private static final Set<String> DIVISIONS = Set.of("IT", "Engineering", "Marketing", "Sales", "HR",
            "Logistics", "Finances", "Other");
    private static final Set<String> EXPERIENCES = Set.of("None", "Intern", "Junior", "Regular", "Senior");
    private static final Set<String> ALL_CITIES = Set.of("pl", "poland", "polska", "remote", "anywhere", "remote_global");
    private static final Duration POLL_INTERVAL = Duration.ofHours(1);
    private static final int PAGE_SIZE = 25;
    private static final int MAX_QUERIES = 4;
    private static final int MAX_PAGES = 2;
    private static final int MAX_OFFERS = 120;
    private static final int MAX_BODY_BYTES = 1024 * 1024;

    private final RestClient client;
    private final SolidJobsProperties properties;
    private final ProviderCallExecutor executor;
    private final Clock clock;

    public SolidJobsProvider(@Qualifier("jobProviderRestClientBuilder") RestClient.Builder builder,
                             SolidJobsProperties properties, ProviderCallExecutor executor, Clock clock) {
        this.client = builder.clone().build();
        this.properties = properties;
        this.executor = executor;
        this.clock = clock;
    }

    @Override public String sourceName() { return SOURCE; }

    @Override public boolean plansOwnQueries() { return true; }

    @Override public boolean supports(SearchContext context) { return context.resultLimit(50, 50) > 0; }

    @Override
    public List<JobOfferRecord> fetchPlanned(SearchPlanner.Request request, ProviderRunMetrics metrics) {
        return collect(request, metrics);
    }

    @Override
    public List<JobOfferRecord> fetchOffers(SearchContext context, ProviderRunMetrics metrics) {
        return supports(context) ? collect(new SearchPlanner.Request(this, List.of(context)), metrics) : List.of();
    }

    private List<JobOfferRecord> collect(SearchPlanner.Request request, ProviderRunMetrics metrics) {
        Row row = metrics.row(SOURCE, null);
        long started = System.nanoTime();
        try {
            var settings = settings();
            var queries = plan(request, settings, row);
            if (queries.isEmpty()) return List.of();
            executor.reservePoll(SOURCE, row, POLL_INTERVAL);
            var results = new ArrayList<JobOfferRecord>();
            var accepted = new HashSet<ListingKey>();
            Instant now = clock.instant();
            for (var query : queries) {
                if (Thread.currentThread().isInterrupted()) break;
                if (results.size() >= MAX_OFFERS) {
                    if (request.rotates()) row.increment(REQUESTS_OMITTED);
                    continue;
                }
                long attemptsBefore = row.count(REQUESTS);
                try {
                    results.addAll(fetch(query, settings, row, accepted, now, MAX_OFFERS - results.size()));
                } finally {
                    if (row.count(REQUESTS) > attemptsBefore) {
                        request.attempted(query.criteria(), query.key().division(), row);
                    }
                }
            }
            return List.copyOf(results);
        } catch (IllegalArgumentException ex) {
            executor.recordError(SOURCE, row, INVALID_CONFIGURATION);
            return List.of();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return List.of();
        } catch (RequestFailure ex) {
            return List.of();
        } finally {
            row.addElapsed(started);
        }
    }

    private List<Query> plan(SearchPlanner.Request request, Settings settings, Row metrics) {
        var groups = new ArrayList<List<Query>>();
        for (var context : request.criteria()) {
            if (!supports(context)) continue;
            String location = context.location() == null ? "" : context.location();
            String city = ALL_CITIES.contains(location.toLowerCase(Locale.ROOT)) ? "" : location;
            var terms = settings.terms().isEmpty() ? terms(context.keywords()) : settings.terms();
            if (city.length() > 100 || terms.isEmpty() && !context.keywords().isEmpty()) {
                metrics.add(REQUESTS_OMITTED, settings.divisions().size());
                continue;
            }
            groups.add(request.orderVariants(context, settings.divisions()).stream()
                    .map(division -> new Query(new QueryKey(division, city.toLowerCase(Locale.ROOT), terms),
                            city, context.remoteOnly(), context.resultLimit(50, 50), List.of(context)))
                    .toList());
        }
        var queries = request.orderQueries(groups, query -> query.criteria().getFirst(), Query::key, MAX_QUERIES);
        var selected = new LinkedHashMap<QueryKey, Query>();
        for (var query : queries) {
            var existing = selected.get(query.key());
            if (existing != null) {
                var criteria = new ArrayList<>(existing.criteria());
                criteria.addAll(query.criteria());
                selected.put(query.key(), new Query(query.key(), existing.city(), existing.remoteOnly() && query.remoteOnly(),
                        Math.max(existing.limit(), query.limit()), criteria));
                metrics.increment(DEDUPLICATED_REQUESTS);
            } else if (selected.size() < MAX_QUERIES) {
                selected.put(query.key(), query);
            } else {
                metrics.increment(REQUESTS_OMITTED);
            }
        }
        selected.values().forEach(query -> request.planned(query.criteria(), metrics));
        return List.copyOf(selected.values());
    }

    private List<JobOfferRecord> fetch(Query query, Settings settings, Row metrics, Set<ListingKey> accepted,
                                      Instant now, int remaining) {
        var results = new ArrayList<JobOfferRecord>();
        var seen = new HashSet<ListingKey>();
        int limit = Math.min(remaining, query.limit());
        int pageSize = Math.min(PAGE_SIZE, Math.max(1, limit));
        for (int page = 0; page < MAX_PAGES && results.size() < limit; page++) {
            ProviderJson.Page<SolidJobsListing> response;
            try {
                int index = page;
                response = executor.execute(SOURCE, metrics, false, () -> request(query, settings, index, pageSize));
            } catch (Exception ex) {
                break;
            }
            metrics.increment(PAGES_FETCHED);
            metrics.add(RECEIVED_OFFERS, response.items().size());
            if (response.items().isEmpty()) {
                metrics.increment(EMPTY_RESPONSES);
                break;
            }
            int seenBefore = seen.size();
            int read = Math.min(pageSize, response.items().size());
            for (int item = 0; item < read && results.size() < limit; item++) {
                var listing = response.items().get(item);
                var offer = listing == null ? null : SolidJobsMapper.toOffer(listing, query.key().division());
                if (offer == null) {
                    metrics.increment(INVALID_OFFERS);
                    continue;
                }
                var key = new ListingKey(offer.externalId(), offer.sourceUrl());
                if (!seen.add(key) || accepted.contains(key)) {
                    metrics.increment(OFFERS_OMITTED);
                } else if (!eligibleForCollection(query, listing, offer, now, metrics)) {
                    continue;
                } else {
                    accepted.add(key);
                    results.add(offer);
                    metrics.increment(RETURNED_OFFERS);
                }
                if (results.size() == limit) read = item + 1;
            }
            metrics.add(OFFERS_OMITTED, response.items().size() - read);
            if (seen.size() == seenBefore || page + 1 >= pages(response, pageSize)) break;
        }
        return results;
    }

    private boolean eligibleForCollection(Query query, SolidJobsListing listing, JobOfferRecord offer, Instant now, Row row) {
        var expires = SolidJobsMapper.date(listing.validTo());
        if (expires != null && !expires.isAfter(now)) {
            row.increment(OFFERS_OMITTED);
            return false;
        }
        if (query.remoteOnly() && Boolean.FALSE.equals(listing.isRemote())) {
            row.increment(LOCATION_FILTERED);
            return false;
        }
        var terms = query.key().terms();
        if (terms.isEmpty()) return true;
        String text = Stream.of(offer.title(), offer.companyName(), offer.rawDescription(),
                        Objects.toString(offer.techStack(), ""), Objects.toString(offer.sourceMetadata().categories(), ""))
                .filter(Objects::nonNull).collect(java.util.stream.Collectors.joining(" "));
        String searchable = HtmlUtils.htmlUnescape(text.replaceAll("<[^<>]++>", " "))
                .toLowerCase(Locale.ROOT).replaceAll("(?U)\\s+", " ");
        if (terms.stream().anyMatch(term -> OfferMatchingService.containsTerm(searchable, term))) return true;
        row.increment(KEYWORD_FILTERED);
        return false;
    }

    private ProviderJson.Page<SolidJobsListing> request(Query query, Settings settings, int index, int pageSize) throws Exception {
        var response = ProviderJson.jobs(client.get().uri(uri(query, settings, index, pageSize))
                        .header("X-Api-Version", "1.0"),
                SolidJobsListing.class, "totalCount", MAX_BODY_BYTES);
        if (!Objects.equals(response.pageIndex(), index)
                || response.totalPages() != null && response.totalPages() <= index && !response.items().isEmpty())
            throw new RequestFailure(INVALID_RESPONSE);
        return response;
    }

    private URI uri(Query query, Settings settings, int index, int pageSize) {
        var builder = UriComponentsBuilder.fromUriString(settings.baseUrl())
                .pathSegment("offers", query.key().division()).queryParam("campaign", settings.campaign())
                .queryParam("pageIndex", index).queryParam("pageSize", pageSize)
                .queryParam("sortActive", "validFrom").queryParam("sortDirection", "desc");
        var values = new LinkedHashMap<String, String>();
        if (!query.city().isEmpty()) {
            builder.queryParam("search.cities", "{cities}");
            values.put("cities", query.city());
        }
        settings.experiences().forEach(experience -> builder.queryParam("search.experiences", experience));
        for (String term : query.key().terms()) {
            String name = "term" + values.size();
            builder.queryParam("search.searchTerm", "{" + name + "}");
            values.put(name, term);
        }
        return builder.encode().buildAndExpand(values).toUri();
    }

    private static long pages(ProviderJson.Page<?> response, int pageSize) {
        if (response.totalPages() != null) return response.totalPages();
        if (response.total() != null) return (response.total() + pageSize - 1L) / pageSize;
        return response.items().size() < pageSize ? response.pageIndex() + 1L : MAX_PAGES;
    }

    private Settings settings() {
        var divisions = properties.divisions() == null ? List.<String>of() : properties.divisions();
        var experiences = properties.experiences() == null ? List.<String>of() : properties.experiences().stream().distinct().toList();
        var configuredTerms = properties.searchTerms() == null ? List.<String>of() : properties.searchTerms();
        if (properties.campaign() == null || !properties.campaign().matches("[a-z0-9-]{1,64}")
                || divisions.isEmpty() || divisions.size() > MAX_QUERIES || !DIVISIONS.containsAll(divisions)
                || experiences.size() > EXPERIENCES.size() || !EXPERIENCES.containsAll(experiences)
                || configuredTerms.size() > 10 || configuredTerms.stream().anyMatch(term -> term == null || term.length() > 80))
            throw new IllegalArgumentException("Invalid SOLID.Jobs configuration");
        return new Settings(ProviderJson.httpsEndpoint(properties.baseUrl()), properties.campaign(),
                divisions.stream().distinct().toList(), terms(configuredTerms), experiences);
    }

    private static List<String> terms(List<String> terms) {
        return terms.stream().map(term -> term.strip().replaceAll("(?U)\\s+", " ").toLowerCase(Locale.ROOT))
                .filter(term -> !term.isEmpty() && term.length() <= 80).distinct().limit(10).sorted().toList();
    }

    private record Settings(String baseUrl, String campaign, List<String> divisions, List<String> terms,
                            List<String> experiences) {}
    private record QueryKey(String division, String cityKey, List<String> terms) {}
    private record Query(QueryKey key, String city, boolean remoteOnly, int limit, List<SearchContext> criteria) {}
    private record ListingKey(String id, String url) {}
}
