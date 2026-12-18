package com.workdone.backend.interaction.discord;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.bouncycastle.math.ec.rfc8032.Ed25519;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.concurrent.Semaphore;

@Slf4j
@RestController
@RequestMapping("/api/discord/interactions")
public class DiscordInteractionController {

    private static final int MAX_BODY_BYTES = 64 * 1024;
    private static final Duration MAX_AGE = Duration.ofMinutes(5);
    private static final Duration FUTURE_SKEW = Duration.ofSeconds(30);
    private static final HexFormat HEX = HexFormat.of();

    private final DiscordInteractionService interactionService;
    private final DiscordInteractionDedupService dedupService;
    private final Optional<DiscordOfferActions> offerActions;
    private final DiscordInteractionReplies replies;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final Ed25519.PublicPoint verificationKey;
    private final String ownerId;
    private final String guildId;
    private final String channelId;
    private final Semaphore backgroundSlot = new Semaphore(1);
    private final Semaphore deferredSlots = new Semaphore(4);
    private static final Map<String, Object> DEFERRED = Map.of("type", 5, "data", Map.of("flags", 64));

    public DiscordInteractionController(DiscordInteractionService interactionService,
            DiscordInteractionDedupService dedupService, Optional<DiscordOfferActions> offerActions,
            DiscordInteractionReplies replies, ObjectMapper objectMapper, Clock clock,
            @Value("${workdone.discord.public-key:}") String publicKey,
            @Value("${workdone.discord.owner-id:}") String ownerId,
            @Value("${workdone.discord.guild-id:}") String guildId,
            @Value("${workdone.discord.interaction-channel-id:}") String channelId) {
        this.interactionService = interactionService;
        this.dedupService = dedupService;
        this.offerActions = offerActions;
        this.replies = replies;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.verificationKey = parseVerificationKey(publicKey);
        this.ownerId = ownerId;
        this.guildId = guildId;
        this.channelId = channelId;
        if (verificationKey == null) {
            log.info("Discord callback disabled: no valid verification key configured.");
        } else if (!isId(ownerId) || !isId(guildId) || !isId(channelId)) {
            log.info("Discord actions disabled: owner, guild and channel must all be configured.");
        }
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> handleInteraction(
            @RequestHeader(value = "X-Signature-Ed25519", required = false) String signature,
            @RequestHeader(value = "X-Signature-Timestamp", required = false) String timestamp,
            HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (verificationKey == null || signature == null || !signature.matches("[0-9a-fA-F]{128}")
                || !isFresh(timestamp)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        byte[] body = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
        if (body.length > MAX_BODY_BYTES) {
            return ResponseEntity.status(413).build();
        }
        if (!verify(signature, timestamp, body)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        Interaction interaction;
        try {
            interaction = objectMapper.readValue(body, Interaction.class);
        } catch (IOException e) {
            return ResponseEntity.badRequest().build();
        }
        if (interaction == null) {
            return ResponseEntity.badRequest().build();
        }
        if (interaction.type() == 1) {
            return ResponseEntity.ok(Map.of("type", 1));
        }
        String action = interaction.data() == null ? null : interaction.data().path("custom_id").textValue();
        if ((interaction.type() != 3 && interaction.type() != 5) || !isId(interaction.id())
                || action == null || action.isBlank() || action.length() > 100) {
            return ResponseEntity.badRequest().build();
        }
        if (!isOwner(interaction)) return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        boolean controlChannel = channelId.equals(interaction.actualChannelId());
        var decision = interaction.type() == 3 ? DiscordOfferButtons.parse(action) : null;
        if (!controlChannel && (decision == null || !isId(interaction.messageId()))) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        var offers = offerActions.orElse(null);
        if (offers != null) {
            if (interaction.type() == 5 && DiscordOfferActions.isForm(action)) {
                return defer(interaction, timestamp, response, action,
                        () -> offers.submit(interaction.id(), action, interaction.data().path("components")));
            }
            if (interaction.type() == 3) {
                var modal = DiscordOfferActions.modal(action);
                if (modal != null) return ResponseEntity.ok(modal);
                if (decision != null) {
                    return defer(interaction, timestamp, response, action, () -> offers.decide(interaction.id(), decision,
                            interaction.messageId(), controlChannel ? null : interaction.actualChannelId()));
                }
                if (DiscordOfferActions.isRead(action)) {
                    return defer(interaction, timestamp, response, action, () -> offers.read(action));
                }
            }
        }
        if (interaction.type() != 3 || !controlChannel) return ResponseEntity.badRequest().build();
        if (DiscordInteractionService.STATUS_ACTION.equals(action)) {
            return defer(interaction, timestamp, response, action,
                    () -> message(interactionService.handleCustomId(action)));
        }
        if (!dedupService.markIfNew(interaction.id())) {
            return ResponseEntity.ok(ephemeral("Interaction already received or temporarily unavailable."));
        }

        if (interactionService.requiresBackground(action)) {
            return acknowledgeAndRun(action, response);
        }

        try {
            return ResponseEntity.ok(ephemeral(interactionService.handleCustomId(action)));
        } catch (RuntimeException e) {
            log.warn("Discord action failed ({})", e.getClass().getSimpleName());
            return ResponseEntity.ok(ephemeral("Action could not be completed."));
        }
    }

    private ResponseEntity<Map<String, Object>> acknowledgeAndRun(String action,
            HttpServletResponse response) throws IOException {
        if (!backgroundSlot.tryAcquire()) {
            return ResponseEntity.ok(ephemeral("A background action is in progress. Try again shortly."));
        }
        boolean started = false;
        try {
            response.setStatus(HttpServletResponse.SC_OK);
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            String acknowledgement = DiscordInteractionService.SEARCH_ACTION.equals(action)
                    ? interactionService.acknowledgeSearch()
                    : "Action accepted. Processing will continue in the background.";
            response.getOutputStream().write(objectMapper.writeValueAsBytes(
                    ephemeral(acknowledgement)));
            response.flushBuffer();
            Thread.ofVirtual().start(() -> {
                try {
                    log.info("Discord background action result: {}",
                            interactionService.handleBackgroundAction(action));
                } catch (RuntimeException e) {
                    log.warn("Discord background action failed ({})", e.getClass().getSimpleName());
                } finally {
                    backgroundSlot.release();
                }
            });
            started = true;
            return null;
        } finally {
            if (!started) {
                backgroundSlot.release();
            }
        }
    }

    private ResponseEntity<Map<String, Object>> defer(Interaction interaction, String timestamp,
            HttpServletResponse response, String action, Supplier<Map<String, Object>> work) throws IOException {
        boolean status = DiscordInteractionService.STATUS_ACTION.equals(action);
        if (!isId(interaction.applicationId()) || interaction.token() == null
                || !interaction.token().matches("[A-Za-z0-9._-]{1,512}")) {
            return ResponseEntity.badRequest().build();
        }
        if (!deferredSlots.tryAcquire()) {
            return ResponseEntity.ok(ephemeral(status ? "Trwa obsługa innych akcji. Spróbuj ponownie za chwilę."
                    : "Trwa obsługa innych ofert. Spróbuj ponownie za chwilę."));
        }
        boolean started = false;
        try {
            // Status is read-only and can be acknowledged without a database round trip.
            if (!status && !dedupService.markIfNew(interaction.id())) return ResponseEntity.ok(DEFERRED);
            response.setStatus(HttpServletResponse.SC_OK);
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.getOutputStream().write(objectMapper.writeValueAsBytes(DEFERRED));
            response.flushBuffer();
            var expires = Instant.ofEpochSecond(Long.parseLong(timestamp)).plus(Duration.ofMinutes(15));
            Thread.startVirtualThread(() -> {
                try {
                    Map<String, Object> message;
                    try {
                        message = work.get();
                    } catch (RuntimeException error) {
                        log.warn("Discord deferred action failed ({})", error.getClass().getSimpleName());
                        message = message(status ? "Raport jest chwilowo niedostępny."
                                : "Akcja jest chwilowo niedostępna. Spróbuj ponownie.");
                    }
                    if (message != null && clock.instant().isBefore(expires)) {
                        replies.editOriginal(interaction.applicationId(), interaction.token(), message);
                    }
                } catch (RuntimeException error) {
                    log.warn("Discord deferred response failed ({})", error.getClass().getSimpleName());
                } finally {
                    deferredSlots.release();
                }
            });
            started = true;
            return null;
        } finally {
            if (!started) deferredSlots.release();
        }
    }

    private boolean isOwner(Interaction interaction) {
        String channel = interaction.actualChannelId();
        return isId(ownerId) && isId(guildId) && isId(channelId) && isId(channel)
                && guildId.equals(interaction.guildId())
                && (interaction.channel() == null || channel.equals(interaction.channel().id()))
                && interaction.member() != null && interaction.member().user() != null
                && ownerId.equals(interaction.member().user().id());
    }

    private boolean isFresh(String timestamp) {
        if (timestamp == null || !timestamp.matches("[0-9]{1,12}")) {
            return false;
        }
        Instant signedAt = Instant.ofEpochSecond(Long.parseLong(timestamp));
        Instant now = clock.instant();
        return !signedAt.isBefore(now.minus(MAX_AGE)) && !signedAt.isAfter(now.plus(FUTURE_SKEW));
    }

    private boolean verify(String signature, String timestamp, byte[] body) {
        byte[] prefix = timestamp.getBytes(StandardCharsets.US_ASCII);
        byte[] message = new byte[prefix.length + body.length];
        System.arraycopy(prefix, 0, message, 0, prefix.length);
        System.arraycopy(body, 0, message, prefix.length, body.length);
        return Ed25519.verify(HEX.parseHex(signature), 0, verificationKey, message, 0, message.length);
    }

    private static Ed25519.PublicPoint parseVerificationKey(String publicKey) {
        if (!publicKey.matches("[0-9a-fA-F]{64}")) {
            return null;
        }
        return Ed25519.validatePublicKeyFullExport(HEX.parseHex(publicKey), 0);
    }

    private static boolean isId(String id) {
        return id != null && id.matches("[1-9][0-9]{0,19}");
    }

    private static Map<String, Object> ephemeral(String message) {
        var data = new java.util.HashMap<>(message(message));
        data.put("flags", 64);
        return Map.of("type", 4, "data", data);
    }

    private static Map<String, Object> message(String content) {
        return Map.of("content", content, "allowed_mentions", Map.of("parse", List.of()));
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Interaction(String id, int type, @JsonProperty("guild_id") String guildId,
            @JsonProperty("channel_id") String channelId, Identity channel, Member member, JsonNode data,
            @JsonProperty("application_id") String applicationId, String token, Identity message) {
        String actualChannelId() {
            return channelId != null ? channelId : channel == null ? null : channel.id();
        }

        String messageId() {
            return message == null ? null : message.id();
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Identity(String id) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Member(Identity user) {}

}
