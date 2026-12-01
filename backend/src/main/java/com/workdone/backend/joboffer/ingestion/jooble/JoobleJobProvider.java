package com.workdone.backend.joboffer.ingestion.jooble;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.util.ProviderCallExecutor.RequestFailure;
import com.workdone.backend.common.util.ProviderCallExecutor;
import com.workdone.backend.common.util.ProviderRunMetrics;
import com.workdone.backend.joboffer.analysis.LocationGuard;
import com.workdone.backend.joboffer.ingestion.JobProvider;
import com.workdone.backend.joboffer.ingestion.SearchContext;
import jakarta.annotation.PostConstruct;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import static com.workdone.backend.common.util.ProviderErrorType.INVALID_CONFIGURATION;
import static com.workdone.backend.common.util.ProviderErrorType.INVALID_RESPONSE;

@Component
@EnableConfigurationProperties(JoobleProperties.class)
@ConditionalOnProperty(prefix = "workdone.providers.jooble", name = "enabled", havingValue = "true")
public class JoobleJobProvider implements JobProvider {

    private static final String SOURCE_NAME = "JOOBLE";

    private final RestClient restClient;
    private final JoobleProperties properties;
    private final JoobleMapper mapper;
    private final LocationGuard locationGuard;
    private final ProviderCallExecutor callExecutor;

    public JoobleJobProvider(@Qualifier("jobProviderRestClientBuilder") RestClient.Builder restClientBuilder,
                             JoobleProperties properties,
                             JoobleMapper mapper,
                             LocationGuard locationGuard,
                             ProviderCallExecutor callExecutor) {
        String baseUrl = properties.resolvedUrl();
        this.restClient = restClientBuilder.clone()
                .baseUrl(baseUrl != null ? baseUrl : "")
                .build();
        this.properties = properties;
        this.mapper = mapper;
        this.locationGuard = locationGuard;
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
    public String requestKey(SearchContext context) {
        return SOURCE_NAME + "|" + normalizeLocation(context.location()) + "|" + context.keywords();
    }

    @Override
    public List<JobOfferRecord> fetchOffers(SearchContext context, ProviderRunMetrics metrics) {
        var row = metrics.row(SOURCE_NAME, null);
        long started = System.nanoTime();
        try {
            String apiKey = properties.apiKey();
            String base = properties.resolvedUrl();
            if (base == null || apiKey == null || apiKey.isBlank()) {
                callExecutor.recordError(SOURCE_NAME, row, INVALID_CONFIGURATION);
                return List.of();
            }
            String fullUrl = base.endsWith("/") ? base + apiKey : base + "/" + apiKey;
            JoobleResponse response;
            try {
                response = callExecutor.execute(SOURCE_NAME, row, false, () -> {
                    var body = restClient.post()
                            .uri(java.net.URI.create(fullUrl))
                            .contentType(MediaType.APPLICATION_JSON)
                            .body(Map.of("keywords", String.join(" ", context.keywords()),
                                    "location", normalizeLocation(context.location())))
                            .retrieve().body(JoobleResponse.class);
                    if (body == null || body.jobs() == null) throw new RequestFailure(INVALID_RESPONSE);
                    return body;
                });
            } catch (Exception e) {
                return List.of();
            }
            return JobProvider.collectOffers(response.jobs(), mapper::toDomain, offer -> true,
                    locationGuard::isAccepted, row);
        } finally {
            row.addElapsed(started);
        }
    }

    private String normalizeLocation(String location) {
        if (location == null || SearchContext.REMOTE_GLOBAL.equalsIgnoreCase(location)) {
            return "";
        }
        return location;
    }
}
