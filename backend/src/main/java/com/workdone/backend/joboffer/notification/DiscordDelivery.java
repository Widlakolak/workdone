package com.workdone.backend.joboffer.notification;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectWriter;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.workdone.backend.common.util.OfferContentBuilder;
import com.workdone.backend.interaction.discord.DiscordOfferButtons;
import com.workdone.backend.configuration.SearchProfile.Key;
import com.workdone.backend.joboffer.notification.DiscordDestination.Endpoint;
import com.workdone.backend.joboffer.notification.DiscordDestination.Target;
import com.workdone.backend.joboffer.storage.OfferStore.NotificationCandidate;
import com.workdone.backend.joboffer.storage.OfferStore.NotificationRoute;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.io.entity.ByteArrayEntity;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;

import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static com.workdone.backend.joboffer.notification.DiscordDestination.Kind.PROFILE_CHANNEL;
import static com.workdone.backend.joboffer.notification.DiscordDestination.present;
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
    record Message(Endpoint endpoint, Map<String, Object> payload) {
        Transport transport() { return endpoint.transport(); }
    }

    private final DiscordDestination destinations;
    static final int HTTP_BUDGET_SECONDS = 25;
    private final CloseableHttpClient client;
    private final OfferContentBuilder content;
    private final ObjectMapper json;
    private final ObjectWriter canonicalJson;

    DiscordDelivery(DiscordDestination destinations, OfferContentBuilder content, ObjectMapper json,
                    @Qualifier("jobProviderHttpClient") CloseableHttpClient client) {
        this.destinations = destinations;
        this.content = content;
        this.json = json;
        // The shared Apache client disables automatic retries and redirects.
        this.client = client;
        this.canonicalJson = json.writer().with(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
    }

    boolean enabled(NotificationRoute route, Target target) {
        return target != null && target.kind() == PROFILE_CHANNEL || destinations.globalEnabled(route);
    }

    boolean matches(NotificationRoute route, Target target) {
        return target == null || target.equals(destinations.snapshot(route, profileChannel(target)));
    }

    private static String profileChannel(Target target) {
        return target != null && target.kind() == PROFILE_CHANNEL ? target.channelId() : null;
    }

    Message render(NotificationRoute route, UUID nonce, List<NotificationCandidate> items) {
        return render(route, nonce, items, null, null);
    }

    Message render(NotificationRoute route, UUID nonce, List<NotificationCandidate> items, Target target, Key profile) {
        return render(route, nonce, items, target, profile, false);
    }

    Message render(NotificationRoute route, UUID nonce, List<NotificationCandidate> items, Target target,
                   Key profile, boolean legacyButtons) {
        return render(route, nonce, items, target, profile, legacyButtons, null);
    }

    Message render(NotificationRoute route, UUID nonce, List<NotificationCandidate> items, Target target,
                   Key profile, boolean legacyButtons, String lead) {
        var endpoint = destinations.endpoint(route, profileChannel(target));
        var payload = new HashMap<String, Object>();
        boolean bot = endpoint.transport() == Transport.BOT;
        if (lead != null) {
            payload.put("content", lead);
        } else if (route == DIGEST) {
            String header = OfferNotifications.digestHeader(profile);
            var text = new StringBuilder(header);
            var rows = new java.util.ArrayList<Map<String, Object>>();
            for (var item : items) {
                String prefix = items.size() <= 5 ? (rows.size() + 1) + ". " : "";
                text.append(prefix).append(content.render(OfferNotifications.digestEntry(item), header + prefix,
                        item.cv(), item.evidence(), true, bot && !prefix.isEmpty()));
                if (!prefix.isEmpty()) rows.add(actions(item, prefix));
            }
            if (bot && !rows.isEmpty()) payload.put("components", rows);
            payload.put("content", text.toString());
        } else {
            var item = items.getFirst();
            var offer = item.offer();
            String heading = route == LEGACY_FALLBACK ? "**Rekomendacja awaryjna z podsumowania**\n" : "";
            String prefix = OfferNotifications.profileLabel(profile) + heading;
            String body = prefix + content.render(OfferNotifications.digestEntry(item), prefix, item.cv(), item.evidence(), false,
                    bot && !legacyButtons);
            payload.put("content", body);
            if (legacyButtons) {
                String url = OfferContentBuilder.link(offer.sourceUrl());
                String legacyTarget = !url.isEmpty() && url.length() <= 92 ? url : "id:" + offer.id();
                payload.put("components", List.of(Map.of("type", 1, "components", List.of(
                        Map.of("type", 2, "style", 3, "label", "Aplikowano", "custom_id", "applied|" + legacyTarget),
                        Map.of("type", 2, "style", 4, "label", "Odrzuć", "custom_id", "reject|" + legacyTarget)))));
            } else if (bot) {
                payload.put("components", List.of(actions(item, "")));
            }
        }
        payload.put("allowed_mentions", Map.of("parse", List.of()));
        if (endpoint.transport() == Transport.BOT) {
            byte[] bytes = ByteBuffer.allocate(16).putLong(nonce.getMostSignificantBits()).putLong(nonce.getLeastSignificantBits()).array();
            payload.put("nonce", Base64.getUrlEncoder().withoutPadding().encodeToString(bytes));
            payload.put("enforce_nonce", true);
        }
        return new Message(endpoint, payload);
    }

    private static Map<String, Object> actions(NotificationCandidate item, String prefix) {
        return DiscordOfferButtons.actions(UUID.fromString(item.offer().id()), item.revisionId(),
                OfferContentBuilder.link(item.offer().sourceUrl()), prefix);
    }

    String fingerprint(Message message, List<NotificationCandidate> items) {
        var members = items.stream().map(item -> List.of(item.offer().id(), item.revisionId())).toList();
        var destination = message.transport() == Transport.BOT
                ? List.of(message.endpoint().address(), Objects.toString(destinations.token(), ""))
                : List.of(message.endpoint().address());
        // Store only a digest of the destination, exact JSON and ordered offer revisions.
        try {
            var bytes = canonicalJson.writeValueAsBytes(List.of(message.transport(), destination, message.payload(), members));
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (JsonProcessingException | NoSuchAlgorithmException error) {
            throw new IllegalStateException("Cannot fingerprint Discord message", error);
        }
    }

    static long deadline() {
        return System.nanoTime() + TimeUnit.SECONDS.toNanos(HTTP_BUDGET_SECONDS);
    }

    Outcome send(Message message, long deadline, BooleanSupplier canSend) {
        if (message.payload().get("content").toString().length() > OfferContentBuilder.MESSAGE_LIMIT)
            return Outcome.failure(State.DEAD_LETTER, "CONTENT_TOO_LONG");
        HttpPost request;
        try {
            if (message.transport() == Transport.BOT) {
                if (!present(destinations.token())) return Outcome.failure(State.DEAD_LETTER, "NO_ENDPOINT");
                var target = UriComponentsBuilder.fromUriString("https://discord.com/api/v10/channels/{channel}/messages")
                        .buildAndExpand(message.endpoint().address()).encode().toUri();
                request = new HttpPost(target);
                request.setHeader("Authorization", "Bot " + destinations.token());
            } else {
                String url = message.endpoint().address();
                if (!present(url)) return Outcome.failure(State.DEAD_LETTER, "NO_ENDPOINT");
                URI target = UriComponentsBuilder.fromUri(URI.create(url)).replaceQueryParam("wait", true).build(true).toUri();
                request = new HttpPost(target);
            }
            request.setEntity(new ByteArrayEntity(canonicalJson.writeValueAsBytes(message.payload()), ContentType.APPLICATION_JSON));
        } catch (IllegalArgumentException | JsonProcessingException invalid) {
            return Outcome.failure(State.DEAD_LETTER, "INVALID_REQUEST");
        }

        if (deadline - System.nanoTime() <= 0) return Outcome.failure(State.RETRY_WAIT, "HTTP_NOT_STARTED");
        var confirmed = new AtomicReference<Outcome>();
        var task = new FutureTask<>(() -> {
            // Check the database from the sending thread, after the SENDING transaction commits.
            if (!canSend.getAsBoolean() || deadline - System.nanoTime() <= 0)
                return Outcome.failure(State.RETRY_WAIT, "HTTP_NOT_STARTED");
            return client.execute(request, response -> {
                var outcome = response(response, confirmed);
                confirmed.set(outcome);
                return outcome;
            });
        });
        Thread.startVirtualThread(task);
        try {
            return task.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
        } catch (TimeoutException | InterruptedException error) {
            // Cancel Apache's actual exchange as well as the wait. This bounds slow
            // streaming bodies, pool waits and connection setup under one deadline.
            request.cancel();
            task.cancel(true);
            if (error instanceof InterruptedException) Thread.currentThread().interrupt();
            var outcome = confirmed.get();
            return outcome == null ? Outcome.failure(State.UNKNOWN, "HTTP_DEADLINE") : outcome;
        } catch (ExecutionException error) {
            if (error.getCause() instanceof Error fatal) throw fatal;
            var outcome = confirmed.get();
            if (outcome != null) return outcome;
            if (error.getCause() instanceof ConnectException || error.getCause() instanceof UnknownHostException)
                return Outcome.failure(State.RETRY_WAIT, "CONNECT_FAILED");
            return Outcome.failure(State.UNKNOWN, "UNCONFIRMED");
        }
    }

    private Outcome response(ClassicHttpResponse response, AtomicReference<Outcome> confirmed) throws IOException {
        int status = response.getCode();
        if (status == 429) {
            var header = response.getFirstHeader("Retry-After");
            long delay = header == null ? 0 : seconds(header.getValue());
            confirmed.set(rateLimit(delay));
            try {
                var body = readBody(response);
                if (body != null) delay = Math.max(delay, seconds(body.path("retry_after").asText()));
            } catch (IOException ignored) {
                // A broken error body does not invalidate an explicit rate limit.
            }
            return rateLimit(delay);
        }
        if (status >= 200 && status < 300) {
            var body = readBody(response);
            var id = body == null ? null : body.path("id").asText();
            if (id != null && id.matches("[1-9][0-9]{0,19}")) return new Outcome(State.SENT, null, id, 0);
            return Outcome.failure(State.UNKNOWN, "NO_MESSAGE_ID");
        }
        return Outcome.failure(status >= 400 && status < 500 && status != 408 ? State.DEAD_LETTER : State.UNKNOWN,
                "HTTP_" + status);
    }

    private JsonNode readBody(ClassicHttpResponse response) throws IOException {
        return response.getEntity() == null ? null : json.readTree(response.getEntity().getContent().readNBytes(65536));
    }

    private static Outcome rateLimit(long seconds) {
        return new Outcome(State.RETRY_WAIT, "HTTP_429", null, seconds == 0 ? 60 : seconds);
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

}
