package com.workdone.backend.interaction.discord;

import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

@Service
public class DiscordInteractionDedupService {

    private static final Duration TTL = Duration.ofMinutes(6);
    private static final int CAPACITY = 4096;

    private final Clock clock;
    private final Map<String, Instant> processed = new LinkedHashMap<>();

    public DiscordInteractionDedupService(Clock clock) {
        this.clock = clock;
    }

    public synchronized boolean markIfNew(String interactionId) {
        if (interactionId == null || interactionId.isBlank()) {
            return false;
        }
        Instant now = clock.instant();
        var entries = processed.values().iterator();
        while (entries.hasNext() && !entries.next().isAfter(now)) {
            entries.remove();
        }
        if (processed.size() >= CAPACITY || processed.containsKey(interactionId)) {
            return false;
        }
        processed.put(interactionId, now.plus(TTL));
        return true;
    }
}
