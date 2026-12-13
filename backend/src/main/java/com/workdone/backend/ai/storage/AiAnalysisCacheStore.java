package com.workdone.backend.ai.storage;

import java.util.Optional;
import java.util.UUID;

public interface AiAnalysisCacheStore {
    record Key(String digest, String inputHash, String endpointHash, String contract, String previousDigest,
               String legacyDigest, String provider, String account, String model) {
        @Override public String toString() { return "Key[" + digest + "]"; }
    }
    record Lease(String digest, UUID owner) {}
    enum State { CACHE_HIT, CACHE_MISS, CACHE_EXPIRED, CACHE_IN_FLIGHT, CACHE_UNRESOLVED }
    record Lookup(State state, Double score, Lease lease) {}

    /** Read-only across all providers. Never returns a score or creates a lease. */
    Optional<State> pendingDispatch(String task, String inputHash);

    Lookup acquire(Key key);
    boolean dispatch(Lease lease, UUID attempt);
    boolean complete(Lease lease, double score);
    void release(Lease lease);
}
