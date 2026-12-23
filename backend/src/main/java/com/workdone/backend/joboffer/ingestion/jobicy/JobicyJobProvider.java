package com.workdone.backend.joboffer.ingestion.jobicy;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.util.ProviderCallExecutor;
import com.workdone.backend.common.util.ProviderRunMetrics;
import com.workdone.backend.joboffer.ingestion.JobProvider;
import com.workdone.backend.joboffer.ingestion.ProviderJson;
import com.workdone.backend.joboffer.ingestion.SearchContext;
import com.workdone.backend.joboffer.ingestion.SearchPlanner;
import com.workdone.backend.joboffer.matching.MatchingVocabulary;
import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;


import static com.workdone.backend.common.util.ProviderRunMetrics.Counter.*;

@Component
@EnableConfigurationProperties(JobicyProperties.class)
@ConditionalOnProperty(prefix = "workdone.providers.jobicy", name = "enabled", havingValue = "true")
public class JobicyJobProvider implements JobProvider {

    private static final String SOURCE_NAME = "JOBICY";

    private final RestClient restClient;
    private final JobicyMapper mapper;
    private final JobicyProperties properties;
    private final ProviderCallExecutor callExecutor;

    public JobicyJobProvider(@Qualifier("jobProviderRestClientBuilder") RestClient.Builder restClientBuilder,
                             JobicyProperties properties,
                             JobicyMapper mapper,
                             ProviderCallExecutor callExecutor) {
        this.restClient = restClientBuilder.clone()
                .build();
        this.mapper = mapper;
        this.properties = properties;
        this.callExecutor = callExecutor;
    }

    @Override
    public String sourceName() {
        return SOURCE_NAME;
    }

    @Override
    public Scope scope() { return Scope.GLOBAL; }

    @Override
    public boolean supports(SearchContext context) { return context.remoteOnly() && limit(context) > 0; }

    private int limit(SearchContext context) { return context.resultLimit(properties.count(), properties.count()); }

    @Override
    public boolean plansOwnQueries() { return true; }

    private record Filter(String geo, String industry, String tag) {}

    private Filter configured() {
        return new Filter(properties.geo(), properties.industry(), properties.tag());
    }

    private URI requestUri(Filter filter, int count) {
        var uri = UriComponentsBuilder.fromUriString(ProviderJson.httpsEndpoint(properties.baseUrl()))
                .queryParam("count", count);
        if (filter.geo() != null) uri.queryParam("geo", filter.geo());
        if (filter.industry() != null) uri.queryParam("industry", filter.industry());
        if (filter.tag() != null) uri.queryParam("tag", "{tag}");
        return filter.tag() == null ? uri.build().encode().toUri() : uri.encode().buildAndExpand(filter.tag()).toUri();
    }

    @Override
    public String requestKey(SearchContext context) { return requestUri(configured(), limit(context)).toASCIIString(); }

    private Map<String, Filter> variants(SearchContext context) {
        if (properties.tag() != null) return Map.of();
        var filters = new LinkedHashMap<String, Filter>();
        for (String term : context.keywords()) {
            if (term.length() < 2 || term.length() > 140 || term.contains(",") || term.contains("\"")
                    || term.codePoints().anyMatch(Character::isISOControl)) continue;
            String slot = "tag/" + context.keywords().indexOf(term);
            filters.put(slot, new Filter(properties.geo(), properties.industry(), term));
            if ("europe".equals(properties.geo())) {
                filters.put(slot + "/global", new Filter(null, properties.industry(), term));
            }
        }
        if (properties.industry() == null) {
            for (String slug : List.of("engineering", "data-science")) {
                if (slug.equals(context.industry()) || context.keywords().contains(slug.replace('-', ' '))) {
                    filters.put(slug, new Filter(properties.geo(), slug, null));
                }
            }
        }
        return filters;
    }

    @Override
    public List<JobOfferRecord> fetchPlanned(SearchPlanner.Request request, ProviderRunMetrics metrics) {
        if (!request.rotates()) {
            var row = metrics.row(SOURCE_NAME, null);
            request.planned(request.criteria(), row);
            row.add(DEDUPLICATED_REQUESTS, request.criteria().size() - 1);
            return fetchOffers(request.query(), metrics);
        }
        var slots = new LinkedHashMap<SearchContext, String>();
        Filter selected = null;
        if (!request.sharedFeedDue()) {
            for (var context : request.criteria()) {
                var variants = variants(context);
                if (variants.isEmpty()) continue;
                if (selected == null) {
                    var ordered = request.orderVariants(context, List.copyOf(variants.keySet()));
                    selected = variants.get(ordered.getFirst());
                }
                for (var entry : variants.entrySet()) {
                    if (entry.getValue().equals(selected)) slots.put(context, entry.getKey());
                }
            }
        }
        boolean shared = selected == null;
        var filter = shared ? configured() : selected;
        var covered = shared ? request.criteria() : List.copyOf(slots.keySet());
        String label = shared ? "FEED" : (filter.tag() == null ? "INDUSTRY" : "TAG")
                + (filter.geo() == null ? "_GLOBAL_" : "_GEO_") + covered.getFirst().profile();
        var row = metrics.row(SOURCE_NAME, label);
        metrics.setObservationRow(SOURCE_NAME, row);
        if (shared) row.increment(PLANNED_REQUESTS);
        else request.planned(covered, row);
        row.add(DEDUPLICATED_REQUESTS, covered.size() - 1);
        int count = Math.min(50, covered.stream().mapToInt(this::limit).max().orElseThrow());
        return fetch(requestUri(filter, count), count, row, () -> {
            if (shared) request.sharedFeedAttempted(row);
            else request.attemptedVariants(covered, slots::get, row);
        });
    }

    @Override
    public List<JobOfferRecord> fetchOffers(SearchContext context, ProviderRunMetrics metrics) {
        if (!supports(context)) return List.of();
        return fetch(requestUri(configured(), limit(context)), limit(context), metrics.row(SOURCE_NAME, null), () -> {});
    }

    private List<JobOfferRecord> fetch(URI uri, int count, ProviderRunMetrics.Row row, Runnable attempted) {
        long started = System.nanoTime();
        try {
            if (!callExecutor.tryReservePoll(SOURCE_NAME, row, Duration.ofHours(1))) {
                row.increment(COOLDOWN_SKIPS);
                return List.of();
            }
            var page = callExecutor.execute(SOURCE_NAME, row, false, () -> {
                attempted.run();
                return ProviderJson.jobs(restClient.get().uri(uri), JobicyJobDto.class, "jobCount");
            });
            row.increment(PAGES_FETCHED);
            if (page.items().isEmpty()) row.increment(EMPTY_RESPONSES);
            var offers = JobProvider.collectOffers(page.items(), mapper::toDomain, count, row);
            for (var offer : offers) {
                var roles = MatchingVocabulary.roles(offer.title());
                if (roles.isEmpty()) row.covered("ROLE_UNKNOWN");
                roles.forEach(role -> row.covered("ROLE_" + role.name()));
                row.covered(locationLabel(offer.location()));
            }
            return offers;
        } catch (Exception e) {
            return List.of();
        } finally {
            row.addElapsed(started);
        }
    }

    private static String locationLabel(String location) {
        if (location == null || location.isBlank()) return "GEO_UNKNOWN";
        return switch (location.strip().toLowerCase(java.util.Locale.ROOT)) {
            case "poland", "polska", "pl" -> "GEO_PL";
            case "europe" -> "GEO_EUROPE";
            case "worldwide", "anywhere" -> "GEO_WORLDWIDE";
            default -> "GEO_OTHER";
        };
    }
}
