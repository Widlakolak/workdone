package com.workdone.backend.ai.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.workdone.backend.ai.model.OfferAiClient.Failure;
import com.workdone.backend.ai.model.OfferAiClient.Id;

import static com.workdone.backend.ai.model.OfferAiClient.Failure.*;

final class OfferAiErrors {
    private OfferAiErrors() {}

    static Failure classify(Id provider, int status, JsonNode error) {
        String code = error.path("code").asText();
        String type = error.path("type").asText();
        if (provider == Id.OPENROUTER) {
            String source = error.path("metadata").path("limit_source").asText();
            if (source.equals("openrouter_guardrail_budget") || source.equals("openrouter_workspace_budget")
                    || source.equals("openrouter_key_limit")) return BILLING_BLOCKED;
            if (status == 200 && error.path("code").canConvertToInt()) status = error.path("code").asInt();
        }
        if (status == 402 || "billing_hard_limit_reached".equals(code)) return BILLING_BLOCKED;
        if ("insufficient_quota".equals(code) || "insufficient_quota".equals(type)) return QUOTA_EXHAUSTED;
        if (provider == Id.GEMINI) {
            for (var detail : error.path("details")) {
                switch (detail.path("reason").asText()) {
                    case "BILLING_DISABLED" -> { return BILLING_BLOCKED; }
                    case "API_KEY_INVALID", "API_KEY_SERVICE_BLOCKED" -> { return AUTHENTICATION_FAILED; }
                    case "RESOURCE_QUOTA_EXCEEDED" -> { return QUOTA_EXHAUSTED; }
                }
            }
        }
        if (provider == Id.GROQ && ("model_terms_required".equals(code)
                || "model_permission_blocked_org".equals(code) || "model_permission_blocked_project".equals(code)))
            return MODEL_UNAVAILABLE;
        if (status == 401 || status == 403 || "invalid_api_key".equals(code)) return AUTHENTICATION_FAILED;
        if ("model_not_found".equals(code) || "model_not_found".equals(type) || "model_decommissioned".equals(code)
                || provider == Id.GEMINI && status == 404 && "NOT_FOUND".equals(error.path("status").asText()))
            return MODEL_UNAVAILABLE;
        if (status == 429) return RATE_LIMITED;
        if (status == 400 || status == 422 || status >= 200 && status < 300) return INVALID_PAYLOAD;
        return status >= 400 && status < 500 && status != 408 ? PERMANENT : TRANSIENT;
    }
}
