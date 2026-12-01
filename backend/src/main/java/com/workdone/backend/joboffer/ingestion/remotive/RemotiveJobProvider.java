package com.workdone.backend.joboffer.ingestion.remotive;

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
@EnableConfigurationProperties(RemotiveProperties.class)
@ConditionalOnProperty(prefix = "workdone.providers.remotive", name = "enabled", havingValue = "true")
public class RemotiveJobProvider implements JobProvider {

    private static final String SOURCE_NAME = "REMOTIVE";

    private final RestClient restClient;
    private final RemotiveMapper mapper;
    private final LocationGuard locationGuard;
    private final ProviderCallExecutor callExecutor;

    public RemotiveJobProvider(@Qualifier("jobProviderRestClientBuilder") RestClient.Builder restClientBuilder,
                               RemotiveProperties properties,
                               RemotiveMapper mapper,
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
        return SOURCE_NAME + "|" + context.remoteOnly();
    }

    @Override
    public List<JobOfferRecord> fetchOffers(SearchContext context, ProviderRunMetrics metrics) {
        if (!context.remoteOnly()) return List.of();
        var row = metrics.row(SOURCE_NAME, null);
        long started = System.nanoTime();
        try {
            RemotiveResponse response;
            try {
                response = callExecutor.execute(SOURCE_NAME, row, true, () -> {
                    var body = restClient.get()
                            .uri(builder -> builder.path("/remote-jobs").queryParam("category", "software-dev").build())
                            .retrieve().body(RemotiveResponse.class);
                    if (body == null || body.getJobs() == null) throw new RequestFailure(INVALID_RESPONSE);
                    return body;
                });
            } catch (Exception e) {
                return List.of();
            }
            return JobProvider.collectOffers(response.getJobs(), mapper::toDomain, offer -> true,
                    locationGuard::isAccepted, row);
        } finally {
            row.addElapsed(started);
        }
    }

}
