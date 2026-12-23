package com.workdone.backend.joboffer.notification;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.workdone.backend.common.config.WorkDoneProperties;
import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.util.OfferContentBuilder;
import com.workdone.backend.joboffer.analysis.MatchingBand;
import com.workdone.backend.joboffer.eligibility.Eligibility;
import com.workdone.backend.joboffer.storage.OfferStore;
import com.workdone.backend.joboffer.storage.OfferStore.NotificationCandidate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.core5.http.ClassicHttpRequest;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.io.HttpClientResponseHandler;
import org.apache.hc.core5.http.io.entity.EntityUtils;
import org.apache.hc.core5.http.io.entity.StringEntity;
import org.apache.hc.core5.http.message.BasicClassicHttpResponse;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static com.workdone.backend.joboffer.notification.DiscordDelivery.State.*;
import static com.workdone.backend.joboffer.storage.OfferStore.NotificationRoute.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class OfferNotificationsTest {
    private static final String WEBHOOK = "https://discard.test/webhook?wait=false&thread_id=1";
    private static final String BOT_URL = "https://discord.com/api/v10/channels/42/messages";
    private final OfferStore store = mock(OfferStore.class);
    private final OfferContentBuilder content = new OfferContentBuilder();
    private final CloseableHttpClient http = mock(CloseableHttpClient.class);
    private final DiscordDelivery discord = new DiscordDelivery(new DiscordDestination(properties("bot")), content, new ObjectMapper(), http);

    @Test
    void splitsTopTwentyInStableOrderAtWholeOfferBoundariesIncludingSurrogatePairs() {
        var items = IntStream.rangeClosed(1, 21).mapToObj(i -> candidate("🔥".repeat(i == 21 ? 1500 : 160), i)).toList();
        when(store.notificationCandidates(MatchingBand.DIGEST)).thenReturn(items);
        new OfferNotifications(store, content, true, true).digest();
        ArgumentCaptor<List<List<NotificationCandidate>>> parts = ArgumentCaptor.captor();
        verify(store).enqueueDigest(parts.capture());
        assertThat(parts.getValue()).hasSizeGreaterThan(1);
        assertThat(parts.getValue().stream().flatMap(List::stream).map(NotificationCandidate::revisionId))
                .containsExactlyElementsOf(IntStream.rangeClosed(2, 21).mapToObj(i -> (long) i).toList().reversed());
        for (var part : parts.getValue()) {
            var text = discord.render(DIGEST, UUID.randomUUID(), part).payload().get("content").toString();
            assertThat(text).hasSizeLessThanOrEqualTo(2000);
            assertThat(text.codePoints().noneMatch(n -> n >= 0xd800 && n <= 0xdfff)).isTrue();
            part.forEach(item -> assertThat(text).contains(item.offer().sourceUrl()));
        }
    }

    @Test
    void labelsReviewAndEmergencyAndRequestsAConfirmedWebhookMessage() throws Exception {
        var webhook = new DiscordDelivery(new DiscordDestination(properties(null)), content, new ObjectMapper(), http);
        var message = webhook.render(DIGEST, UUID.randomUUID(), List.of(
                new NotificationCandidate(31, candidate("review", 31).offer(), Eligibility.Outcome.REVIEW_REQUIRED),
                new NotificationCandidate(32, candidate("emergency", 32).offer(), Eligibility.Outcome.EMERGENCY_ONLY)));
        assertThat(message.payload()).doesNotContainKeys("nonce", "enforce_nonce");
        assertThat(message.payload()).doesNotContainKey("components");
        var bot = discord.render(DIGEST, UUID.randomUUID(), List.of(candidate("review", 31), candidate("other", 32)));
        assertThat(bot.payload().get("components").toString()).contains("1. Aplikowano", "2. Odrzuć",
                "2. Otwórz ofertę", "url=https://jobs.test/32", ":32");
        assertThat(message.payload().get("content").toString()).contains("[Do weryfikacji] review", "[Tryb awaryjny] emergency");
        when(http.execute(any(ClassicHttpRequest.class), anyHandler())).thenAnswer(call -> {
            ClassicHttpRequest request = call.getArgument(0);
            assertThat(request.getUri().toString()).isEqualTo("https://discard.test/webhook?thread_id=1&wait=true");
            return reply(call.getArgument(1), 200, "{\"id\":\"123\"}");
        });
        assertThat(webhook.send(message, DiscordDelivery.deadline(), () -> true).messageId()).isEqualTo("123");
        verify(http).execute(any(ClassicHttpRequest.class), anyHandler());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void sendsOnlyUsableLinkHintsForBothRoutes(boolean bot) throws Exception {
        var delivery = new DiscordDelivery(new DiscordDestination(properties(bot ? "bot" : null)), content,
                new ObjectMapper(), http);
        String normal = "https://jobs.test/post";
        String longUrl = normal + "a".repeat(2000 - normal.length());
        for (var route : List.of(INSTANT, DIGEST)) {
            for (String url : List.of(normal, longUrl, normal + "?token=private")) {
                var item = new NotificationCandidate(1, candidate("Java", 1).offer().withSourceUrl(url));
                var message = delivery.render(route, UUID.randomUUID(), List.of(item));
                when(http.execute(any(ClassicHttpRequest.class), anyHandler())).thenAnswer(call -> {
                    ClassicHttpRequest request = call.getArgument(0);
                    var payload = new ObjectMapper().readTree(EntityUtils.toString(request.getEntity()));
                    String text = payload.path("content").asText();
                    assertThat(text).hasSizeLessThanOrEqualTo(2000);
                    assertThat(payload.toString()).doesNotContain("private");
                    assertThat(payload.has("components")).isEqualTo(bot);
                    if (url.equals(normal)) assertThat(text).contains(url);
                    else if (url.equals(longUrl)) {
                        if (bot) {
                            assertThat(text).contains("Link w przycisku");
                            assertThat(payload.at("/components/0/components/2/url").asText()).isEqualTo(url);
                        } else assertThat(text).contains("za długi link").doesNotContain("przycisku", normal);
                    } else {
                        assertThat(text).contains("Brak bezpiecznego linku").doesNotContain("przycisku");
                        assertThat(payload.findValues("url")).isEmpty();
                    }
                    return reply(call.getArgument(1), 200, "{\"id\":\"123\"}");
                });
                assertThat(delivery.send(message, DiscordDelivery.deadline(), () -> true).state()).isEqualTo(SENT);
            }
        }
    }

    @Test
    void disabledTransportDoesNotReserveAnAttempt() {
        var notifications = new OfferNotifications(store, content, false, false);
        notifications.legacyFallback(candidate("eligible", 23).offer(), 23);
        notifications.pending();
        notifications.digest();
        verify(store).notificationCandidates(null);
        verifyNoMoreInteractions(store);
    }

    @ParameterizedTest
    @ValueSource(ints = {200, 204, 408, 500, 503})
    void ambiguousBotResultDoesNotFallBackToWebhook(int status) throws Exception {
        var nonce = UUID.randomUUID();
        var items = List.of(candidate("one", 1));
        var message = discord.render(INSTANT, nonce, items);
        assertThat(message.payload()).containsEntry("enforce_nonce", true)
                .containsEntry("nonce", discord.render(INSTANT, nonce, items).payload().get("nonce"));
        assertThat(message.payload().get("nonce").toString()).hasSize(22);
        when(http.execute(any(ClassicHttpRequest.class), anyHandler())).thenAnswer(call -> {
            ClassicHttpRequest request = call.getArgument(0);
            assertThat(request.getUri().toString()).isEqualTo(BOT_URL);
            assertThat(request.getFirstHeader("Authorization").getValue()).isEqualTo("Bot bot");
            var payload = new ObjectMapper().readTree(EntityUtils.toString(request.getEntity()));
            assertThat(payload.at("/allowed_mentions/parse").isArray()).isTrue();
            assertThat(payload.at("/allowed_mentions/parse").isEmpty()).isTrue();
            assertThat(payload.at("/components/0/components/0/custom_id").asText()).isEqualTo("applied|id:" + items.getFirst().offer().id() + ":1");
            return reply(call.getArgument(1), status, "{}");
        });
        assertThat(discord.send(message, DiscordDelivery.deadline(), () -> true).state()).isEqualTo(UNKNOWN);
        verify(http).execute(any(ClassicHttpRequest.class), anyHandler());
    }

    @Test
    void retriesOnlySafeTransportFailuresAndHonorsBothRateLimitHints() throws Exception {
        var message = discord.render(LEGACY_FALLBACK, UUID.randomUUID(), List.of(candidate("one", 1)));
        assertThat(message.payload().get("content").toString()).contains("Rekomendacja awaryjna");
        when(http.execute(any(ClassicHttpRequest.class), anyHandler()))
                .thenThrow(new SocketTimeoutException(), new ConnectException())
                .thenAnswer(call -> reply(call.getArgument(1), 429, "{\"retry_after\": 4.2}"))
                .thenAnswer(call -> reply(call.getArgument(1), 403, "{}"));
        assertThat(discord.send(message, DiscordDelivery.deadline(), () -> true).state()).isEqualTo(UNKNOWN);
        assertThat(discord.send(message, DiscordDelivery.deadline(), () -> true).state()).isEqualTo(RETRY_WAIT);
        assertThat(discord.send(message, DiscordDelivery.deadline(), () -> true).cooldownSeconds()).isEqualTo(5);
        assertThat(discord.send(message, DiscordDelivery.deadline(), () -> true).state()).isEqualTo(DEAD_LETTER);
        verify(http, times(4)).execute(any(ClassicHttpRequest.class), anyHandler());
    }

    private static HttpClientResponseHandler<DiscordDelivery.Outcome> anyHandler() {
        return any();
    }

    private static DiscordDelivery.Outcome reply(HttpClientResponseHandler<DiscordDelivery.Outcome> handler,
                                                   int status, String body) throws Exception {
        try (var response = new BasicClassicHttpResponse(status)) {
            if (status == 429) response.setHeader("Retry-After", "3");
            response.setEntity(new StringEntity(body, ContentType.APPLICATION_JSON));
            return handler.handleResponse(response);
        }
    }

    private WorkDoneProperties properties(String token) {
        var channel = new WorkDoneProperties.Webhook(true, WEBHOOK);
        return new WorkDoneProperties(null, null, null, new WorkDoneProperties.Discord(token, "42", channel, channel), null, null);
    }

    private NotificationCandidate candidate(String slug, long revision) {
        return new NotificationCandidate(revision, JobOfferRecord.builder().id(UUID.randomUUID().toString())
                .sourceUrl("https://jobs.test/" + revision).title(slug).priorityScore((double) revision).build());
    }
}
