package com.workdone.backend.ai.model;

import org.apache.hc.core5.http.MessageHeaders;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.regex.Pattern;

final class OfferAiHeaders {
    private static final Pattern PART = Pattern.compile("(\\d+(?:\\.\\d+)?)(ms|s|m|h|d)");
    private static final Instant MAX = Instant.parse("9999-12-31T23:59:59Z");

    private OfferAiHeaders() {}

    static Instant cooldown(MessageHeaders headers, Instant now, int status, int reserved) {
        Instant until = retry(header(headers, "Retry-After"), now);
        if (status == 429 && until == null) until = now.plusSeconds(30);
        for (String unit : new String[]{"requests", "tokens"}) {
            long needed = unit.equals("tokens") ? reserved : 1;
            if (status == 429 || below(header(headers, "x-ratelimit-remaining-" + unit), needed)
                    || below(header(headers, "x-ratelimit-limit-" + unit), needed)) {
                Instant reset = reset(header(headers, "x-ratelimit-reset-" + unit), now);
                until = later(until, reset == null && status != 429 ? now.plusSeconds(60) : reset);
            }
        }
        if (status == 429 || below(header(headers, "RateLimit-Remaining"), 1)
                || below(header(headers, "RateLimit-Limit"), 1)) {
            Instant reset = reset(header(headers, "RateLimit-Reset"), now);
            until = later(until, reset == null && status != 429 ? now.plusSeconds(60) : reset);
        }
        return until;
    }

    static Instant routerReset(MessageHeaders headers, Instant now) {
        String value = header(headers, "X-RateLimit-Reset");
        if (!value.matches("[0-9]{1,15}")) return null;
        Instant reset = Instant.ofEpochMilli(Long.parseLong(value));
        return reset.isAfter(MAX) ? MAX : reset.isAfter(now) ? reset : null;
    }

    static Instant later(Instant a, Instant b) {
        return a == null || b != null && b.isAfter(a) ? b : a;
    }

    private static String header(MessageHeaders headers, String name) {
        var h = headers.getFirstHeader(name);
        return h == null || h.getValue() == null ? "" : h.getValue().strip();
    }

    private static boolean below(String value, long n) {
        return value.matches("[0-9]{1,18}") && Long.parseLong(value) < n;
    }

    private static Instant retry(String value, Instant now) {
        if (value.matches("[0-9]+")) {
            if (value.length() > 18) return MAX;
            long seconds = Math.max(1, Long.parseLong(value));
            return seconds >= Duration.between(now, MAX).getSeconds() ? MAX : now.plusSeconds(seconds);
        }
        try {
            Instant date = ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
            return date.isAfter(now) ? date : now.plusSeconds(1);
        } catch (DateTimeException ignored) {
            return null;
        }
    }

    private static Instant reset(String value, Instant now) {
        if (value.length() > 128) return null;
        Instant date = retry(value, now);
        if (date != null) return date;
        var matcher = PART.matcher(value);
        int end = 0;
        double millis = 0;
        while (matcher.find()) {
            if (matcher.start() != end) return null;
            end = matcher.end();
            millis += Double.parseDouble(matcher.group(1)) * switch (matcher.group(2)) {
                case "d" -> 86400000;
                case "h" -> 3600000;
                case "m" -> 60000;
                case "s" -> 1000;
                default -> 1;
            };
        }
        if (end == 0 || end != value.length()) return null;
        return millis >= Duration.between(now, MAX).toMillis() ? MAX : now.plusMillis((long) Math.ceil(millis));
    }
}
