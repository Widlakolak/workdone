package com.workdone.backend.joboffer.ingestion;

import com.workdone.backend.common.util.ProviderErrorType;
import com.workdone.backend.common.util.ProviderPollStore;
import com.workdone.backend.common.util.ProviderRunMetrics;
import com.workdone.backend.configuration.Preferences.Priority;
import com.workdone.backend.configuration.SearchProfile;
import com.workdone.backend.configuration.SearchProfile.Key;
import com.workdone.backend.configuration.SettingsSnapshot;
import org.springframework.dao.DataAccessException;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.IntStream;

import static com.workdone.backend.common.util.ProviderRunMetrics.Counter.*;

public final class SearchPlanner {
    private static final int MAX_REQUESTS_PER_PROVIDER = 4;
    private static final int MAX_CRITERIA = 64;

    private SearchPlanner() {}

    public record Request(JobProvider provider, List<SearchContext> criteria, Rotation rotation) {
        public Request(JobProvider provider, List<SearchContext> criteria) {
            this(provider, criteria, null);
        }

        public boolean rotates() {
            return rotation != null;
        }

        public boolean sharedFeedDue() {
            if (!rotates()) return false;
            var profile = rotation.history.get(Rotation.LAST_POOL);
            var shared = rotation.history.get(Rotation.SHARED);
            return profile != null && (shared == null || profile.attemptedAt().isAfter(shared.attemptedAt()));
        }

        public void sharedFeedAttempted(ProviderRunMetrics.Row row) {
            row.searchAttempted(criteria.stream().map(SearchContext::profile).distinct().toList());
            if (rotation.store == null) return;
            try {
                rotation.store.recordSearchAttempts(provider.sourceName(), Map.of(Rotation.SHARED, "GLOBAL"));
            } catch (DataAccessException failure) {
                row.error(ProviderErrorType.OTHER);
            }
        }

        public <T, K> List<T> orderQueries(List<List<T>> groups, Function<T, SearchContext> context,
                                           Function<T, K> key, int budget) {
            if (!rotates()) return groups.stream().flatMap(List::stream).toList();
            return rotation.balance(interleave(groups), context, key, budget);
        }

        public List<String> orderVariants(SearchContext context, List<String> variants) {
            if (!rotates()) return variants;
            return variants.stream().sorted(Comparator.comparing(variant -> rotation.lastAttempt(context, variant),
                    Rotation.OLDEST_FIRST)).toList();
        }

        public void planned(List<SearchContext> covered, ProviderRunMetrics.Row row) {
            row.increment(PLANNED_REQUESTS);
            if (rotates()) row.increment(Rotation.main(covered.getFirst()) ? PLANNED_SEARCHES_MAIN : PLANNED_SEARCHES_OTHER);
        }

        public void attempted(List<SearchContext> covered, String variant, ProviderRunMetrics.Row row) {
            attemptedVariants(covered, ignored -> variant, row);
        }

        public void attemptedVariants(List<SearchContext> covered, Function<SearchContext, String> variant,
                                      ProviderRunMetrics.Row row) {
            if (!rotates()) return;
            row.increment(Rotation.main(covered.getFirst()) ? ATTEMPTED_SEARCHES_MAIN : ATTEMPTED_SEARCHES_OTHER);
            row.searchAttempted(covered.stream().map(SearchContext::profile).distinct().toList());
            try {
                rotation.record(covered, variant);
            } catch (DataAccessException failure) {
                row.error(ProviderErrorType.OTHER);
            }
        }

        public SearchContext query() {
            return criteria.stream().max(Comparator.comparingInt(context -> context.resultLimit(100, 100))).orElseThrow();
        }
    }

    public record Market(String location, boolean remoteOnly) {}

    /** Converts explicitly selected revisions and markets without reading candidate information. */
    public static List<SearchContext> structured(SettingsSnapshot global, List<SearchProfile.Revision> selected,
                                                  List<Market> markets) {
        var uniqueMarkets = markets.stream().distinct().limit(MAX_CRITERIA).toList();
        return selected.stream().sorted(Comparator.comparing(SearchProfile.Revision::key))
                .flatMap(profile -> {
                    var effective = profile.effective(global);
                    if (!effective.enabled() || effective.criteria().keywords() == null
                            || effective.criteria().keywords().isEmpty()) return java.util.stream.Stream.empty();
                    var target = target(profile.key(), effective);
                    if (target == null) return java.util.stream.Stream.empty();
                    return IntStream.range(0, uniqueMarkets.size()).mapToObj(index -> {
                        var market = uniqueMarkets.get(index);
                        return new SearchContext(effective.criteria().keywords(), market.location(), market.remoteOnly(),
                                100, null, target, profile.key(), effective.priority(), index);
                    });
                }).distinct().toList();
    }

    public static SearchContext.Target target(SearchProfile.Key key, SearchProfile.Settings profile) {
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
        return plan(providers, criteria, metrics, null);
    }

    public static List<Request> plan(List<JobProvider> providers, List<SearchContext> criteria,
                                     ProviderRunMetrics metrics, ProviderPollStore pollStore) {
        var requests = new ArrayList<Request>();
        boolean structured = !criteria.isEmpty() && criteria.getFirst().profile() != null;
        for (JobProvider provider : providers.stream().sorted(Comparator.comparing(JobProvider::sourceName)).toList()) {
            var grouped = new LinkedHashMap<String, List<SearchContext>>();
            boolean ownQueries = provider.plansOwnQueries();
            boolean rotates = structured && (ownQueries || provider.scope() == JobProvider.Scope.CONTEXTUAL);
            var rotation = rotates ? rotation(provider.sourceName(), pollStore, metrics) : null;
            record Candidate(SearchContext context, String key) {}
            var candidates = new ArrayList<Candidate>();
            try {
                var input = structured ? criteria : criteria.stream().limit(MAX_CRITERIA).toList();
                var supported = input.stream().filter(provider::supports);
                var ordered = rotation == null ? supported : rotation.order(supported.toList()).stream();
                ordered.limit(MAX_CRITERIA).forEach(context -> candidates.add(new Candidate(context,
                        ownQueries ? provider.sourceName() : provider.requestKey(context))));
            } catch (IllegalArgumentException e) {
                metrics.row(provider.sourceName(), null).error(ProviderErrorType.INVALID_CONFIGURATION);
            }
            var queries = rotation == null || ownQueries ? candidates
                    : rotation.balance(candidates, Candidate::context, Candidate::key, MAX_REQUESTS_PER_PROVIDER);
            for (var candidate : queries) {
                var context = candidate.context();
                var key = candidate.key();
                var row = metrics.row(provider.sourceName(), null);
                var existing = grouped.get(key);
                if (existing != null) {
                    existing.add(context);
                    if (!ownQueries) row.increment(DEDUPLICATED_REQUESTS);
                } else if (grouped.size() >= MAX_REQUESTS_PER_PROVIDER) {
                    row.increment(REQUESTS_OMITTED);
                } else {
                    grouped.put(key, new ArrayList<>(List.of(context)));
                }
            }
            for (var group : grouped.values()) {
                var request = new Request(provider, List.copyOf(group), rotation);
                if (!ownQueries) request.planned(group, metrics.row(provider.sourceName(), null));
                requests.add(request);
            }
        }
        return List.copyOf(requests);
    }

    private static Rotation rotation(String provider, ProviderPollStore store, ProviderRunMetrics metrics) {
        try {
            return new Rotation(provider, store);
        } catch (DataAccessException failure) {
            metrics.row(provider, null).error(ProviderErrorType.OTHER);
            return new Rotation(provider, null);
        }
    }

    /** Least recently attempted profile first, then priority, with one context per profile in each pass. */
    static final class Rotation {
        private static final Comparator<Instant> OLDEST_FIRST = Comparator.nullsFirst(Comparator.naturalOrder());
        private static final String LAST_POOL = "@lastPool";
        private static final String SHARED = "@sharedFeed";
        private final String provider;
        private final ProviderPollStore store;
        private final Map<String, ProviderPollStore.SearchAttempt> history;

        private Rotation(String provider, ProviderPollStore store) {
            this.provider = provider;
            this.store = store;
            this.history = store == null ? Map.of() : store.searchAttempts(provider);
        }

        private List<SearchContext> order(List<SearchContext> criteria) {
            var groups = new LinkedHashMap<Key, List<SearchContext>>();
            for (var context : criteria) {
                groups.computeIfAbsent(context.profile(), ignored -> new ArrayList<>()).add(context);
            }
            var ordered = groups.values().stream().sorted(Comparator
                    .comparing((List<SearchContext> contexts) -> lastProfileAttempt(contexts.getFirst().profile()), OLDEST_FIRST)
                    .thenComparing(contexts -> contexts.getFirst().priority())
                    .thenComparing(contexts -> contexts.getFirst().profile()))
                    .map(contexts -> contexts.stream().sorted(Comparator.comparing(this::lastContextAttempt, OLDEST_FIRST)).toList())
                    .toList();
            var contexts = interleave(ordered);
            var main = contexts.stream().filter(Rotation::main).toList();
            var others = contexts.stream().filter(context -> !main(context)).toList();
            return interleave(mainFirst() ? List.of(main, others) : List.of(others, main));
        }

        private static boolean main(SearchContext context) {
            return context.priority() == Priority.MAIN;
        }

        private boolean mainFirst() {
            var last = history.get(LAST_POOL);
            return last == null || !"MAIN".equals(last.signature());
        }

        // The first context for a key owns the attempt. All aliases still receive coverage.
        private <T, K> List<T> balance(List<T> ordered, Function<T, SearchContext> context,
                                       Function<T, K> key, int budget) {
            var main = new LinkedHashMap<K, List<T>>();
            var others = new LinkedHashMap<K, List<T>>();
            for (var item : ordered) {
                var pool = main(context.apply(item)) ? main : others;
                pool.computeIfAbsent(key.apply(item), ignored -> new ArrayList<>()).add(item);
            }
            var result = new ArrayList<T>(ordered.size());
            boolean nextMain = mainFirst();
            int remaining = budget;
            while (!main.isEmpty() || !others.isEmpty()) {
                boolean takeMain = others.isEmpty() || nextMain && !main.isEmpty();
                var pool = takeMain ? main : others;
                var other = takeMain ? others : main;
                var selected = pool.firstEntry().getKey();
                // Reserve shared keys if the other pool needs all of them for its share.
                if (other.containsKey(selected) && other.size() <= remaining / 2) {
                    selected = pool.keySet().stream().filter(k -> !other.containsKey(k)).findFirst().orElse(selected);
                }
                result.addAll(pool.remove(selected));
                var aliases = other.remove(selected);
                if (aliases != null) result.addAll(aliases);
                nextMain = !takeMain;
                remaining--;
            }
            return result;
        }

        private Instant lastProfileAttempt(Key profile) {
            return latest(profile.name() + "/", null);
        }

        private Instant lastContextAttempt(SearchContext context) {
            return latest(slot(context), signature(context));
        }

        private Instant latest(String prefix, String signature) {
            return history.entrySet().stream().filter(entry -> entry.getKey().startsWith(prefix))
                    .map(Map.Entry::getValue).filter(value -> signature == null || signature.equals(value.signature()))
                    .map(ProviderPollStore.SearchAttempt::attemptedAt).max(Comparator.naturalOrder()).orElse(null);
        }

        private Instant lastAttempt(SearchContext context, String variant) {
            var past = history.get(slot(context) + variant);
            return past != null && past.signature().equals(signature(context)) ? past.attemptedAt() : null;
        }

        private void record(List<SearchContext> covered, Function<SearchContext, String> variant) {
            if (store == null) return;
            var attempted = new LinkedHashMap<String, String>();
            for (var context : covered) attempted.put(slot(context) + variant.apply(context), signature(context));
            attempted.put(LAST_POOL, main(covered.getFirst()) ? "MAIN" : "OTHER");
            store.recordSearchAttempts(provider, attempted);
        }

        private static String slot(SearchContext context) {
            return context.profile().name() + "/" + context.marketSlot() + "/";
        }

        private static String signature(SearchContext context) {
            var value = new StringBuilder().append(context.remoteOnly()).append('/').append(context.target());
            append(value, context.location());
            for (var term : context.keywords()) append(value, term);
            return UUID.nameUUIDFromBytes(value.toString().getBytes(StandardCharsets.UTF_8)).toString();
        }

        private static void append(StringBuilder value, String part) {
            if (part == null) value.append("/-1:");
            else value.append('/').append(part.length()).append(':').append(part);
        }
    }

    public static <T> List<T> interleave(List<List<T>> groups) {
        var ordered = new ArrayList<T>();
        int depth = groups.stream().mapToInt(List::size).max().orElse(0);
        for (int index = 0; index < depth; index++) {
            for (var group : groups) {
                if (index < group.size()) ordered.add(group.get(index));
            }
        }
        return ordered;
    }
}
