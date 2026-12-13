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
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static com.workdone.backend.joboffer.notification.DiscordDelivery.State.*;
import static com.workdone.backend.joboffer.storage.OfferStore.NotificationRoute.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class OfferNotificationsTest {
    private static final String WEBHOOK = "https://discard.test/webhook?wait=false&thread_id=1";
    private static final String BOT_URL = "https://discord.com/api/v10/channels/42/messages";
    private final OfferStore store = mock(OfferStore.class);
    private final OfferContentBuilder content = new OfferContentBuilder();
    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer http = MockRestServiceServer.bindTo(builder).build();
    private final DiscordDelivery discord = new DiscordDelivery(properties("bot"), content, new ObjectMapper(), builder);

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
    void labelsReviewAndEmergencyAndRequestsAConfirmedWebhookMessage() {
        var webhook = new DiscordDelivery(properties(null), content, new ObjectMapper(), builder);
        var message = webhook.render(DIGEST, UUID.randomUUID(), List.of(
                new NotificationCandidate(31, candidate("review", 31).offer(), Eligibility.Outcome.REVIEW_REQUIRED),
                new NotificationCandidate(32, candidate("emergency", 32).offer(), Eligibility.Outcome.EMERGENCY_ONLY)));
        assertThat(message.payload()).doesNotContainKeys("nonce", "enforce_nonce");
        assertThat(message.payload().get("content").toString()).contains("[Do weryfikacji] review", "[Tryb awaryjny] emergency");
        http.expect(requestTo("https://discard.test/webhook?thread_id=1&wait=true"))
                .andRespond(withSuccess("{\"id\":\"123\"}", MediaType.APPLICATION_JSON));
        assertThat(webhook.send(message).messageId()).isEqualTo("123");
        http.verify();
    }

    @Test
    void disabledTransportDoesNotReserveAnAttempt() {
        var notifications = new OfferNotifications(store, content, false, false);
        notifications.legacyFallback(candidate("eligible", 23).offer(), 23);
        notifications.pending();
        notifications.digest();
        verifyNoInteractions(store);
    }

    @ParameterizedTest
    @ValueSource(ints = {200, 204, 408, 500, 503})
    void ambiguousBotResultDoesNotFallBackToWebhook(int status) {
        var nonce = UUID.randomUUID();
        var items = List.of(candidate("one", 1));
        var message = discord.render(INSTANT, nonce, items);
        assertThat(message.payload()).containsEntry("enforce_nonce", true)
                .containsEntry("nonce", discord.render(INSTANT, nonce, items).payload().get("nonce"));
        assertThat(message.payload().get("nonce").toString()).hasSize(22);
        http.expect(requestTo(BOT_URL)).andExpect(header("Authorization", "Bot bot"))
                .andExpect(jsonPath("$.allowed_mentions.parse").isEmpty())
                .andExpect(jsonPath("$.components[0].components[0].custom_id").value("applied|https://jobs.test/1"))
                .andRespond(withStatus(HttpStatusCode.valueOf(status)).body("{}"));
        assertThat(discord.send(message).state()).isEqualTo(UNKNOWN);
        http.verify();
    }

    @Test
    void retriesOnlySafeTransportFailuresAndHonorsBothRateLimitHints() {
        var message = discord.render(LEGACY_FALLBACK, UUID.randomUUID(), List.of(candidate("one", 1)));
        assertThat(message.payload().get("content").toString()).contains("Rekomendacja awaryjna");
        http.expect(requestTo(BOT_URL)).andRespond(withException(new SocketTimeoutException()));
        http.expect(requestTo(BOT_URL)).andRespond(withException(new ConnectException()));
        http.expect(requestTo(BOT_URL)).andRespond(withStatus(HttpStatusCode.valueOf(429)).header("Retry-After", "3")
                .body("{\"retry_after\": 4.2}"));
        http.expect(requestTo(BOT_URL)).andRespond(withForbiddenRequest());
        assertThat(discord.send(message).state()).isEqualTo(UNKNOWN);
        assertThat(discord.send(message).state()).isEqualTo(RETRY_WAIT);
        assertThat(discord.send(message).cooldownSeconds()).isEqualTo(5);
        assertThat(discord.send(message).state()).isEqualTo(DEAD_LETTER);
        http.verify();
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
