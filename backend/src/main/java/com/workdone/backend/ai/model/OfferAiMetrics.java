package com.workdone.backend.ai.model;

import com.workdone.backend.ai.storage.AiAnalysisCacheStore.State;

import java.time.Instant;
import java.util.EnumMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.LongAdder;

final class OfferAiMetrics {
    private final EnumMap<State, LongAdder> lookups = new EnumMap<>(State.class);
    final LongAdder cacheErrors = new LongAdder();
    final LongAdder rejected = new LongAdder();
    final LongAdder truncated = new LongAdder();
    final LongAdder saved = new LongAdder();

    private final Instant startedAt;

    OfferAiMetrics(Instant startedAt) {
        this.startedAt = startedAt;
        for (State state : State.values()) lookups.put(state, new LongAdder());
    }

    record CacheCounters(Instant startedAt, Map<String, Long> counts, long avoidedHttp, long truncated,
                    long saved, long hitRateDenominator, Double hitRate) {}

    CacheCounters snapshot() {
        var counts = new TreeMap<String, Long>();
        for (State state : State.values()) counts.put(state.name(), count(state));
        counts.put("CACHE_ERROR", cacheErrors.sum());
        counts.put("INPUT_REJECTED", rejected.sum());
        long hits = counts.get("CACHE_HIT");
        long observations = hits + counts.get("CACHE_MISS") + counts.get("CACHE_EXPIRED");
        return new CacheCounters(startedAt, counts, hits, truncated.sum(), saved.sum(), observations,
                observations == 0 ? null : (double) hits / observations);
    }

    void record(State state) {
        lookups.get(state).increment();
    }

    long count(State state) {
        return lookups.get(state).sum();
    }

    long avoidedHttp() {
        return count(State.CACHE_HIT);
    }
}
