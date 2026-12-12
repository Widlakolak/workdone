package com.workdone.backend.ai.model;

import com.workdone.backend.ai.storage.AiAnalysisCacheStore.State;

import java.util.EnumMap;
import java.util.concurrent.atomic.LongAdder;

final class OfferAiMetrics {
    private final EnumMap<State, LongAdder> lookups = new EnumMap<>(State.class);
    final LongAdder cacheErrors = new LongAdder();
    final LongAdder rejected = new LongAdder();
    final LongAdder truncated = new LongAdder();
    final LongAdder saved = new LongAdder();

    OfferAiMetrics() {
        for (State state : State.values()) lookups.put(state, new LongAdder());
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
