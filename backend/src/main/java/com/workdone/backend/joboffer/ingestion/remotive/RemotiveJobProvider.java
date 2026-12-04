package com.workdone.backend.joboffer.ingestion.remotive;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.util.ProviderCallExecutor;
import com.workdone.backend.common.util.ProviderRunMetrics;
import com.workdone.backend.joboffer.ingestion.JobProvider;
import com.workdone.backend.joboffer.ingestion.ProviderJson;
import com.workdone.backend.joboffer.ingestion.SearchContext;
import java.time.Duration;
import java.net.URI;
import java.util.List;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;


@Component
@EnableConfigurationProperties(RemotiveProperties.class)
@ConditionalOnProperty(prefix = "workdone.providers.remotive", name = "enabled", havingValue = "true")
public class RemotiveJobProvider implements JobProvider {

    private static final String SOURCE_NAME = "REMOTIVE";

    private final RestClient restClient;
    private final RemotiveMapper mapper;
    private final RemotiveProperties properties;
    private final ProviderCallExecutor callExecutor;

    public RemotiveJobProvider(@Qualifier("jobProviderRestClientBuilder") RestClient.Builder restClientBuilder,
                               RemotiveProperties properties,
                               RemotiveMapper mapper,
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

    private int limit(SearchContext context) { return context.resultLimit(properties.limit(), properties.limit()); }

    private URI requestUri(SearchContext context) {
        var uri = UriComponentsBuilder.fromUriString(ProviderJson.httpsEndpoint(properties.baseUrl())).pathSegment("remote-jobs")
                .queryParam("limit", limit(context));
        var variables = new java.util.HashMap<String, String>();
        if (properties.category() != null) {
            uri.queryParam("category", "{category}");
            variables.put("category", properties.category());
        }
        if (properties.search() != null) {
            uri.queryParam("search", "{search}");
            variables.put("search", properties.search());
        }
        return uri.encode().buildAndExpand(variables).toUri();
    }

    @Override
    public String requestKey(SearchContext context) { return requestUri(context).toASCIIString(); }

    @Override
    public List<JobOfferRecord> fetchOffers(SearchContext context, ProviderRunMetrics metrics) {
        if (!supports(context)) return List.of();
        var row = metrics.row(SOURCE_NAME, null);
        long started = System.nanoTime();
        try {
            var page = callExecutor.executePolled(SOURCE_NAME, row, Duration.ofHours(6),
                    () -> ProviderJson.jobs(restClient.get().uri(requestUri(context)), RemotiveJobDto.class, "job-count"));
            row.increment(ProviderRunMetrics.Counter.PAGES_FETCHED);
            return JobProvider.collectOffers(page.items(), mapper::toDomain, limit(context), row);
        } catch (Exception e) {
            return List.of();
        } finally {
            row.addElapsed(started);
        }
    }
}
