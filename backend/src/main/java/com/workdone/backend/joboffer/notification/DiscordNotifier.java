package com.workdone.backend.joboffer.notification;

import com.workdone.backend.common.config.WorkDoneProperties;
import com.workdone.backend.common.util.OfferContentBuilder;
import com.workdone.backend.common.model.JobOfferRecord;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.regex.Pattern;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/**
 * Serwis od powiadomień. 
 * Wykorzystuje Bot API dla interaktywnych paneli i Webhooki jako fallback.
 */
@Slf4j
@Component
public class DiscordNotifier {

    private static final Duration AI_ALERT_COOLDOWN = Duration.ofMinutes(15);
    private static final Pattern OFFER_ERROR_PATTERN = Pattern.compile("offer '.*?', error:");
    private static final Pattern NUMERIC_PATTERN = Pattern.compile("\\b\\d+(?:\\.\\d+)?(?:ms|s)?\\b");

    private final WorkDoneProperties properties;
    private final OfferContentBuilder contentBuilder;

    private final RestClient client;
    private final ConcurrentMap<String, Instant> aiAlertCooldowns = new ConcurrentHashMap<>();

    public DiscordNotifier(WorkDoneProperties properties, OfferContentBuilder contentBuilder,
            @Qualifier("workDoneRestClientBuilder") RestClient.Builder builder) {
        this.properties = properties;
        this.contentBuilder = contentBuilder;
        this.client = builder.clone().build();
    }

    public void sendInstant(JobOfferRecord offer, BooleanSupplier permitSend) {
        sendRecommendation(offer, permitSend, "");
    }

    public void sendLegacyFallback(JobOfferRecord offer, BooleanSupplier permitSend) {
        sendRecommendation(offer, permitSend, "**Rekomendacja awaryjna z podsumowania**\n");
    }

    private void sendRecommendation(JobOfferRecord offer, BooleanSupplier permitSend, String heading) {
        if (!properties.discord().instant().enabled()) return;
        String content = heading + contentBuilder.buildInstantMessage(offer);
        if (permitSend.getAsBoolean()) {
            postMessage(properties.discord().instant().url(), instantPayload(content, offer));
        }
    }

    public boolean sendDigest(List<JobOfferRecord> offers, Predicate<JobOfferRecord> permitSend) {
        if (!properties.discord().digest().enabled()) return false;
        var included = offers.stream()
                .sorted(Comparator.comparing(JobOfferRecord::priorityScore, Comparator.nullsFirst(Comparator.naturalOrder())).reversed())
                .limit(20).filter(permitSend).toList();
        if (included.isEmpty()) return false;
        return postMessage(properties.discord().digest().url(), Map.of("content", contentBuilder.buildDigestMessage(included)));
    }

    public void sendAiAlert(String message) {
        if (!properties.discord().instant().enabled()) return;
        if (!shouldSendAiAlert(message)) {
            log.info("⏱️ Pomijam powtarzający się alert AI (cooldown): {}", normalizeAiAlertMessage(message));
            return;
        }
        postMessage(properties.discord().instant().url(), Map.of("content", "⚠️ **System Alert:** " + message));
    }

    public boolean sendControlPanel() {
        if (!properties.discord().instant().enabled()) return false;
        Map<String, Object> payload = Map.of(
                "content", "🎮 **WorkDone Master Control Panel**",
                "components", List.of(
                        Map.of("type", 1, "components", List.of(
                                Map.of("type", 2, "style", 1, "label", "📊 Status", "custom_id", "config|status"),
                                Map.of("type", 2, "style", 1, "label", "⏳ Do decyzji", "custom_id", "config|pending"),
                                Map.of("type", 2, "style", 3, "label", "🚀 Szukaj Ofert", "custom_id", "config|run_ingestion"),
                                Map.of("type", 2, "style", 2, "label", "❓ Pomoc", "custom_id", "config|help")
                        )),
                        Map.of("type", 1, "components", List.of(
                                Map.of("type", 2, "style", 1, "label", "📄 Skille z CV", "custom_id", "config|use_cv_skills"),
                                Map.of("type", 2, "style", 4, "label", "🔄 Odśwież CV", "custom_id", "config|refresh_cv")
                        )),
                        Map.of("type", 1, "components", List.of(
                                Map.of("type", 2, "style", 2, "label", "Lokalne 70", "custom_id", "config|semantic|70"),
                                Map.of("type", 2, "style", 2, "label", "Lokalne 80", "custom_id", "config|semantic|80"),
                                Map.of("type", 2, "style", 2, "label", "Lokalne 90", "custom_id", "config|semantic|90")
                        )),
                        Map.of("type", 1, "components", List.of(
                                Map.of("type", 2, "style", 2, "label", "⚡ Instant 90", "custom_id", "config|instant|90"),
                                Map.of("type", 2, "style", 2, "label", "⚡ Instant 95", "custom_id", "config|instant|95"),
                                Map.of("type", 2, "style", 2, "label", "⚡ Instant 100", "custom_id", "config|instant|100")
                        )),
                        Map.of("type", 1, "components", List.of(
                                Map.of("type", 2, "style", 2, "label", "📊 Digest 60", "custom_id", "config|digest|60"),
                                Map.of("type", 2, "style", 2, "label", "📊 Digest 65", "custom_id", "config|digest|65"),
                                Map.of("type", 2, "style", 2, "label", "📊 Digest 70", "custom_id", "config|digest|70")
                        ))
                )
        );
        return postMessage(properties.discord().instant().url(), payload);
    }

    private boolean postMessage(String webhookUrl, Map<String, Object> message) {
        var payload = new HashMap<>(message);
        payload.put("allowed_mentions", Map.of("parse", List.of()));
        String token = properties.discord().token();
        String channelId = properties.discord().channelId();
        
        if (!isBlank(token) && !isBlank(channelId)) {
            try {
                client.post()
                        .uri("https://discord.com/api/v10/channels/" + channelId + "/messages")
                        .header("Authorization", "Bot " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(payload)
                        .retrieve()
                        .toBodilessEntity();
                log.info("✅ Wiadomość wysłana przez Bot API (Channel ID: {}).", channelId);
                return true;
            } catch (Exception ex) {
                log.warn("Discord Bot API request failed ({})", ex.getClass().getSimpleName());
            }
        }
        
        // Fallback na Webhook
        if (!isBlank(webhookUrl)) {
            try {
                client.post()
                        .uri(webhookUrl)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(payload)
                        .retrieve()
                        .toBodilessEntity();
                log.info("✅ Wiadomość wysłana przez Webhook (fallback).");
                return true;
            } catch (Exception ex) {
                log.warn("Discord webhook request failed ({})", ex.getClass().getSimpleName());
            }
        }
        return false;
    }

    static Map<String, Object> instantPayload(String content, JobOfferRecord offer) {
        String decisionTarget = offer.sourceUrl();
        if (decisionTarget == null || decisionTarget.length() > 92) {
            if (offer.id() == null) return Map.of("content", content);
            decisionTarget = "id:" + offer.id();
        }
        return Map.of(
                "content", content,
                "components", List.of(
                        Map.of("type", 1, "components", List.of(
                                Map.of("type", 2, "style", 3, "label", "Aplikowano", "custom_id", "applied|" + decisionTarget),
                                Map.of("type", 2, "style", 4, "label", "Odrzuć", "custom_id", "reject|" + decisionTarget)
                        ))
                )
        );
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private boolean shouldSendAiAlert(String message) {
        String normalized = normalizeAiAlertMessage(message);
        Instant now = Instant.now();
        Instant previous = aiAlertCooldowns.put(normalized, now);
        if (previous == null) {
            return true;
        }
        if (Duration.between(previous, now).compareTo(AI_ALERT_COOLDOWN) >= 0) {
            return true;
        }
        aiAlertCooldowns.put(normalized, previous);
        return false;
    }

    private String normalizeAiAlertMessage(String message) {
        if (message == null || message.isBlank()) {
            return "empty";
        }
        String normalized = OFFER_ERROR_PATTERN.matcher(message).replaceAll("offer '<hidden>', error:");
        normalized = NUMERIC_PATTERN.matcher(normalized).replaceAll("<n>");
        return normalized.trim();
    }
}
