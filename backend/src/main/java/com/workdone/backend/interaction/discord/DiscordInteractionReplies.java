package com.workdone.backend.interaction.discord;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.Map;

@Component
class DiscordInteractionReplies {
    private final RestClient client;

    DiscordInteractionReplies(@Qualifier("jobProviderRestClientBuilder") RestClient.Builder builder) {
        this.client = builder.clone().build();
    }

    void editOriginal(String applicationId, String token, Map<String, Object> message) {
        client.patch().uri("https://discord.com/api/v10/webhooks/{application}/{token}/messages/@original",
                        applicationId, token)
                .contentType(MediaType.APPLICATION_JSON).body(message).retrieve().toBodilessEntity();
    }
}
