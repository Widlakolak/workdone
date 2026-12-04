package com.workdone.backend.joboffer.ingestion.jobicy;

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

    private URI requestUri(SearchContext context) {
        var uri = UriComponentsBuilder.fromUriString(ProviderJson.httpsEndpoint(properties.baseUrl())).queryParam("count", limit(context));
        if (properties.geo() != null) uri.queryParam("geo", properties.geo());
        if (properties.industry() != null) uri.queryParam("industry", properties.industry());
        if (properties.tag() != null) uri.queryParam("tag", "{tag}");
        return properties.tag() == null ? uri.build().encode().toUri() : uri.encode().buildAndExpand(properties.tag()).toUri();
    }

    @Override
    public String requestKey(SearchContext context) { return requestUri(context).toASCIIString(); }

    @Override
    public List<JobOfferRecord> fetchOffers(SearchContext context, ProviderRunMetrics metrics) {
        if (!supports(context)) return List.of();
        var row = metrics.row(SOURCE_NAME, null);
        long started = System.nanoTime();
        try {
            var page = callExecutor.executePolled(SOURCE_NAME, row, Duration.ofHours(1),
                    () -> ProviderJson.jobs(restClient.get().uri(requestUri(context)), JobicyJobDto.class, "jobCount"));
            row.increment(ProviderRunMetrics.Counter.PAGES_FETCHED);
            return JobProvider.collectOffers(page.items(), mapper::toDomain, limit(context), row);
        } catch (Exception e) {
            return List.of();
        } finally {
            row.addElapsed(started);
        }
    }
}
