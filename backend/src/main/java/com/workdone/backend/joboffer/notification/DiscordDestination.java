package com.workdone.backend.joboffer.notification;

import com.workdone.backend.common.config.WorkDoneProperties;
import com.workdone.backend.joboffer.storage.OfferStore.NotificationRoute;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;

import static com.workdone.backend.joboffer.storage.OfferStore.NotificationRoute.DIGEST;

@Component
public class DiscordDestination {
    public enum Kind { GLOBAL_INSTANT, GLOBAL_DIGEST, PROFILE_CHANNEL }
    public record Target(Kind kind, String channelId, String binding) {}
    record Endpoint(DiscordDelivery.Transport transport, String address) {}

    private final WorkDoneProperties.Discord discord;

    public DiscordDestination(WorkDoneProperties properties) {
        this.discord = properties.discord();
    }

    private WorkDoneProperties.Webhook global(NotificationRoute route) {
        return route == DIGEST ? discord.digest() : discord.instant();
    }

    public boolean globalEnabled(NotificationRoute route) {
        return global(route).enabled();
    }

    String token() { return discord.token(); }

    Endpoint endpoint(NotificationRoute route, String profileChannel) {
        if (profileChannel != null) return new Endpoint(DiscordDelivery.Transport.BOT, profileChannel);
        if (present(token()) && present(discord.channelId())) {
            return new Endpoint(DiscordDelivery.Transport.BOT, discord.channelId());
        }
        return new Endpoint(DiscordDelivery.Transport.WEBHOOK, Objects.toString(global(route).url(), ""));
    }

    public Target snapshot(NotificationRoute route, String profileChannel) {
        var endpoint = endpoint(route, profileChannel);
        var kind = profileChannel != null ? Kind.PROFILE_CHANNEL : route == DIGEST ? Kind.GLOBAL_DIGEST : Kind.GLOBAL_INSTANT;
        // A webhook address contains a credential. Persist only its fingerprint.
        try {
            var bytes = (endpoint.transport().name() + "\n" + endpoint.address()).getBytes(StandardCharsets.UTF_8);
            var binding = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
            String channelId = endpoint.transport() == DiscordDelivery.Transport.BOT
                    && endpoint.address().matches("[1-9][0-9]{0,19}") ? endpoint.address() : null;
            return new Target(kind, channelId, binding);
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("Cannot fingerprint Discord destination", error);
        }
    }

    static boolean present(String value) {
        return value != null && !value.isBlank();
    }
}
