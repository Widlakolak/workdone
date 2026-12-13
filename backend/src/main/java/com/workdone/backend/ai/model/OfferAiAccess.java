package com.workdone.backend.ai.model;

import com.workdone.backend.ai.model.OfferAiClient.Id;
import com.workdone.backend.ai.model.OfferAiProperties.Provider;

import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;

/** An operator assertion, never proof of a provider's actual billing settings. */
record OfferAiAccess(Instant verifiedAt, Instant validUntil, boolean overagesBlocked,
                     boolean bindingMatches, String routing, String executor, String responseProvider) {
    static OfferAiAccess read(Id id, Provider p) {
        if (p == null) return new OfferAiAccess(null, null, false, false, "UNCONFIGURED", null, null);
        String routing = "direct-v1";
        if (id == Id.OPENROUTER) {
            routing = "free-only-v1".equals(p.routingPolicy())
                    && p.executor() != null && p.executor().matches("[a-z0-9][a-z0-9._-]{0,62}")
                    && p.responseProvider() != null && p.responseProvider().matches("[A-Za-z0-9][A-Za-z0-9 ._-]{0,62}")
                    && Boolean.parseBoolean(p.zeroPriceConfirmed()) ? "free-only-v1" : "INVALID";
        } else if (p.routingPolicy() != null && !p.routingPolicy().isBlank() && !routing.equals(p.routingPolicy())) {
            routing = "INVALID";
        }
        String binding = String.join("|", id.name(), p.accountScope(), p.model(), p.baseUrl(), routing);
        if (id == Id.OPENROUTER) binding += "|" + p.executor() + "|" + p.responseProvider();
        return new OfferAiAccess(parse(p.noCostVerifiedAt()), parse(p.noCostValidUntil()),
                Boolean.parseBoolean(p.paidOveragesBlocked()),
                Boolean.parseBoolean(p.noCostConfirmed()) && binding.equals(p.noCostBinding()),
                routing, p.executor(), p.responseProvider());
    }

    static Instant parse(String value) {
        if (value == null || !value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z")) return null;
        try {
            Instant parsed = Instant.parse(value);
            return parsed.toString().equals(value) ? parsed : null;
        } catch (DateTimeParseException invalid) {
            return null;
        }
    }

    String denial(Instant now) {
        if ("INVALID".equals(routing)) return "INVALID_ROUTING";
        if (!overagesBlocked) return "OVERAGES_UNCONFIRMED";
        if (!bindingMatches) return "NO_COST_BINDING_MISMATCH";
        if (verifiedAt == null || validUntil == null || verifiedAt.isAfter(now)
                || !validUntil.isAfter(verifiedAt) || validUntil.isAfter(verifiedAt.plus(Duration.ofDays(30))))
            return "INVALID_CONFIRMATION_TIME";
        return now.isBefore(validUntil) ? null : "NO_COST_EXPIRED";
    }
}
