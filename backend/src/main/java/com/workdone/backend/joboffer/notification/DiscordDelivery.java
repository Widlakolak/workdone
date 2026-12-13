package com.workdone.backend.joboffer.notification;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.workdone.backend.common.config.WorkDoneProperties;
import com.workdone.backend.common.util.OfferContentBuilder;
import com.workdone.backend.joboffer.storage.OfferStore.NotificationCandidate;
import com.workdone.backend.joboffer.storage.OfferStore.NotificationRoute;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.ConnectException;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.workdone.backend.joboffer.storage.OfferStore.NotificationRoute.*;

@Component
class DiscordDelivery {
    enum Transport { BOT, WEBHOOK }
    enum State { SENT, UNKNOWN, RETRY_WAIT, DEAD_LETTER }
    record Outcome(State state, String error, String messageId, long cooldownSeconds) {
        static Outcome failure(State state, String code) {
            return new Outcome(state, code, null, 0);
        }
    }
    record Message(Transport transport, Map<String, Object> payload, NotificationRoute route) {}

    private final WorkDoneProperties.Discord discord;
    private final RestClient client;
    private final OfferContentBuilder content;
    private final ObjectMapper json;

    DiscordDelivery(WorkDoneProperties properties, OfferContentBuilder content, ObjectMapper json,
                    @Qualifier("jobProviderRestClientBuilder") RestClient.Builder builder) {
        this.discord = properties.discord();
        this.content = content;
        this.json = json;
        // The shared Apache client disables automatic retries and redirects.
        this.client = builder.clone().build();
    }

    private WorkDoneProperties.Webhook channel(NotificationRoute route) {
        return route == DIGEST ? discord.digest() : discord.instant();
    }

    boolean enabled(NotificationRoute route) {
        return channel(route).enabled();
    }

    Message render(NotificationRoute route, UUID nonce, List<NotificationCandidate> items) {
        var payload = new HashMap<String, Object>();
        if (route == DIGEST) {
            payload.put("content", content.buildDigestMessage(items.stream().map(OfferNotifications::digestEntry).toList()));
        } else {
            var offer = items.getFirst().offer();
            String heading = route == LEGACY_FALLBACK ? "**Rekomendacja awaryjna z podsumowania**\n" : "";
            String body = OfferContentBuilder.shorten(heading + content.buildInstantMessage(offer), OfferContentBuilder.MESSAGE_LIMIT);
            payload.putAll(DiscordNotifier.instantPayload(body, offer));
        }
        payload.put("allowed_mentions", Map.of("parse", List.of()));
        if (present(discord.token()) && present(discord.channelId())) {
            byte[] bytes = ByteBuffer.allocate(16).putLong(nonce.getMostSignificantBits()).putLong(nonce.getLeastSignificantBits()).array();
            payload.put("nonce", Base64.getUrlEncoder().withoutPadding().encodeToString(bytes));
            payload.put("enforce_nonce", true);
            return new Message(Transport.BOT, payload, route);
        }
        return new Message(Transport.WEBHOOK, payload, route);
    }

    Outcome send(Message message) {
        if (message.payload().get("content").toString().length() > OfferContentBuilder.MESSAGE_LIMIT)
            return Outcome.failure(State.DEAD_LETTER, "CONTENT_TOO_LONG");
        RestClient.RequestBodySpec request;
        try {
            if (message.transport() == Transport.BOT) {
                request = client.post().uri("https://discord.com/api/v10/channels/{channel}/messages", discord.channelId())
                        .header("Authorization", "Bot " + discord.token());
            } else {
                String url = channel(message.route()).url();
                if (!present(url)) return Outcome.failure(State.DEAD_LETTER, "NO_ENDPOINT");
                URI target = UriComponentsBuilder.fromUri(URI.create(url)).replaceQueryParam("wait", true).build(true).toUri();
                request = client.post().uri(target);
            }
        } catch (IllegalArgumentException invalid) {
            return Outcome.failure(State.DEAD_LETTER, "INVALID_ENDPOINT");
        }
        try {
            return request.contentType(MediaType.APPLICATION_JSON).body(message.payload()).exchange((req, response) -> {
                int status = response.getStatusCode().value();
                if (status == 429) {
                    long delay = seconds(response.getHeaders().getFirst("Retry-After"));
                    try {
                        var body = json.readTree(response.getBody().readNBytes(65536));
                        delay = Math.max(delay, seconds(body.path("retry_after").asText()));
                    } catch (Exception ignored) {
                        // A broken error body does not invalidate an explicit rate limit.
                    }
                    return new Outcome(State.RETRY_WAIT, "HTTP_429", null, delay == 0 ? 60 : delay);
                }
                if (status >= 200 && status < 300) {
                    var body = json.readTree(response.getBody().readNBytes(65536));
                    var id = body == null ? null : body.path("id").asText();
                    if (id != null && id.matches("[1-9][0-9]{0,19}")) return new Outcome(State.SENT, null, id, 0);
                    return Outcome.failure(State.UNKNOWN, "NO_MESSAGE_ID");
                }
                return Outcome.failure(status >= 400 && status < 500 && status != 408 ? State.DEAD_LETTER : State.UNKNOWN,
                        "HTTP_" + status);
            });
        } catch (Exception error) {
            for (Throwable cause = error; cause != null; cause = cause.getCause()) {
                if (cause instanceof ConnectException || cause instanceof UnknownHostException)
                    return Outcome.failure(State.RETRY_WAIT, "CONNECT_FAILED");
            }
            return Outcome.failure(State.UNKNOWN, "UNCONFIRMED");
        }
    }

    private static long seconds(String value) {
        if (value == null) return 0;
        try {
            double seconds = Double.parseDouble(value);
            return Double.isFinite(seconds) && seconds > 0 ? (long) Math.ceil(Math.min(seconds, 31536000)) : 0;
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    private static boolean present(String value) {
        return value != null && !value.isBlank();
    }
}
