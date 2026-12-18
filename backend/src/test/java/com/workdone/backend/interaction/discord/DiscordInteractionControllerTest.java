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
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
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
    private static final String STATUS = DiscordInteractionService.STATUS_ACTION;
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
    void statusAcknowledgesPrivatelyBeforeReportAndEditsOriginalWithoutClaimingTheInteraction() throws Exception {
        var dedup = mock(DiscordInteractionDedupService.class);
        mvc = MockMvcBuilders.standaloneSetup(new DiscordInteractionController(service, dedup,
                Optional.empty(), replies, new ObjectMapper(), CLOCK, publicKey, OWNER, GUILD, CHANNEL)).build();
        var release = new CountDownLatch(1);
        when(service.handleCustomId(STATUS)).thenAnswer(call -> {
            assertThat(release.await(5, TimeUnit.SECONDS)).isTrue();
            return "Status WorkDone";
        });
        String trigger = statusAction("765", OWNER, GUILD, CHANNEL);

        mvc.perform(post(PATH).content(trigger)).andExpect(status().isUnauthorized());
        mvc.perform(signed(statusAction("765", "999", GUILD, CHANNEL), NOW)).andExpect(status().isForbidden());
        mvc.perform(signed(statusAction("765", OWNER, "999", CHANNEL), NOW)).andExpect(status().isForbidden());
        mvc.perform(signed(statusAction("765", OWNER, GUILD, "999"), NOW)).andExpect(status().isForbidden());
        mvc.perform(signed(trigger.replace("test-token", "!invalid"), NOW)).andExpect(status().isBadRequest());
        verifyNoInteractions(service, replies, dedup);

        try {
            mvc.perform(signed(trigger, NOW)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.type").value(5)).andExpect(jsonPath("$.data.flags").value(64));
            verifyNoInteractions(replies);
        } finally {
            release.countDown();
        }
        verify(replies, timeout(5000)).editOriginal("432", "test-token", reply("Status WorkDone"));
        verify(service).handleCustomId(STATUS);
        verifyNoMoreInteractions(service);
        verifyNoInteractions(dedup);
    }

    @Test
    void statusLimitsConcurrentReportsAndReleasesSlotsEvenIfReportAndReplyFail() throws Exception {
        var started = new CountDownLatch(4);
        var release = new CountDownLatch(1);
        when(service.handleCustomId(STATUS)).thenAnswer(call -> {
            started.countDown();
            assertThat(release.await(5, TimeUnit.SECONDS)).isTrue();
            throw new IllegalStateException("database unavailable");
        });
        var unavailable = reply("Raport jest chwilowo niedostępny.");
        doThrow(new IllegalStateException("edit failed")).when(replies).editOriginal("432", "test-token", unavailable);
        try {
            for (int id = 100; id < 104; id++) {
                mvc.perform(signed(statusAction(Integer.toString(id), OWNER, GUILD, CHANNEL), NOW))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.type").value(5));
            }
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
            mvc.perform(signed(statusAction("104", OWNER, GUILD, CHANNEL), NOW))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.type").value(4))
                    .andExpect(jsonPath("$.data.flags").value(64))
                    .andExpect(jsonPath("$.data.content").value("Trwa obsługa innych akcji. Spróbuj ponownie za chwilę."));
            verify(service, times(4)).handleCustomId(STATUS);
        } finally {
            release.countDown();
        }

        verify(replies, timeout(5000).times(4)).editOriginal("432", "test-token", unavailable);
        await().atMost(5, TimeUnit.SECONDS).untilAsserted(() ->
                mvc.perform(signed(statusAction("104", OWNER, GUILD, CHANNEL), NOW))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.type").value(5)));
        verify(replies, timeout(5000).times(5)).editOriginal("432", "test-token", unavailable);
    }

    @Test
    void justJoinLeadsRequiresOwnerAndControlChannelAndEditsThePrivateDeferredReply() throws Exception {
        String action = "config|just_join_leads";
        String trigger = """
                {"type":3,"id":"765","guild_id":"222","channel_id":"333","application_id":"432","token":"test-token",
                 "member":{"user":{"id":"111"}},"data":{"custom_id":"%s"}}
                """.formatted(action);
        var response = Map.<String, Object>of("content", "lead preview",
                "embeds", List.of(Map.of("title", "Java Backend Developer", "url", "https://justjoin.it/job-offer/java")),
                "allowed_mentions", Map.of("parse", List.of()));
        var started = new CountDownLatch(1);
        when(offers.read(action)).thenAnswer(call -> {
            started.countDown();
            return response;
        });

        mvc.perform(signed(trigger.replace("\"111\"", "\"999\""), NOW)).andExpect(status().isForbidden());
        mvc.perform(signed(trigger.replace("\"333\"", "\"444\""), NOW)).andExpect(status().isForbidden());
        verifyNoInteractions(offers, replies);

        mvc.perform(signed(trigger, NOW)).andExpect(status().isOk())
                .andExpect(jsonPath("$.type").value(5)).andExpect(jsonPath("$.data.flags").value(64));
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
        verify(replies, timeout(5000)).editOriginal("432", "test-token", response);
        verify(offers).read(action);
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
    void searchRequiresOwnerAndControlChannelAndReturnsBothStatusesPrivately() throws Exception {
        String search = DiscordInteractionService.SEARCH_ACTION;
        mvc.perform(signed(action("123", "999", GUILD, CHANNEL, search), NOW))
                .andExpect(status().isForbidden());
        mvc.perform(signed(action("123", OWNER, GUILD, "999", search), NOW))
                .andExpect(status().isForbidden());
        verifyNoInteractions(service);

        String message = "Przyjęto zlecenie cyklu ofert.\nZlecenie importu Gmail przyjęte.";
        when(service.requiresBackground(search)).thenReturn(true);
        when(service.acknowledgeSearch()).thenReturn(message);
        mvc.perform(signed(action("123", OWNER, GUILD, CHANNEL, search), NOW))
                .andExpect(status().isOk()).andExpect(jsonPath("$.type").value(4))
                .andExpect(jsonPath("$.data.flags").value(64))
                .andExpect(jsonPath("$.data.content").value(message));
        verify(service, timeout(5000)).handleBackgroundAction(search);
        verify(service).acknowledgeSearch();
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

    private static Map<String, Object> reply(String content) {
        return Map.of("content", content, "allowed_mentions", Map.of("parse", List.of()));
    }

    private static String statusAction(String id, String owner, String guild, String channel) {
        return """
                {"type":3,"id":"%s","guild_id":"%s","channel_id":"%s","application_id":"432","token":"test-token",
                 "member":{"user":{"id":"%s"}},"data":{"custom_id":"%s"}}
                """.formatted(id, guild, channel, owner, STATUS);
    }

    private static String action(String id, String owner, String guild, String channel, String action) {
        return """
                {"type":3,"id":"%s","guild_id":"%s","channel":{"id":"%s"},
                 "member":{"user":{"id":"%s"}},"data":{"custom_id":"%s"}}
                """.formatted(id, guild, channel, owner, action);
    }
}
