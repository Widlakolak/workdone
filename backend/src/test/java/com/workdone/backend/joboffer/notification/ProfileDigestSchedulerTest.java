package com.workdone.backend.joboffer.notification;

import com.workdone.backend.configuration.NotificationSettings.Schedule;
import org.junit.jupiter.api.Test;

import java.time.DayOfWeek;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ProfileDigestSchedulerTest {
    private final Schedule sundays = new Schedule(List.of(DayOfWeek.SUNDAY), "02:30");

    @Test
    void springGapMovesTheSlotForwardToThreeThirtyInWarsaw() {
        assertDue("2026-03-29T01:29:00Z", "2026-03-22T01:30:00Z");
        assertDue("2026-03-29T01:30:00Z", "2026-03-29T01:30:00Z");
    }

    @Test
    void bothOccurrencesInAutumnMapToTheFirstSlotEvenAfterMidnight() {
        assertDue("2026-10-25T00:30:00Z", "2026-10-25T00:30:00Z");
        assertDue("2026-10-25T01:30:00Z", "2026-10-25T00:30:00Z");
        assertDue("2026-10-26T06:00:00Z", "2026-10-25T00:30:00Z");
    }

    private void assertDue(String now, String expected) {
        assertThat(ProfileDigestScheduler.latestDue(sundays, Instant.parse(now))).isEqualTo(Instant.parse(expected));
    }
}
