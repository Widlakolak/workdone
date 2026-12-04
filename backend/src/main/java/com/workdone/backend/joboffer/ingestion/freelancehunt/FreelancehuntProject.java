package com.workdone.backend.joboffer.ingestion.freelancehunt;

import com.fasterxml.jackson.databind.JsonNode;
import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.model.Opportunity;
import com.workdone.backend.common.model.SourceMetadata;
import com.workdone.backend.common.model.SourceMetadata.Pay;
import com.workdone.backend.joboffer.eligibility.OfferText;
import com.workdone.backend.joboffer.storage.OfferIdentity;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import static com.workdone.backend.common.model.Opportunity.Availability.*;

final class FreelancehuntProject {
    private static final Set<String> UNAVAILABLE_LABELS = Set.of("closed", "completed", "cancelled", "canceled", "expired",
            "closed for proposals", "not accepting proposals");

    private FreelancehuntProject() {}

    static JobOfferRecord map(JsonNode resource, String id, Instant now) {
        var attrs = resource.path("attributes");
        if (id == null || !"project".equals(resource.path("type").textValue()) || !attrs.isObject()) return null;

        var title = string(attrs.path("name"), 240);
        var url = resource.path("links").path("self").path("web").textValue();
        if (title == null || !validWebLink(url)) return null;

        String description = OfferText.externalDescription(attrs.path("description").textValue());
        if (description == null) description = OfferText.externalDescription(attrs.path("description_html").textValue());

        var published = date(attrs.path("published_at"));
        var expires = date(attrs.path("expired_at"));
        var status = attrs.path("status");
        var statusId = identifier(status.path("id"));
        var statusName = string(status.path("name"), 100);
        var availability = availability(statusId, statusName, expires, now);
        Boolean remote = flag(attrs.path("is_remote_job"));
        var project = new Opportunity.Project(null, null, null, null, expires == null ? null : expires.toString(),
                budget(attrs.path("budget")), availability, statusId, statusName, nonnegative(attrs.path("bid_count")),
                flag(attrs.path("is_only_for_plus")), flag(attrs.path("is_personal")), remote);

        var opportunity = new Opportunity(Opportunity.Type.FREELANCE_PROJECT, Opportunity.Origin.MARKETPLACE_CLASSIFIED, project);
        String location = string(attrs.path("location"), 160);
        var metadata = new SourceMetadata(null, null, Boolean.TRUE.equals(remote) ? "REMOTE" : null,
                List.of("freelance"), null, null, null, null, null, opportunity);
        var skills = skills(attrs.path("skills"));
        return JobOfferRecord.builder().externalId(id).sourcePlatform(FreelancehuntProvider.SOURCE).sourceUrl(url)
                .title(title).rawDescription(description).location(location).techStack(skills.isEmpty() ? null : skills)
                .publishedAt(published).sourceDate(published == null ? null : attrs.path("published_at").textValue())
                .sourceMetadata(metadata).build();
    }

    static String identifier(JsonNode node) {
        if (node.isTextual()) return string(node, 255);
        if (!node.isIntegralNumber() || node.bigIntegerValue().signum() <= 0) return null;
        String id = node.asText();
        return id.length() <= 255 ? id : null;
    }

    static Boolean flag(JsonNode node) {
        return node.isBoolean() ? node.booleanValue() : null;
    }

    private static boolean validWebLink(String value) {
        if (OfferIdentity.manualCanonicalUrl(value) == null) return false;
        var uri = URI.create(value);
        return "https".equalsIgnoreCase(uri.getScheme()) && (uri.getPort() == -1 || uri.getPort() == 443)
                && ("freelancehunt.com".equalsIgnoreCase(uri.getHost()) || "www.freelancehunt.com".equalsIgnoreCase(uri.getHost()));
    }

    private static Opportunity.Availability availability(String id, String label, Instant expiry, Instant now) {
        String name = label == null ? "" : label.strip().toLowerCase(Locale.ROOT);
        if (UNAVAILABLE_LABELS.contains(name)) return "11".equals(id) ? UNKNOWN : UNAVAILABLE;
        if ("11".equals(id) || "open for proposals".equals(name)) {
            return expiry != null && !expiry.isAfter(now) || id != null && !"11".equals(id) ? UNKNOWN : OPEN;
        }
        return UNKNOWN;
    }

    private static List<String> skills(JsonNode nodes) {
        var names = new ArrayList<String>();
        if (nodes.isArray()) {
            for (var skill : nodes) {
                String name = string(skill.path("name"), 64);
                if (name != null && !names.contains(name)) names.add(name);
                if (names.size() == 32) break;
            }
        }
        return List.copyOf(names);
    }

    private static Pay budget(JsonNode node) {
        var amount = node.path("amount");
        BigDecimal value = amount.isIntegralNumber() || amount.isBigDecimal() ? amount.decimalValue() : null;
        if (value != null && (value.signum() <= 0 || value.precision() > 16 || value.scale() < -9 || value.scale() > 4
                || value.compareTo(BigDecimal.valueOf(999_999_999L)) > 0)) value = null;
        String currency = string(node.path("currency"), 3);
        if (currency != null) {
            currency = currency.toUpperCase(Locale.ROOT);
            try {
                Currency.getInstance(currency);
                if ("XXX".equals(currency) || "XTS".equals(currency)) currency = null;
            } catch (IllegalArgumentException ex) {
                currency = null;
            }
        }
        if (value == null && currency == null) return null;
        BigDecimal advertised = value == null ? null : value.stripTrailingZeros();
        return new Pay(advertised, advertised, currency, null, "freelance");
    }

    private static Integer nonnegative(JsonNode node) {
        return node.isIntegralNumber() && node.canConvertToInt() && node.intValue() >= 0 ? node.intValue() : null;
    }

    private static Instant date(JsonNode node) {
        var value = string(node, 64);
        if (value == null) return null;
        try {
            var date = OffsetDateTime.parse(value);
            return date.getYear() < 1900 || date.getYear() > 2100 ? null : date.toInstant();
        } catch (DateTimeParseException ignored) {
            return null;
        }
    }

    private static String string(JsonNode node, int limit) {
        var value = node.textValue();
        if (value == null || value.length() > limit || value.codePoints().anyMatch(c ->
                Character.isISOControl(c) || c >= Character.MIN_SURROGATE && c <= Character.MAX_SURROGATE)) return null;
        var trimmed = value.strip();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
