package com.workdone.backend.joboffer.ingestion.jooble;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.util.ProviderCallExecutor;
import com.workdone.backend.common.util.ProviderRunMetrics;
import com.workdone.backend.joboffer.ingestion.JobProvider;
import com.workdone.backend.joboffer.ingestion.ProviderJson;
import com.workdone.backend.joboffer.ingestion.SearchContext;
import jakarta.annotation.PostConstruct;
import java.util.List;
import java.util.ArrayList;
import java.util.HashSet;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import static com.workdone.backend.common.util.ProviderErrorType.INVALID_CONFIGURATION;
import static com.workdone.backend.common.util.ProviderRunMetrics.Counter.*;

@Component
@EnableConfigurationProperties(JoobleProperties.class)
@ConditionalOnProperty(prefix = "workdone.providers.jooble", name = "enabled", havingValue = "true")
public class JoobleJobProvider implements JobProvider {

    private static final String SOURCE_NAME = "JOOBLE";
    private static final int PAGE_SIZE = 50;
    private static final int MAX_PAGES = 3;
    private static final int MAX_REQUESTS = 6;
    private static final int MAX_RUN_RESULTS = 200;

    private final RestClient restClient;
    private final JoobleProperties properties;
    private final JoobleMapper mapper;
    private final ProviderCallExecutor callExecutor;

    public JoobleJobProvider(@Qualifier("jobProviderRestClientBuilder") RestClient.Builder restClientBuilder,
                             JoobleProperties properties,
                             JoobleMapper mapper,
                             ProviderCallExecutor callExecutor) {
        this.restClient = restClientBuilder.clone()
                .build();
        this.properties = properties;
        this.mapper = mapper;
        this.callExecutor = callExecutor;
    }

    @PostConstruct
    void validateConfiguration() {
        if (!properties.enabled()) {
            return;
        }
        if (properties.resolvedUrl() == null) {
            throw new IllegalStateException("Jooble provider is enabled, but URL is missing. Configure workdone.providers.jooble.url or workdone.providers.jooble.base-url");
        }
        if (properties.apiKey() == null || properties.apiKey().isBlank()) {
            throw new IllegalStateException("Jooble provider is enabled, but API key is missing. Configure workdone.providers.jooble.api-key");
        }
    }

    @Override
    public String sourceName() {
        return SOURCE_NAME;
    }

    @Override
    public boolean supports(SearchContext context) {
        return !context.keywords().isEmpty() && context.resultLimit(100, 100) > 0;
    }

    private JoobleRequest query(SearchContext context, int page) {
        String location = context.location();
        if (context.isGlobalRemote() || location == null || "remote".equalsIgnoreCase(location)
                || "anywhere".equalsIgnoreCase(location)) location = "";
        // Jooble documents comma-separated phrases without promising Boolean operators.
        String keywords = context.target() == SearchContext.Target.LEGACY ? context.getQueryString()
                : String.join(", ", context.keywords());
        return new JoobleRequest(keywords, location, page,
                Math.min(PAGE_SIZE, context.resultLimit(100, 100)));
    }

    @Override
    public String requestKey(SearchContext context) {
        return query(context, 1).toString();
    }

    @Override
    public List<JobOfferRecord> fetchOffers(SearchContext context, ProviderRunMetrics metrics) {
        if (!supports(context)) return List.of();
        var row = metrics.row(SOURCE_NAME, null);
        long started = System.nanoTime();
        var offers = new ArrayList<JobOfferRecord>();
        try {
            String apiKey = properties.apiKey();
            String base = properties.resolvedUrl();
            if (base == null || apiKey == null || !apiKey.matches("[A-Za-z0-9_-]{1,256}")) {
                callExecutor.recordError(SOURCE_NAME, row, INVALID_CONFIGURATION);
                return List.of();
            }
            var uri = UriComponentsBuilder.fromUriString(ProviderJson.httpsEndpoint(base)).pathSegment("{key}").encode().buildAndExpand(apiKey).toUri();
            int limit = Math.min(context.resultLimit(100, 100), MAX_RUN_RESULTS - (int) row.count(RETURNED_OFFERS));
            if (limit == 0 || row.count(REQUESTS) >= MAX_REQUESTS) {
                row.increment(REQUESTS_OMITTED);
                return List.of();
            }
            var seen = new HashSet<String>();
            int received = 0;
            for (int page = 1; page <= MAX_PAGES && offers.size() < limit && row.count(REQUESTS) < MAX_REQUESTS; page++) {
                var query = query(context, page);
                ProviderJson.Page<JoobleResponse.JoobleJob> response;
                try {
                    response = callExecutor.execute(SOURCE_NAME, row, false, () -> ProviderJson.jobs(
                            restClient.post().uri(uri).contentType(MediaType.APPLICATION_JSON).body(query),
                            JoobleResponse.JoobleJob.class, "totalCount"));
                } catch (Exception e) {
                    break;
                }
                row.increment(PAGES_FETCHED);
                received += response.items().size();
                var unique = new ArrayList<JoobleResponse.JoobleJob>();
                boolean newItem = false;
                for (var item : response.items()) {
                    if (item == null || item.id() == null && item.link() == null) {
                        unique.add(item);
                    } else if (seen.add(item.id() == null ? "url:" + item.link() : "id:" + item.id())) {
                        unique.add(item);
                        newItem = true;
                    }
                }
                row.add(RECEIVED_OFFERS, response.items().size() - unique.size());
                row.add(OFFERS_OMITTED, response.items().size() - unique.size());
                offers.addAll(JobProvider.collectOffers(unique, mapper::toDomain, limit - offers.size(), row));
                if (!newItem || (response.total() != null ? received >= response.total()
                        : response.items().size() < query.resultOnPage())) break;
            }
            return List.copyOf(offers);
        } finally {
            row.addElapsed(started);
        }
    }
}
