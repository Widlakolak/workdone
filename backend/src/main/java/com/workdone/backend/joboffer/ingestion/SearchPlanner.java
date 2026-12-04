package com.workdone.backend.joboffer.ingestion;

import com.workdone.backend.common.util.ProviderRunMetrics;
import com.workdone.backend.configuration.SearchProfile;
import com.workdone.backend.configuration.SettingsSnapshot;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;

import static com.workdone.backend.common.util.ProviderRunMetrics.Counter.*;

public final class SearchPlanner {
    private static final int MAX_REQUESTS_PER_PROVIDER = 4;
    private static final int MAX_CRITERIA = 64;

    private SearchPlanner() {}

    public record Request(JobProvider provider, List<SearchContext> criteria) {
        public SearchContext query() {
            return criteria.stream().max(Comparator.comparingInt(context -> context.resultLimit(100, 100))).orElseThrow();
        }
    }

    public record Market(String location, boolean remoteOnly) {}

    /** Converts explicitly selected revisions and markets without reading candidate information. */
    public static List<SearchContext> structured(SettingsSnapshot global, List<SearchProfile.Revision> selected,
                                                  List<Market> markets) {
        return selected.stream().sorted(Comparator.comparing(SearchProfile.Revision::key))
                .flatMap(profile -> {
                    var effective = profile.effective(global);
                    if (!effective.enabled() || effective.criteria().keywords() == null
                            || effective.criteria().keywords().isEmpty()) return java.util.stream.Stream.empty();
                    var target = target(profile.key(), effective);
                    if (target == null) return java.util.stream.Stream.empty();
                    return markets.stream().map(market -> new SearchContext(effective.criteria().keywords(),
                            market.location(), market.remoteOnly(), 100, null, target));
                }).distinct().limit(MAX_CRITERIA).toList();
    }

    private static SearchContext.Target target(SearchProfile.Key key, SearchProfile.Settings profile) {
        var operations = profile.preferences().operations();
        Boolean employment = operations == null ? null : operations.employment();
        Boolean freelance = operations == null ? null : operations.freelance();
        boolean projectProfile = key == SearchProfile.Key.FREELANCE_DEVELOPER;
        boolean jobs = employment == null ? !projectProfile : employment;
        boolean projects = freelance == null ? projectProfile : freelance;
        if (jobs && projects) return SearchContext.Target.BOTH;
        if (projects) return SearchContext.Target.FREELANCE;
        return jobs ? SearchContext.Target.EMPLOYMENT : null;
    }

    public static List<Request> plan(List<JobProvider> providers, List<SearchContext> criteria, ProviderRunMetrics metrics) {
        var requests = new ArrayList<Request>();
        for (JobProvider provider : providers.stream().sorted(Comparator.comparing(JobProvider::sourceName)).toList()) {
            var grouped = new LinkedHashMap<String, List<SearchContext>>();
            boolean ownQueries = provider.plansOwnQueries();
            for (SearchContext context : criteria.stream().limit(MAX_CRITERIA).toList()) {
                String key;
                try {
                    if (!provider.supports(context)) continue;
                    key = ownQueries ? provider.sourceName() : provider.requestKey(context);
                } catch (IllegalArgumentException e) {
                    metrics.row(provider.sourceName(), null).error(com.workdone.backend.common.util.ProviderErrorType.INVALID_CONFIGURATION);
                    break;
                }
                var row = metrics.row(provider.sourceName(), null);
                var existing = grouped.get(key);
                if (existing != null) {
                    existing.add(context);
                    if (!ownQueries) row.increment(DEDUPLICATED_REQUESTS);
                } else if (grouped.size() >= MAX_REQUESTS_PER_PROVIDER) {
                    row.increment(REQUESTS_OMITTED);
                } else {
                    grouped.put(key, new ArrayList<>(List.of(context)));
                    if (!ownQueries) row.increment(PLANNED_REQUESTS);
                }
            }
            grouped.values().forEach(group -> requests.add(new Request(provider, List.copyOf(group))));
        }
        return List.copyOf(requests);
    }
}
