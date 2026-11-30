package com.workdone.backend.interaction.discord;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class DiscordInteractionDedupServiceTest {

    @Test
    void rejectsReplayAndMissingId() {
        var replay = new DiscordInteractionDedupService(Clock.systemUTC());
        assertThat(replay.markIfNew(null)).isFalse();
        assertThat(replay.markIfNew("123")).isTrue();
        assertThat(replay.markIfNew("123")).isFalse();
    }

    @Test
    void concurrentRequestsClaimAnIdExactlyOnce() throws Exception {
        var replay = new DiscordInteractionDedupService(Clock.systemUTC());
        var start = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var results = IntStream.range(0, 32).mapToObj(index -> workers.submit(() -> {
                start.await();
                return replay.markIfNew("123");
            })).toList();
            start.countDown();
            int accepted = 0;
            for (Future<Boolean> result : results) {
                if (result.get()) accepted++;
            }
            assertThat(accepted).isEqualTo(1);
        }
    }

    @Test
    void capacityRejectsNewIdsUntilExistingIdsExpire() {
        var clock = new MutableClock();
        var replay = new DiscordInteractionDedupService(clock);
        for (int id = 1; id <= 4096; id++) {
            assertThat(replay.markIfNew(Integer.toString(id))).isTrue();
        }
        assertThat(replay.markIfNew("4097")).isFalse();
        assertThat(replay.markIfNew("1")).isFalse();
        clock.now = clock.now.plusSeconds(360);
        assertThat(replay.markIfNew("4097")).isTrue();
    }

    private static final class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-01-01T00:00:00Z");
        @Override public Instant instant() { return now; }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
    }
}
