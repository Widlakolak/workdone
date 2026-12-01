package com.workdone.backend.joboffer.ingestion.jobicy;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.util.ProviderCallExecutor.RequestFailure;
import com.workdone.backend.common.util.ProviderCallExecutor;
import com.workdone.backend.common.util.ProviderRunMetrics;
import com.workdone.backend.joboffer.analysis.LocationGuard;
import com.workdone.backend.joboffer.ingestion.JobProvider;
import com.workdone.backend.joboffer.ingestion.SearchContext;
import java.util.List;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import static com.workdone.backend.common.util.ProviderErrorType.INVALID_RESPONSE;

@Component
@EnableConfigurationProperties(JobicyProperties.class)
@ConditionalOnProperty(prefix = "workdone.providers.jobicy", name = "enabled", havingValue = "true")
public class JobicyJobProvider implements JobProvider {

    private static final String SOURCE_NAME = "JOBICY";

    private final RestClient restClient;
    private final JobicyMapper mapper;
    private final LocationGuard locationGuard;
    private final ProviderCallExecutor callExecutor;

    public JobicyJobProvider(@Qualifier("jobProviderRestClientBuilder") RestClient.Builder restClientBuilder,
                             JobicyProperties properties,
                             JobicyMapper mapper,
                             LocationGuard locationGuard,
                             ProviderCallExecutor callExecutor) {
        this.restClient = restClientBuilder.clone()
                .baseUrl(properties.baseUrl())
                .build();
        this.mapper = mapper;
        this.locationGuard = locationGuard;
        this.callExecutor = callExecutor;
    }

    @Override
    public String sourceName() {
        return SOURCE_NAME;
    }

    @Override
    public String requestKey(SearchContext context) {
        return SOURCE_NAME + "|" + context.keywords();
    }

    @Override
    public List<JobOfferRecord> fetchOffers(SearchContext context, ProviderRunMetrics metrics) {
        var row = metrics.row(SOURCE_NAME, null);
        long started = System.nanoTime();
        try {
            JobicyResponse response;
            try {
                response = callExecutor.execute(SOURCE_NAME, row, true, () -> {
                    var body = restClient.get()
                            .uri(builder -> builder.queryParam("count", 50).queryParam("geo", "europe").build())
                            .retrieve().body(JobicyResponse.class);
                    if (body == null || body.getJobs() == null) throw new RequestFailure(INVALID_RESPONSE);
                    return body;
                });
            } catch (Exception e) {
                return List.of();
            }
            return JobProvider.collectOffers(response.getJobs(), mapper::toDomain, offer -> matchesKeywords(offer, context.keywords()),
                    locationGuard::isAccepted, row);
        } finally {
            row.addElapsed(started);
        }
    }

    private boolean matchesKeywords(JobOfferRecord offer, List<String> keywords) {
        if (keywords == null || keywords.isEmpty()) return true;
        String content = (offer.title() + " " + offer.rawDescription()).toLowerCase();
        return keywords.stream().anyMatch(k -> content.contains(k.toLowerCase()));
    }
}
