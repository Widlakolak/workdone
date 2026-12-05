package com.workdone.backend.joboffer.ingestion.freelancehunt;

import com.fasterxml.jackson.databind.JsonNode;
import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.util.ProviderCallExecutor;
import com.workdone.backend.common.util.ProviderCallExecutor.RequestFailure;
import com.workdone.backend.common.util.ProviderRunMetrics;
import com.workdone.backend.common.util.ProviderRunMetrics.Row;
import com.workdone.backend.joboffer.ingestion.JobProvider;
import com.workdone.backend.joboffer.ingestion.ProviderJson;
import com.workdone.backend.joboffer.ingestion.SearchContext;
import com.workdone.backend.joboffer.ingestion.SearchPlanner;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static com.workdone.backend.common.util.ProviderErrorType.*;
import static com.workdone.backend.common.util.ProviderRunMetrics.Counter.*;

@Component
@EnableConfigurationProperties(FreelancehuntProperties.class)
@ConditionalOnProperty(prefix = "workdone.providers.freelancehunt", name = "enabled", havingValue = "true")
public class FreelancehuntProvider implements JobProvider {
    public static final String SOURCE = "FREELANCEHUNT";
    private static final URI API = URI.create("https://api.freelancehunt.com/v2");
    private static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final int MAX_RESULTS = 30;
    private static final int MAX_PAGES = 3;

    private final RestClient client;
    private final FreelancehuntProperties properties;
    private final ProviderCallExecutor executor;
    private final Clock clock;
    private final URI base;

    @Autowired
    public FreelancehuntProvider(@Qualifier("jobProviderRestClientBuilder") RestClient.Builder builder,
                                 FreelancehuntProperties properties, ProviderCallExecutor executor, Clock clock) {
        this(builder, properties, executor, clock, API);
    }

    FreelancehuntProvider(RestClient.Builder builder, FreelancehuntProperties properties,
                         ProviderCallExecutor executor, Clock clock, URI base) {
        if (!API.equals(base) && !("http".equals(base.getScheme()) && "127.0.0.1".equals(base.getHost())
                && base.getPort() > 0 && base.getPort() <= 65535 && "/v2".equals(base.getRawPath())
                && base.getRawUserInfo() == null && base.getRawQuery() == null && base.getRawFragment() == null)) {
            throw new IllegalArgumentException("Invalid Freelancehunt test origin");
        }
        this.client = builder.clone().build();
        this.properties = properties;
        this.executor = executor;
        this.clock = clock;
        this.base = base;
    }

    @Override public String sourceName() { return SOURCE; }

    @Override public Scope scope() { return Scope.GLOBAL; }

    @Override
    public boolean supports(SearchContext context) {
        return context.target() != SearchContext.Target.EMPLOYMENT && context.resultLimit(MAX_RESULTS, MAX_RESULTS) > 0;
    }

    @Override
    public List<JobOfferRecord> fetchPlanned(SearchPlanner.Request request, ProviderRunMetrics metrics) {
        var structured = request.criteria().stream().filter(c -> c.target() != SearchContext.Target.LEGACY).findFirst();
        return fetchOffers(structured.orElseGet(request::query), metrics);
    }

    @Override
    public List<JobOfferRecord> fetchOffers(SearchContext context, ProviderRunMetrics metrics) {
        if (!supports(context)) return List.of();
        var row = metrics.row(SOURCE, null);
        long started = System.nanoTime();
        try {
            if (!"true".equalsIgnoreCase(properties.accessConfirmed())) {
                executor.recordError(SOURCE, row, ACCESS_UNCONFIRMED);
                return List.of();
            }
            String token = properties.token();
            if (token == null || !token.matches("[A-Za-z0-9._~+/=-]{1,4096}")) {
                executor.recordError(SOURCE, row, MISSING_AUTHORIZATION);
                return List.of();
            }
            var settings = settings();
            if (context.target() == SearchContext.Target.LEGACY && settings.skills().isEmpty())
                throw new IllegalArgumentException("A legacy project feed requires configured skills");
            executor.reservePoll(SOURCE, row, settings.interval());
            return projects(row, settings, token, context.resultLimit(MAX_RESULTS, settings.results()));
        } catch (IllegalArgumentException error) {
            executor.recordError(SOURCE, row, INVALID_CONFIGURATION);
            return List.of();
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            return List.of();
        } catch (RequestFailure error) {
            return List.of();
        } finally {
            row.addElapsed(started);
        }
    }

    private List<JobOfferRecord> projects(Row row, Settings settings, String token, int limit) {
        var results = new ArrayList<JobOfferRecord>();
        var seen = new HashSet<String>();
        var accepted = new HashSet<ProjectKey>();
        Instant now = clock.instant();
        for (int page = 1; page <= settings.pages() && results.size() < limit; page++) {
            Page response;
            try {
                var uri = uri(page, settings.skills());
                response = executor.execute(SOURCE, row, false, () -> ProviderJson.read(client.get().uri(uri)
                        .headers(headers -> headers.setBearerAuth(token)).header(HttpHeaders.ACCEPT_LANGUAGE, "en"),
                        MAX_BYTES, FreelancehuntProvider::page));
            } catch (RequestFailure error) {
                executor.deferPollUntilRetryAfter(SOURCE, row, error.retryAfter());
                break;
            } catch (Exception error) {
                break;
            }

            row.increment(PAGES_FETCHED);
            row.add(RECEIVED_OFFERS, response.items().size());
            boolean throttled = executor.deferPollUntilRetryAfter(SOURCE, row, response.retryAfter());
            throttled |= executor.deferPollUntilRetryAfter(SOURCE, row, response.resetAfter());
            if (response.items().isEmpty()) {
                row.increment(EMPTY_RESPONSES);
                break;
            }
            int seenBefore = seen.size();
            int processed = 0;
            for (var resource : response.items()) {
                if (results.size() >= limit || Thread.currentThread().isInterrupted()) break;
                processed++;
                String id = FreelancehuntProject.identifier(resource.path("id"));
                if (id != null) seen.add(id);
                var personal = FreelancehuntProject.flag(resource.path("attributes").path("is_personal"));
                if (Boolean.TRUE.equals(personal)) {
                    row.increment(ACCESS_RESTRICTED);
                    row.increment(OFFERS_OMITTED);
                    continue;
                }
                var offer = FreelancehuntProject.map(resource, id, now);
                if (offer == null) {
                    row.increment(INVALID_OFFERS);
                    continue;
                }
                if (!accepted.add(new ProjectKey(id, offer.sourceUrl()))) {
                    row.increment(OFFERS_OMITTED);
                    continue;
                }
                var project = offer.opportunity().project();
                if (!Boolean.FALSE.equals(project.plusOnly()) || project.personal() == null) row.increment(ACCESS_RESTRICTED);
                results.add(offer);
                row.increment(RETURNED_OFFERS);
            }
            row.add(OFFERS_OMITTED, response.items().size() - processed);
            if (throttled || seen.size() == seenBefore || !response.hasNext()) break;
        }
        return List.copyOf(results);
    }

    private URI uri(int page, List<Integer> skills) {
        var uri = UriComponentsBuilder.fromUri(base).pathSegment("projects").queryParam("page[number]", page);
        if (!skills.isEmpty()) uri.queryParam("filter[skill_id]",
                skills.stream().map(Object::toString).collect(Collectors.joining(",")));
        return uri.build().encode().toUri();
    }

    private static Page page(JsonNode root, HttpHeaders headers) {
        var data = root.path("data");
        if (!data.isArray()) throw new RequestFailure(INVALID_RESPONSE);
        var next = root.path("links").path("next");
        String reset = "0".equals(headers.getFirst("RateLimit-Remaining")) ? headers.getFirst("RateLimit-Reset") : null;
        return new Page(data, next.isTextual() && !next.textValue().isBlank(), headers.getFirst(HttpHeaders.RETRY_AFTER), reset);
    }

    private Settings settings() {
        var ids = new TreeSet<Integer>();
        String raw = properties.skillIds();
        if (raw != null && !raw.isBlank()) {
            if (raw.length() > 512) throw new IllegalArgumentException("Invalid skill filter");
            for (String id : raw.split(",", -1)) ids.add(number(id.strip(), 1, Integer.MAX_VALUE));
            if (ids.size() > 20) throw new IllegalArgumentException("Too many skills");
        }
        return new Settings(List.copyOf(ids), number(properties.maxPages(), 1, MAX_PAGES),
                number(properties.maxResults(), 1, MAX_RESULTS),
                Duration.ofMinutes(number(properties.pollIntervalMinutes(), 60, Integer.MAX_VALUE)));
    }

    private static int number(String value, int minimum, int maximum) {
        if (value == null || !value.matches("[0-9]{1,10}")) throw new IllegalArgumentException("Invalid provider limit");
        long count = Long.parseLong(value);
        if (count < minimum || count > maximum) throw new IllegalArgumentException("Invalid provider limit");
        return (int) count;
    }

    private record ProjectKey(String id, String url) {}
    private record Settings(List<Integer> skills, int pages, int results, Duration interval) {}
    private record Page(JsonNode items, boolean hasNext, String retryAfter, String resetAfter) {}
}
