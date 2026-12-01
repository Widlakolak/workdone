package com.workdone.backend.common.util;

import org.junit.jupiter.api.Test;
import org.springframework.web.client.ResourceAccessException;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.time.Clock;
import java.util.concurrent.atomic.AtomicInteger;

import static com.workdone.backend.common.util.ProviderErrorType.*;
import static com.workdone.backend.common.util.ProviderRunMetrics.Counter.*;
import static org.assertj.core.api.Assertions.*;

class ProviderCallExecutorTest {

    private final ProviderErrorMetrics totals = new ProviderErrorMetrics();
    private final ProviderCallExecutor executor = new ProviderCallExecutor(totals, Clock.systemUTC());
    private final ProviderRunMetrics run = new ProviderRunMetrics();

    @Test
    void classifiesServerAndClientErrorsWithoutRetry() {
        for (int status : new int[]{400, 503}) {
            String name = "provider-" + status;
            assertThatThrownBy(() -> executor.execute(name, run.row(name, null), true,
                    () -> { throw ProviderCallExecutor.RequestFailure.http(status, null); }))
                    .isInstanceOf(ProviderCallExecutor.RequestFailure.class);
            var report = run.snapshot().get(name).total();
            assertThat(report.counts()).containsEntry(REQUESTS, 1L).containsEntry(FAILED_REQUESTS, 1L);
            assertThat(report.errors()).containsEntry(status == 400 ? HTTP_4XX : HTTP_5XX, 1L);
        }
    }

    @Test
    void onlyIdempotentRequestsRetryTransportFailureAndCountBothAttempts() throws Exception {
        var attempts = new AtomicInteger();
        var row = run.row("JOBICY", null);
        assertThat(executor.execute("JOBICY", row, true, () -> {
            if (attempts.getAndIncrement() == 0) {
                throw new ResourceAccessException("Synthetic network error", new ConnectException());
            }
            return "ok";
        })).isEqualTo("ok");
        assertThat(run.snapshot().get("JOBICY").total().counts()).containsEntry(REQUESTS, 2L)
                .containsEntry(FAILED_REQUESTS, 1L).containsEntry(SUCCESSFUL_REQUESTS, 1L);
        assertThat(totals.snapshot().get("JOBICY")).containsEntry(NETWORK, 1L);

        assertThatThrownBy(() -> executor.execute("JOOBLE", run.row("JOOBLE", null), false,
                () -> { throw new SocketTimeoutException(); })).isInstanceOf(SocketTimeoutException.class);
        assertThat(run.snapshot().get("JOOBLE").total().counts()).containsEntry(REQUESTS, 1L);
    }

    @Test
    void reportsOpenCircuitWithoutCountingARequest() {
        var row = run.row("REMOTIVE", null);
        for (int i = 0; i < 4; i++) {
            assertThatThrownBy(() -> executor.execute("REMOTIVE", row, false,
                    () -> { throw new SocketTimeoutException(); })).isInstanceOf(SocketTimeoutException.class);
        }
        assertThatThrownBy(() -> executor.execute("REMOTIVE", row, false, () -> "ok"))
                .isInstanceOf(ProviderCallExecutor.RequestFailure.class);
        var report = run.snapshot().get("REMOTIVE").total();
        assertThat(report.counts()).containsEntry(REQUESTS, 4L).containsEntry(FAILED_REQUESTS, 4L);
        assertThat(report.errors()).containsEntry(TIMEOUT, 4L).containsEntry(CIRCUIT_OPEN, 1L);
    }
}
