package com.workdone.backend.configuration;

import java.time.DayOfWeek;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;

import static com.workdone.backend.configuration.Preferences.invalid;
import static com.workdone.backend.configuration.Preferences.unique;

public record NotificationSettings(Boolean enabled, String channelId, Mode mode, Schedule schedule, Integer maxOffers) {
    public static final ZoneId ZONE = ZoneId.of("Europe/Warsaw");
    public static final int MAX_OFFERS = 20;

    public enum Mode { INSTANT, DIGEST }

    public NotificationSettings {
        if (enabled == null || enabled && (channelId == null || mode == null || maxOffers == null)
                || channelId != null && !channelId.matches("[1-9][0-9]{0,19}")
                || maxOffers != null && (maxOffers < 1 || maxOffers > MAX_OFFERS)
                || schedule != null && mode != Mode.DIGEST
                || enabled && mode == Mode.DIGEST && schedule == null) throw invalid();
    }

    public record Schedule(List<DayOfWeek> days, String time) {
        public Schedule {
            if (days == null || days.isEmpty() || time == null || !time.matches("([01][0-9]|2[0-3]):[0-5][0-9]"))
                throw invalid();
            days = unique(days, 7);
        }

        public LocalTime localTime() { return LocalTime.parse(time); }
    }
}
