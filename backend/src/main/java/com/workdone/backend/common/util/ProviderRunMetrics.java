package com.workdone.backend.common.util;

import com.workdone.backend.joboffer.analysis.MatchingBand;
import com.workdone.backend.configuration.SearchProfile;

import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

public final class ProviderRunMetrics {

    public enum Counter {
        PLANNED_SEARCHES_MAIN, PLANNED_SEARCHES_OTHER, ATTEMPTED_SEARCHES_MAIN, ATTEMPTED_SEARCHES_OTHER,
        PLANNED_REQUESTS, DEDUPLICATED_REQUESTS, REQUESTS_OMITTED, COOLDOWN_SKIPS, PAGES_FETCHED, OFFERS_OMITTED,
        ATTEMPTED_SEARCHES, REQUESTS, SUCCESSFUL_REQUESTS, FAILED_REQUESTS, EMPTY_RESPONSES, RECEIVED_OFFERS, RETURNED_OFFERS,
        LOCATION_FILTERED, KEYWORD_FILTERED, INVALID_OFFERS, ACCESS_RESTRICTED, DUPLICATES, MUST_HAVE_FILTERED,
        PROCESSED, WRITE_FAILURES, CREATED, CHANGED, RUNS_WITHOUT_NEW_OFFERS, RESUMED, IDENTITY_CONFLICTS, INVALID_OBSERVATIONS,
        CONFIGURED_BOARDS, ENABLED_BOARDS, DISABLED_BOARDS, UNCONFIRMED_BOARDS, INVALID_BOARDS, DUE_BOARDS,
        SELECTED_BOARDS, COOLDOWN_BOARDS, OMITTED_BOARDS, COMPLETE_SNAPSHOTS, INCOMPLETE_SNAPSHOTS, UNLISTED_OFFERS
    }

    private final Map<String, Map<String, Row>> providers = new LinkedHashMap<>();
    private final Map<String, Row> observationRows = new LinkedHashMap<>();

    public void setObservationRow(String provider, Row row) {
        observationRows.put(provider, row);
    }

    public Row observationRow(String provider, String source) {
        if (source == null && observationRows.containsKey(provider)) return observationRows.get(provider);
        return row(provider, source);
    }

    public Row row(String provider, String source) {
        return providers.computeIfAbsent(provider, ignored -> new LinkedHashMap<>())
                .computeIfAbsent(source, ignored -> new Row());
    }

    public Map<String, ProviderSummary> snapshot() {
        var summary = new LinkedHashMap<String, ProviderSummary>();
        providers.forEach((provider, rows) -> {
            var total = new Row();
            var sources = new LinkedHashMap<String, Summary>();
            rows.forEach((source, row) -> {
                total.merge(row);
                if (source != null) sources.put(source, row.snapshot());
            });
            if (total.count(Counter.SUCCESSFUL_REQUESTS) > 0 && total.errors.isEmpty()
                    && total.count(Counter.INVALID_OFFERS) == 0 && total.count(Counter.WRITE_FAILURES) == 0
                    && total.count(Counter.CREATED) == 0
                    && total.count(Counter.RETURNED_OFFERS) == total.count(Counter.CHANGED) + total.count(Counter.DUPLICATES)
                    && (total.count(Counter.RETURNED_OFFERS) > 0 || total.count(Counter.EMPTY_RESPONSES) > 0)) {
                total.increment(Counter.RUNS_WITHOUT_NEW_OFFERS);
            }
            summary.put(provider, new ProviderSummary(total.snapshot(), Map.copyOf(sources)));
        });
        return Map.copyOf(summary);
    }

    public record ProviderSummary(Summary total, Map<String, Summary> sources) {}

    public record Summary(Map<Counter, Long> counts, Map<ProviderErrorType, Long> errors, long executionMillis,
                          Map<MatchingBand, Long> storedBands, Map<SearchProfile.Key, Long> attemptedProfiles,
                          Map<String, Long> coverage) {}

    public static final class Row {
        private final EnumMap<Counter, Long> counts = new EnumMap<>(Counter.class);
        private final EnumMap<ProviderErrorType, Long> errors = new EnumMap<>(ProviderErrorType.class);
        private final EnumMap<MatchingBand, Long> storedBands = new EnumMap<>(MatchingBand.class);
        private final EnumMap<SearchProfile.Key, Long> attemptedProfiles = new EnumMap<>(SearchProfile.Key.class);
        private long executionNanos;
        private final Map<String, Long> coverage = new LinkedHashMap<>();

        public void covered(String bucket) {
            coverage.merge(bucket, 1L, Long::sum);
        }

        public void searchAttempted(List<SearchProfile.Key> covered) {
            increment(Counter.ATTEMPTED_SEARCHES);
            covered.forEach(profile -> attemptedProfiles.merge(profile, 1L, Long::sum));
        }

        public long count(Counter counter) { return counts.getOrDefault(counter, 0L); }

        public void add(Counter counter, long amount) {
            counts.merge(counter, amount, Long::sum);
        }

        public void increment(Counter counter) {
            add(counter, 1);
        }

        public void error(ProviderErrorType type) {
            errors.merge(type, 1L, Long::sum);
        }

        public void matched(MatchingBand band) {
            storedBands.merge(band, 1L, Long::sum);
        }

        public void addElapsed(long startedNanos) {
            executionNanos += System.nanoTime() - startedNanos;
        }

        private void merge(Row other) {
            other.counts.forEach(this::add);
            other.errors.forEach((type, count) -> errors.merge(type, count, Long::sum));
            other.storedBands.forEach((band, count) -> storedBands.merge(band, count, Long::sum));
            other.attemptedProfiles.forEach((profile, count) -> attemptedProfiles.merge(profile, count, Long::sum));
            other.coverage.forEach((bucket, count) -> coverage.merge(bucket, count, Long::sum));
            executionNanos += other.executionNanos;
        }

        private Summary snapshot() {
            var values = new EnumMap<Counter, Long>(Counter.class);
            for (Counter counter : Counter.values()) values.put(counter, counts.getOrDefault(counter, 0L));
            return new Summary(Map.copyOf(values), Map.copyOf(errors),
                    TimeUnit.NANOSECONDS.toMillis(executionNanos), Map.copyOf(storedBands), Map.copyOf(attemptedProfiles),
                    Map.copyOf(coverage));
        }
    }
}
