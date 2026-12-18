package com.workdone.backend.joboffer.ingestion.email;

import com.workdone.backend.joboffer.storage.JdbcEmailAlertStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.http.HttpStatus.TOO_MANY_REQUESTS;
import static org.springframework.test.web.client.ExpectedCount.twice;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

class GmailImportSchedulerTest {
    @EnableScheduling
    static class Scheduling {}

    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withUserConfiguration(Scheduling.class, GmailImportScheduler.class);

    @Test
    void disabledWithoutCredentialsOrDependencies() {
        context.run(app -> assertThat(app).doesNotHaveBean(GmailImportScheduler.class));
        context.withPropertyValues("workdone.gmail.enabled=false")
                .run(app -> assertThat(app).doesNotHaveBean(GmailImportScheduler.class));
    }

    @ParameterizedTest
    @CsvSource({"'0 15 */2 * * *',6300", "-,900"})
    void manualSubmissionAfter429WithoutHeaderWaitsForNextCronOrCooldown(
            String cron, long waitSeconds, @TempDir Path temp) throws Exception {
        var token = Files.writeString(temp.resolve("token.json"), """
                {"client_id":"fixture","client_secret":"fixture","refresh_token":"fixture",
                 "scopes":["https://www.googleapis.com/auth/gmail.readonly"]}
                """);
        var builder = RestClient.builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        var calls = new AtomicInteger();
        server.expect(twice(), requestTo("https://oauth2.googleapis.com/token")).andRespond(request -> {
            calls.incrementAndGet();
            return withStatus(TOO_MANY_REQUESTS).createResponse(request);
        });
        var clock = mock(Clock.class);
        // 00:30 in Warsaw, with the next cron tick at 02:15.
        var start = Instant.parse("2025-12-31T23:30:00Z");
        when(clock.instant()).thenReturn(start);
        var scheduler = new GmailImportScheduler(builder, mock(JdbcEmailAlertStore.class), clock, "indeed",
                token.toString(), temp.resolve("cursor").toString(), "fixture", cron, "Europe/Warsaw");
        try {
            assertThat(scheduler.submit()).isEqualTo(GmailImportScheduler.Submission.ACCEPTED);
            await().atMost(Duration.ofSeconds(5)).untilAsserted(
                    () -> assertThat(scheduler.submit()).isEqualTo(GmailImportScheduler.Submission.RETRY_LATER));
            when(clock.instant()).thenReturn(start.plusSeconds(waitSeconds - 1));
            assertThat(scheduler.submit()).isEqualTo(GmailImportScheduler.Submission.RETRY_LATER);
            scheduler.schedule();
            assertThat(calls.get()).isOne();

            when(clock.instant()).thenReturn(start.plusSeconds(waitSeconds));
            assertThat(scheduler.submit()).isEqualTo(GmailImportScheduler.Submission.ACCEPTED);
            server.verify(Duration.ofSeconds(5));
        } finally {
            scheduler.stop();
        }
    }

    @Test
    void cronSharesWorkerAndRetryAfterWithConcurrentManualSubmissions(@TempDir Path temp) throws Exception {
        var token = Files.writeString(temp.resolve("token.json"), """
                {"client_id":"fixture","client_secret":"fixture","refresh_token":"fixture",
                 "scopes":["https://www.googleapis.com/auth/gmail.readonly"]}
                """);
        var builder = RestClient.builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var calls = new AtomicInteger();
        server.expect(requestTo("https://oauth2.googleapis.com/token")).andRespond(request -> {
            calls.incrementAndGet();
            started.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return withStatus(TOO_MANY_REQUESTS).header("Retry-After", "120").createResponse(request);
        });
        context.withBean("jobProviderRestClientBuilder", RestClient.Builder.class, () -> builder)
                .withBean(Clock.class, () -> Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC))
                .withBean(JdbcEmailAlertStore.class, () -> mock(JdbcEmailAlertStore.class))
                .withPropertyValues("workdone.gmail.enabled=true", "workdone.gmail.sources=indeed",
                        "workdone.gmail.mailbox-key=fixture", "workdone.gmail.token-file=" + token,
                        "workdone.gmail.import-cursor-file=" + temp.resolve("cursor"),
                        "workdone.gmail.cron=* * * * * *", "workdone.scheduling.zone-id=Europe/Warsaw")
                .run(app -> {
                    assertThat(app).hasSingleBean(GmailImportScheduler.class);
                    var scheduler = app.getBean(GmailImportScheduler.class);
                    try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
                        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
                        var results = IntStream.range(0, 8)
                                .mapToObj(index -> workers.submit(scheduler::submit)).toList();
                        scheduler.schedule();
                        for (var result : results) {
                            assertThat(result.get(2, TimeUnit.SECONDS)).isEqualTo(GmailImportScheduler.Submission.RUNNING);
                        }
                        assertThat(calls.get()).isOne();
                    } finally {
                        release.countDown();
                    }
                    await().atMost(java.time.Duration.ofSeconds(5)).untilAsserted(
                            () -> assertThat(scheduler.submit()).isEqualTo(GmailImportScheduler.Submission.RETRY_LATER));
                    scheduler.schedule();
                    assertThat(calls.get()).isOne();
                    server.verify();
                });
    }
}
