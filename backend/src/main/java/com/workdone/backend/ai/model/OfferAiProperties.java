package com.workdone.backend.ai.model;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.util.List;

@ConfigurationProperties("workdone.ai.offer-analysis")
public record OfferAiProperties(
        @DefaultValue({"groq", "gemini", "openrouter", "openai"}) List<String> order,
        @DefaultValue("0") String maxAttempts,
        Provider groq,
        Provider openai,
        Provider gemini,
        Provider openrouter) {

    Provider provider(OfferAiClient.Id id) {
        return switch (id) {
            case GROQ -> groq;
            case OPENAI -> openai;
            case GEMINI -> gemini;
            case OPENROUTER -> openrouter;
        };
    }

    public record Provider(String enabled, String noCostConfirmed, String baseUrl, String model, String apiKey,
                           String accountScope, String pooling, String confirmedModel,
                           String rpm, String rpd, String automaticDaily, String manualDaily,
                           String tpm, String tpd, String noCostVerifiedAt, String noCostValidUntil,
                           String paidOveragesBlocked, String noCostBinding, String routingPolicy,
                           String executor, String responseProvider, String zeroPriceConfirmed) {
        @Override
        public String toString() {
            return "Provider[settings redacted]";
        }
    }
}
