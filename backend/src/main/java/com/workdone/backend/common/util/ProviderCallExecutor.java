package com.workdone.backend.common.util;

import com.workdone.backend.common.util.ProviderRunMetrics.Row;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.converter.HttpMessageConversionException;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.UnknownContentTypeException;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeoutException;

import static com.workdone.backend.common.util.ProviderErrorType.*;
import static com.workdone.backend.common.util.ProviderRunMetrics.Counter.*;

@Slf4j
@Component
public class ProviderCallExecutor {

    private static final long BACKOFF_MS = 350L;
    private static final int FAILURE_THRESHOLD = 4;
    private static final Duration CIRCUIT_OPEN_DURATION = Duration.ofSeconds(45);
    private static final Duration DEFAULT_RATE_LIMIT = Duration.ofMinutes(1);
    private static final Duration MAX_RATE_LIMIT = Duration.ofMinutes(15);

    private final ProviderErrorMetrics providerErrorMetrics;
    private final Clock clock;
    private final ConcurrentHashMap<String, CircuitState> circuits = new ConcurrentHashMap<>();

    public ProviderCallExecutor(ProviderErrorMetrics providerErrorMetrics, Clock clock) {
        this.providerErrorMetrics = providerErrorMetrics;
        this.clock = clock;
    }

    private final ConcurrentHashMap<String, Instant> localPolls = new ConcurrentHashMap<>();
    private ProviderPollStore pollStore;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setPollStore(ProviderPollStore pollStore) { this.pollStore = pollStore; }

    public <T> T executePolled(String source, Row row, Duration interval, Callable<T> action) throws Exception {
        reservePoll(source, row, interval);
        return execute(source, row, false, action);
    }

    public void reservePoll(String source, Row row, Duration interval) throws InterruptedException {
        if (!tryReservePoll(source, row, interval)) cooldown(source, row, RATE_LIMIT_COOLDOWN);
    }

    public boolean tryReservePoll(String source, Row row, Duration interval) throws InterruptedException {
        checkBlocked(source, row);
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        Instant deferred = localPolls.get(source);
        if (deferred != null && deferred.isAfter(clock.instant())) return false;
        boolean reserved;
        if (pollStore == null) {
            var now = clock.instant();
            var next = now.plus(interval);
            var acquired = new java.util.concurrent.atomic.AtomicBoolean();
            localPolls.compute(source, (key, previous) -> {
                if (previous != null && previous.isAfter(now)) return previous;
                acquired.set(true);
                return next;
            });
            reserved = acquired.get();
        } else {
            try {
                reserved = pollStore.reserve(source, interval);
            } catch (org.springframework.dao.DataAccessException e) {
                recordError(source, row, OTHER);
                throw new RequestFailure(OTHER);
            }
        }
        return reserved;
    }

    public boolean deferPollUntilRetryAfter(String source, Row row, String value) {
        Instant now = clock.instant();
        long seconds = retryAfterSeconds(value, now);
        if (seconds <= 0) return false;
        Instant until = seconds == Long.MAX_VALUE ? Instant.MAX : now.plusSeconds(seconds);
        var circuit = circuits.get(source);
        if (circuit != null) circuit.extendRateLimit(now, until);
        localPolls.merge(source, until, (first, second) -> first.isAfter(second) ? first : second);
        if (pollStore != null) {
            try {
                pollStore.defer(source, seconds == Long.MAX_VALUE ? null : seconds);
            } catch (org.springframework.dao.DataAccessException e) {
                recordError(source, row, OTHER);
            }
        }
        return true;
    }

    public static long retryAfterSeconds(String value, Instant now) {
        if (value == null || value.length() > 128) return 0;
        long seconds;
        String trimmed = value.strip();
        try {
            if (trimmed.matches("[0-9]+")) {
                var delay = new java.math.BigInteger(trimmed);
                long limit = Duration.ofDays(365_000).toSeconds();
                seconds = delay.compareTo(java.math.BigInteger.valueOf(limit)) > 0 ? Long.MAX_VALUE : delay.longValueExact();
            } else {
                var until = ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
                var delay = Duration.between(now, until);
                if (delay.isNegative()) return 0;
                seconds = delay.toSeconds() + (delay.getNano() == 0 ? 0 : 1);
                if (until.isAfter(now.plus(Duration.ofDays(365_000)))) seconds = Long.MAX_VALUE;
            }
        } catch (DateTimeParseException e) {
            return 0;
        }
        return seconds;
    }

    private void checkBlocked(String source, Row row) {
        var state = circuits.get(source);
        var blocked = state == null ? null : state.blocked(clock.instant());
        if (blocked != null) cooldown(source, row, blocked);
    }

    private void cooldown(String source, Row row, ProviderErrorType reason) {
        row.increment(COOLDOWN_SKIPS);
        recordError(source, row, reason);
        throw new RequestFailure(reason);
    }

    public <T> T execute(String source, Row row, boolean retryTransportFailure, Callable<T> action) throws Exception {
        CircuitState state = circuits.computeIfAbsent(source, ignored -> new CircuitState());
        checkBlocked(source, row);
        return execute(source, row, retryTransportFailure, action, state);
    }

    public <T> T executeReserved(String source, Row row, Callable<T> action) throws Exception {
        return execute(source, row, false, action, null);
    }

    private <T> T execute(String source, Row row, boolean retryTransportFailure, Callable<T> action,
                          CircuitState state) throws Exception {
        int maxAttempts = retryTransportFailure ? 2 : 1;
        for (int attempt = 1; ; attempt++) {
            if (Thread.currentThread().isInterrupted()) {
                recordError(source, row, INTERRUPTED);
                throw new InterruptedException();
            }
            row.increment(REQUESTS);
            try {
                T result = action.call();
                row.increment(SUCCESSFUL_REQUESTS);
                if (state != null) state.onSuccess();
                return result;
            } catch (Exception ex) {
                var type = classify(ex);
                row.increment(FAILED_REQUESTS);
                recordError(source, row, type);
                if (type == INTERRUPTED) Thread.currentThread().interrupt();
                if (attempt >= maxAttempts || (type != TIMEOUT && type != NETWORK)) {
                    if (state != null && type != INTERRUPTED) state.onFailure(type, clock.instant(), retryAfter(ex));
                    throw ex;
                }
                try {
                    Thread.sleep(BACKOFF_MS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    recordError(source, row, INTERRUPTED);
                    throw interrupted;
                }
            }
        }
    }

    public void recordError(String source, Row row, ProviderErrorType type) {
        row.error(type);
        providerErrorMetrics.increment(source, type);
        if (type != CIRCUIT_OPEN && type != RATE_LIMIT_COOLDOWN) {
            log.warn("Provider {} failed ({})", source, type);
        }
    }

    private static ProviderErrorType classify(Exception exception) {
        if (Thread.currentThread().isInterrupted()) return INTERRUPTED;
        for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
            switch (cause) {
                case RequestFailure rejected -> { return rejected.type; }
                case RestClientResponseException response -> { return httpType(response.getStatusCode().value()); }
                case SocketTimeoutException timeout -> { return TIMEOUT; }
                case TimeoutException timeout -> { return TIMEOUT; }
                case InterruptedException interrupted -> { return INTERRUPTED; }
                case HttpMessageConversionException invalid -> { return INVALID_RESPONSE; }
                case UnknownContentTypeException invalidType -> { return UNEXPECTED_CONTENT_TYPE; }
                case IOException io -> { return NETWORK; }
                default -> { }
            }
        }
        return OTHER;
    }

    private static ProviderErrorType httpType(int status) {
        if (status == 401) return HTTP_UNAUTHORIZED;
        if (status == 403) return HTTP_FORBIDDEN;
        if (status == 404) return HTTP_NOT_FOUND;
        if (status == 410) return HTTP_GONE;
        if (status == 429) return RATE_LIMITED;
        if (status >= 500) return HTTP_5XX;
        if (status >= 400) return HTTP_4XX;
        if (status >= 300) return REDIRECT;
        return INVALID_RESPONSE;
    }

    private static String retryAfter(Exception exception) {
        if (exception instanceof RequestFailure failure) return failure.retryAfter;
        if (exception instanceof RestClientResponseException response && response.getResponseHeaders() != null) {
            return response.getResponseHeaders().getFirst(HttpHeaders.RETRY_AFTER);
        }
        return null;
    }

    private static Duration rateLimitDelay(String value, Instant now) {
        if (value == null || value.length() > 128) return DEFAULT_RATE_LIMIT;
        try {
            String trimmed = value.strip();
            Duration delay = trimmed.matches("[0-9]{1,18}")
                    ? Duration.ofSeconds(Long.parseLong(trimmed))
                    : Duration.between(now, ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant());
            if (delay.isZero() || delay.isNegative()) return Duration.ofSeconds(1);
            return delay.compareTo(MAX_RATE_LIMIT) > 0 ? MAX_RATE_LIMIT : delay;
        } catch (DateTimeParseException e) {
            return DEFAULT_RATE_LIMIT;
        }
    }

    public static final class RequestFailure extends RuntimeException {
        public enum ResponseIssue {
            EMPTY_BODY,
            INVALID_JSON,
            INVALID_JSON_SHAPE
        }

        private final ProviderErrorType type;
        private final String retryAfter;
        private final Integer httpStatus;
        private final ResponseIssue responseIssue;

        public RequestFailure(ProviderErrorType type) {
            this(type, null, null, null);
        }

        private RequestFailure(ProviderErrorType type, String retryAfter, Integer httpStatus, ResponseIssue responseIssue) {
            super(type.name());
            this.type = type;
            this.retryAfter = retryAfter;
            this.httpStatus = httpStatus;
            this.responseIssue = responseIssue;
        }

        public ProviderErrorType type() { return type; }
        public String retryAfter() { return retryAfter; }
        public Integer httpStatus() { return httpStatus; }
        public ResponseIssue responseIssue() { return responseIssue; }

        public static RequestFailure http(int status, String retryAfter) {
            var issue = status == HttpStatus.NO_CONTENT.value() ? ResponseIssue.EMPTY_BODY : null;
            return new RequestFailure(httpType(status), retryAfter, status, issue);
        }

        public static RequestFailure invalidResponse(ResponseIssue issue) {
            return new RequestFailure(INVALID_RESPONSE, null, null, issue);
        }
    }

    private static final class CircuitState {
        private int consecutiveFailures;
        private Instant blockedUntil = Instant.MIN;
        private ProviderErrorType blockedReason;

        synchronized ProviderErrorType blocked(Instant now) {
            if (now.isBefore(blockedUntil)) return blockedReason;
            return null;
        }

        synchronized void onSuccess() {
            consecutiveFailures = 0;
            blockedUntil = Instant.MIN;
        }

        synchronized void extendRateLimit(Instant now, Instant until) {
            if (blocked(now) == RATE_LIMIT_COOLDOWN && until.isAfter(blockedUntil)) blockedUntil = until;
        }

        synchronized void onFailure(ProviderErrorType type, Instant now, String retryAfter) {
            if (type == RATE_LIMITED) {
                blockedUntil = now.plus(rateLimitDelay(retryAfter, now));
                blockedReason = RATE_LIMIT_COOLDOWN;
                consecutiveFailures = 0;
            } else if (++consecutiveFailures >= FAILURE_THRESHOLD) {
                blockedUntil = now.plus(CIRCUIT_OPEN_DURATION);
                blockedReason = CIRCUIT_OPEN;
                consecutiveFailures = 0;
            }
        }
    }
}
