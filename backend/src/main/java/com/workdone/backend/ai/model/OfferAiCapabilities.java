package com.workdone.backend.ai.model;

import com.workdone.backend.ai.model.OfferAiClient.Id;

import java.util.List;
import java.util.Map;

/** Opt in to extra parameters only for explicitly supported provider/model pairs. */
enum OfferAiCapabilities {
    BASIC, GROQ_OSS, GEMINI_FLASH, ROUTER_FREE;

    static OfferAiCapabilities forModel(Id provider, String model) {
        return switch (provider) {
            case GROQ -> "openai/gpt-oss-20b".equals(model) ? GROQ_OSS : BASIC;
            case GEMINI -> "gemini-2.5-flash".equals(model) ? GEMINI_FLASH : BASIC;
            case OPENROUTER -> ROUTER_FREE;
            case OPENAI -> BASIC;
        };
    }

    private static final Map<String, Object> SCHEMA = Map.of("type", "object", "additionalProperties", false,
            "properties", Map.of("score", Map.of("type", "number"), "explanation", Map.of("type", "string")),
            "required", List.of("score", "explanation"));

    void apply(Map<String, Object> options, OfferAiAccess access) {
        switch (this) {
            case BASIC -> { }
            case GROQ_OSS -> {
                options.put("reasoning_effort", "low");
                options.put("response_format", Map.of("type", "json_schema", "json_schema",
                        Map.of("name", "listing_score", "strict", true, "schema", SCHEMA)));
            }
            case GEMINI_FLASH -> {
                options.put("thinkingConfig", Map.of("thinkingBudget", 0));
                options.put("responseJsonSchema", SCHEMA);
            }
            case ROUTER_FREE -> {
                var only = List.of(access.executor());
                options.put("provider", Map.of("only", only, "order", only, "allow_fallbacks", false,
                        "require_parameters", true, "max_price", Map.of("prompt", 0, "completion", 0, "request", 0, "image", 0)));
                options.put("tool_choice", "none");
                options.put("plugins", List.of(Map.of("id", "web", "enabled", false)));
            }
        }
    }
}
