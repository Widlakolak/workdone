package com.workdone.backend.interaction.discord;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class DiscordInteractionControllerTest {

    private static final String PATH = "/api/discord/interactions";
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final String OWNER = "111";
    private static final String GUILD = "222";
    private static final String CHANNEL = "333";
    private static final String ACTION = "config|semantic|70";
    private static final String PING = "{ \"type\": 1, \"extra\": \"zażółć\" }";

    private final DiscordInteractionService service = mock(DiscordInteractionService.class);
    private final DiscordOfferActions offers = mock(DiscordOfferActions.class);
    private final DiscordInteractionReplies replies = mock(DiscordInteractionReplies.class);
    private KeyPair keyPair;
    private String publicKey;
    private MockMvc mvc;

    @BeforeEach
    void setUp() throws Exception {
        keyPair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        byte[] encoded = keyPair.getPublic().getEncoded();
        publicKey = HexFormat.of().formatHex(encoded, encoded.length - 32, encoded.length);
        mvc = callback(publicKey, OWNER, GUILD, CHANNEL);
    }

    @Test
    void validPingUsesExactBytesAndRequiresNoOwnerScope() throws Exception {
        callback(publicKey, "", "", "").perform(signed(PING, NOW))
                .andExpect(status().isOk()).andExpect(jsonPath("$.type").value(1));
        mvc.perform(signed(PING, NOW).content(PING.stripTrailing() + "\n"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(service);
    }

    @Test
    void disabledOrInvalidVerifierAndMissingSignatureFailClosed() throws Exception {
        for (String key : new String[] {"", "invalid-key", "00".repeat(32)}) {
            callback(key, OWNER, GUILD, CHANNEL).perform(signed(PING, NOW))
                    .andExpect(status().isUnauthorized());
        }
        mvc.perform(post(PATH).content(PING)).andExpect(status().isUnauthorized());
        verifyNoInteractions(service);
    }

    @Test
    void timestampAndSignatureAreRequiredAndValidated() throws Exception {
        mvc.perform(signed(PING, NOW.minusSeconds(301))).andExpect(status().isUnauthorized());
        mvc.perform(signed(PING, NOW.plusSeconds(31))).andExpect(status().isUnauthorized());
        mvc.perform(signed(PING, "not-a-timestamp")).andExpect(status().isUnauthorized());
        mvc.perform(post(PATH).content(PING).header("X-Signature-Ed25519", "bad")
                        .header("X-Signature-Timestamp", NOW.getEpochSecond()))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(service);
    }

    @Test
    void malformedPayloadOrMissingActionIdHasNoSideEffects() throws Exception {
        mvc.perform(signed("{", NOW)).andExpect(status().isBadRequest());
        mvc.perform(signed(action("null", OWNER, GUILD, CHANNEL, ACTION), NOW))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @Test
    void ownerGuildAndChannelAreAllRequiredBeforeClaimingId() throws Exception {
        String id = "765";
        when(service.handleCustomId(ACTION)).thenReturn("updated");
        mvc.perform(signed(action(id, "999", GUILD, CHANNEL, ACTION), NOW)).andExpect(status().isForbidden());
        mvc.perform(signed(action(id, OWNER, "999", CHANNEL, ACTION), NOW)).andExpect(status().isForbidden());
        mvc.perform(signed(action(id, OWNER, GUILD, "999", ACTION), NOW)).andExpect(status().isForbidden());
        callback(publicKey, "", GUILD, CHANNEL)
                .perform(signed(action(id, OWNER, GUILD, CHANNEL, ACTION), NOW)).andExpect(status().isForbidden());
        verifyNoInteractions(service);

        mvc.perform(signed(action(id, OWNER, GUILD, CHANNEL, ACTION), NOW))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.content").value("updated"));
        mvc.perform(signed(action(id, OWNER, GUILD, CHANNEL, ACTION), NOW))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.content")
                        .value("Interaction already received or temporarily unavailable."));
        verify(service, times(1)).handleCustomId(ACTION);
    }

    @Test
    void statusIsPrivateAndRepliesWithoutClaimingAnInteractionOrSendingAFollowup() throws Exception {
        String action = DiscordInteractionService.STATUS_ACTION;
        var dedup = mock(DiscordInteractionDedupService.class);
        mvc = MockMvcBuilders.standaloneSetup(new DiscordInteractionController(service, dedup,
                Optional.of(offers), replies, new ObjectMapper(), CLOCK, publicKey, OWNER, GUILD, CHANNEL)).build();
        when(service.handleCustomId(action)).thenReturn("Status WorkDone");

        mvc.perform(signed(action("765", "999", GUILD, CHANNEL, action), NOW)).andExpect(status().isForbidden());
        mvc.perform(signed(action("765", OWNER, "999", CHANNEL, action), NOW)).andExpect(status().isForbidden());
        mvc.perform(signed(action("765", OWNER, GUILD, "999", action), NOW)).andExpect(status().isForbidden());
        verifyNoInteractions(service);

        mvc.perform(signed(action("765", OWNER, GUILD, CHANNEL, action), NOW))
                .andExpect(status().isOk()).andExpect(jsonPath("$.type").value(4))
                .andExpect(jsonPath("$.data.flags").value(64))
                .andExpect(jsonPath("$.data.allowed_mentions.parse").isEmpty())
                .andExpect(jsonPath("$.data.content").value("Status WorkDone"));
        verify(service).handleCustomId(action);
        verifyNoMoreInteractions(service);
        verifyNoInteractions(dedup, offers, replies);
    }

    @Test
    void concurrentDuplicateCallbacksExecuteOneAction() throws Exception {
        when(service.handleCustomId(ACTION)).thenReturn("updated");
        var start = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var results = IntStream.range(0, 16).mapToObj(index -> workers.submit(() -> {
                start.await();
                mvc.perform(signed(action("123", OWNER, GUILD, CHANNEL, ACTION), NOW))
                        .andExpect(status().isOk());
                return null;
            })).toList();
            start.countDown();
            for (var result : results) {
                result.get(10, TimeUnit.SECONDS);
            }
        }
        verify(service, times(1)).handleCustomId(ACTION);
    }

    @Test
    void validLongActionReturnsEphemeralAcknowledgementAndRunsInBackground() throws Exception {
        String refresh = "config|refresh_cv";
        var started = new CountDownLatch(1);
        when(service.requiresBackground(refresh)).thenReturn(true);
        when(service.handleBackgroundAction(refresh)).thenAnswer(invocation -> {
            started.countDown();
            return true;
        });

        mvc.perform(signed(action("123", OWNER, GUILD, CHANNEL, refresh), NOW))
                .andExpect(status().isOk()).andExpect(jsonPath("$.type").value(4))
                .andExpect(jsonPath("$.data.flags").value(64));
        org.assertj.core.api.Assertions.assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
        verify(service).handleBackgroundAction(refresh);
        verify(service, never()).handleCustomId(refresh);
    }

    @Test
    void modalRequiresSignedOwnerAndControlChannel() throws Exception {
        String trigger = action("123", OWNER, GUILD, CHANNEL, "offer|import");
        mvc.perform(post(PATH).content(trigger)).andExpect(status().isUnauthorized());
        mvc.perform(signed(action("123", "999", GUILD, CHANNEL, "offer|import"), NOW))
                .andExpect(status().isForbidden());
        mvc.perform(signed(action("123", OWNER, GUILD, "999", "offer|import"), NOW))
                .andExpect(status().isForbidden());
        mvc.perform(signed(trigger, NOW)).andExpect(status().isOk())
                .andExpect(jsonPath("$.type").value(9))
                .andExpect(jsonPath("$.data.components[1].component.max_length").value(4000));
        verifyNoInteractions(offers, replies);
    }

    @Test
    void signedSubmissionAcknowledgesBeforeWorkAndEditsOriginalOnce() throws Exception {
        var release = new CountDownLatch(1);
        var finished = new CountDownLatch(1);
        var result = Map.<String, Object>of("content", "Szkic zapisany");
        when(offers.submit(eq("124"), eq("offer|submit"), any())).thenAnswer(call -> {
            release.await(5, TimeUnit.SECONDS);
            return result;
        });
        doAnswer(call -> {
            finished.countDown();
            return null;
        }).when(replies).editOriginal("432", "test-token", result);
        String submission = """
                {"type":5,"id":"124","guild_id":"222","channel_id":"333","application_id":"432","token":"test-token",
                 "member":{"user":{"id":"111"}},"data":{"custom_id":"offer|submit","components":[]}}
                """;
        mvc.perform(signed(submission.replace("111", "999"), NOW)).andExpect(status().isForbidden());
        mvc.perform(signed(submission.replace("333", "444"), NOW)).andExpect(status().isForbidden());
        mvc.perform(signed(submission, NOW).content(submission.replace("111", "999"))).andExpect(status().isUnauthorized());
        verifyNoInteractions(offers, replies);
        try {
            for (int attempt = 0; attempt < 2; attempt++) {
                mvc.perform(signed(submission, NOW)).andExpect(status().isOk())
                        .andExpect(jsonPath("$.type").value(5)).andExpect(jsonPath("$.data.flags").value(64));
            }
            verifyNoInteractions(replies);
        } finally {
            release.countDown();
        }
        org.assertj.core.api.Assertions.assertThat(finished.await(5, TimeUnit.SECONDS)).isTrue();
        verify(offers, times(1)).submit(eq("124"), eq("offer|submit"), any());
        verify(replies, times(1)).editOriginal("432", "test-token", result);
    }

    private MockMvc callback(String key, String owner, String guild, String channel) {
        return MockMvcBuilders.standaloneSetup(new DiscordInteractionController(service,
                new DiscordInteractionDedupService(CLOCK), Optional.of(offers), replies,
                new ObjectMapper(), CLOCK, key, owner, guild, channel))
                .build();
    }

    private MockHttpServletRequestBuilder signed(String json, Instant time) throws Exception {
        return signed(json, Long.toString(time.getEpochSecond()));
    }

    private MockHttpServletRequestBuilder signed(String json, String timestamp) throws Exception {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        var signer = Signature.getInstance("Ed25519");
        signer.initSign(keyPair.getPrivate());
        signer.update(timestamp.getBytes(StandardCharsets.US_ASCII));
        signer.update(bytes);
        return post(PATH).contentType(MediaType.APPLICATION_JSON).content(bytes)
                .header("X-Signature-Ed25519", HexFormat.of().formatHex(signer.sign()))
                .header("X-Signature-Timestamp", timestamp);
    }

    private static String action(String id, String owner, String guild, String channel, String action) {
        return """
                {"type":3,"id":"%s","guild_id":"%s","channel":{"id":"%s"},
                 "member":{"user":{"id":"%s"}},"data":{"custom_id":"%s"}}
                """.formatted(id, guild, channel, owner, action);
    }
}
