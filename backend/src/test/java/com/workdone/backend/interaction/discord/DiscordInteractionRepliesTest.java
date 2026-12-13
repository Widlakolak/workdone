package com.workdone.backend.interaction.discord;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;

import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class DiscordInteractionRepliesTest {
    @Test
    void editsTheOriginalPrivateResponseViaInteractionWebhook() {
        var builder = RestClient.builder();
        var discord = MockRestServiceServer.bindTo(builder).build();
        discord.expect(requestTo("https://discord.com/api/v10/webhooks/432/test-token/messages/@original"))
                .andExpect(method(HttpMethod.PATCH))
                .andExpect(jsonPath("$.content").value("Zapisano ofertę"))
                .andExpect(jsonPath("$.allowed_mentions.parse").isEmpty())
                .andRespond(withSuccess());
        new DiscordInteractionReplies(builder).editOriginal("432", "test-token", Map.of(
                "content", "Zapisano ofertę", "allowed_mentions", Map.of("parse", List.of())));
        discord.verify();
    }
}
