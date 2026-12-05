package com.workdone.backend.joboffer.ingestion.employer;

import com.fasterxml.jackson.databind.JsonNode;
import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.model.Opportunity;
import com.workdone.backend.common.model.SourceMetadata;
import com.workdone.backend.common.model.SourceMetadata.Compensation;
import com.workdone.backend.common.model.SourceMetadata.CompensationKind;
import com.workdone.backend.common.model.SourceMetadata.Pay;
import com.workdone.backend.joboffer.eligibility.OfferText;
import com.workdone.backend.joboffer.storage.OfferIdentity;
import org.springframework.web.util.HtmlUtils;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;
import java.util.stream.StreamSupport;

import static com.workdone.backend.joboffer.ingestion.employer.EmployerBoardRegistry.*;

final class AtsListings {
    private static final Pattern AMBIGUOUS = Pattern.compile(
            "(?iu)\\b(?:contract(?:or)?s?|freelanc\\w*|consultant|consulting|b2b|zlecenie|project[- ]based)\\b");
    private static final int MAX_DESCRIPTION = 24_000;
    private static final BigDecimal MAX_AMOUNT = BigDecimal.valueOf(999_999_999L);

    private AtsListings() {}

    static JobOfferRecord greenhouse(Board board, JsonNode node) {
        var departments = names(node.path("departments"));
        var offices = names(node.path("offices"));
        return offer(board, id(node), text(node, "title", 240), node.path("absolute_url").textValue(),
                text(node.path("location"), "name", 160), description(node.path("content"), true),
                null, timestamp(node, "updated_at"), departments, offices, null, null, null, null, null, null, null);
    }

    static JobOfferRecord lever(Board board, JsonNode node) {
        var categories = node.path("categories");
        var normalized = new StringBuilder();
        append(normalized, preferred(node, "descriptionPlain", "description"));
        var sections = node.path("lists");
        if (sections.isArray()) {
            for (int i = 0; i < Math.min(sections.size(), 24) && normalized.length() < MAX_DESCRIPTION; i++) {
                var section = sections.get(i);
                append(normalized, text(section, "text", 160));
                append(normalized, description(section.path("content"), false));
            }
        }
        append(normalized, preferred(node, "additionalPlain", "additional"));
        var salary = node.path("salaryRange");
        var compensation = salary.isObject() ? List.of(component("Salary", text(salary, "interval", 40),
                salary.path("min"), salary.path("max"), text(salary, "currency", 3))) : null;
        return offer(board, id(node), text(node, "text", 240), node.path("hostedUrl").textValue(),
                text(categories, "location", 160), normalized.isEmpty() ? null : normalized.toString(),
                null, null, SourceMetadata.single(text(categories, "department", 160)), null,
                text(categories, "team", 160), text(categories, "commitment", 80),
                text(node, "workplaceType", 40), null, null, compensation, text(node, "salaryDescriptionPlain", 960));
    }

    static JobOfferRecord ashby(Board board, JsonNode node) {
        var remuneration = node.path("compensation");
        var components = remuneration.path("summaryComponents");
        List<Compensation> compensation = components.isArray() ? StreamSupport.stream(components.spliterator(), false)
                .filter(JsonNode::isObject).limit(16)
                .map(item -> component(text(item, "compensationType", 80), text(item, "interval", 40),
                        item.path("minValue"), item.path("maxValue"), text(item, "currencyCode", 3))).toList() : null;
        String salarySummary = text(remuneration, "scrapeableCompensationSalarySummary", 960);
        if (salarySummary == null) salarySummary = text(remuneration, "compensationTierSummary", 960);
        return offer(board, null, text(node, "title", 240), node.path("jobUrl").textValue(), text(node, "location", 160),
                preferred(node, "descriptionPlain", "descriptionHtml"), timestamp(node, "publishedAt"), null,
                SourceMetadata.single(text(node, "department", 160)), null, text(node, "team", 160),
                text(node, "employmentType", 80), text(node, "workplaceType", 40), flag(node, "isRemote"),
                flag(node, "isListed"), compensation, salarySummary);
    }

    static String id(JsonNode node) {
        var value = node.path("id");
        if (value.isIntegralNumber() && value.bigIntegerValue().signum() > 0) {
            var id = value.asText();
            return id.length() <= 255 ? id : null;
        }
        return text(node, "id", 255);
    }

    static Boolean flag(JsonNode node, String name) {
        var value = node.path(name);
        return value.isBoolean() ? value.booleanValue() : null;
    }

    private static JobOfferRecord offer(Board board, String id, String title, String url, String location, String description,
                                        OffsetDateTime published, OffsetDateTime updated, List<String> departments,
                                        List<String> offices, String team, String commitment, String workplace,
                                        Boolean remote, Boolean listed, List<Compensation> compensation, String summary) {
        if (title == null || OfferIdentity.manualCanonicalUrl(url) == null || id == null && board.ats() != Ats.ASHBY) return null;
        var pay = compensation == null ? null : compensation.stream()
                .filter(item -> item.kind() == CompensationKind.SALARY || item.kind() == CompensationKind.HOURLY)
                .map(Compensation::pay).filter(Objects::nonNull).toList();
        var listing = new SourceMetadata.ListingDetails(departments == null || departments.isEmpty() ? null : departments.getFirst(),
                SourceMetadata.single(location), workload(commitment), null, pay, null);
        var employer = new SourceMetadata.EmployerPosting(board.key(), board.identity(), commitment, team, workplace,
                remote, listed, departments, offices, compensation, summary);
        var type = AMBIGUOUS.matcher(title).find() || commitment != null && AMBIGUOUS.matcher(commitment).find()
                ? Opportunity.Type.UNKNOWN : Opportunity.Type.EMPLOYMENT;
        return JobOfferRecord.builder().externalId(id).title(title).sourceUrl(url).sourcePlatform(board.ats().name())
                .companyName(board.employer()).location(location).rawDescription(description)
                .publishedAt(published == null ? null : published.toInstant())
                .sourceMetadata(new SourceMetadata(null, null, mode(workplace, remote), null, null,
                        departments, updated == null ? null : updated.toInstant().toString(), null, listing,
                        new Opportunity(type, Opportunity.Origin.EMPLOYER_BOARD_CLASSIFIED, null), employer))
                .build();
    }

    private static String mode(String value, Boolean remote) {
        return switch (value == null ? "" : value.toLowerCase(Locale.ROOT).replaceAll("[ -]", "")) {
            case "remote" -> "REMOTE";
            case "hybrid" -> "HYBRID";
            case "onsite", "inoffice" -> "ONSITE";
            default -> Boolean.TRUE.equals(remote) ? "REMOTE" : null;
        };
    }

    private static String workload(String commitment) {
        return switch (commitment == null ? "" : commitment.toLowerCase(Locale.ROOT).replaceAll("[ -]", "")) {
            case "fulltime" -> "Full-time";
            case "parttime" -> "Part-time";
            default -> commitment;
        };
    }

    private static Compensation component(String type, String interval, JsonNode min, JsonNode max, String currency) {
        String period = period(interval);
        var kind = switch (type == null ? "" : type.toLowerCase(Locale.ROOT)) {
            case "salary", "base salary" -> "hour".equals(period) ? CompensationKind.HOURLY : CompensationKind.SALARY;
            case "hourly", "hourly rate" -> CompensationKind.HOURLY;
            case "bonus" -> CompensationKind.BONUS;
            case "equity", "stock" -> CompensationKind.EQUITY;
            case "other", "commission" -> CompensationKind.OTHER;
            default -> CompensationKind.UNKNOWN;
        };
        BigDecimal lower = money(min);
        BigDecimal upper = money(max);
        return new Compensation(kind, type, interval, new Pay(lower, upper, currency(currency), period, null));
    }

    private static String period(String value) {
        return switch (value == null ? "" : value.toLowerCase(Locale.ROOT)) {
            case "1 hour", "hour", "hourly", "per-hour" -> "hour";
            case "1 day", "day", "daily", "per-day" -> "day";
            case "1 week", "week", "weekly", "per-week" -> "week";
            case "1 month", "month", "monthly", "per-month" -> "month";
            case "1 year", "year", "yearly", "annual", "annually", "per-year" -> "year";
            default -> null;
        };
    }

    private static String currency(String raw) {
        if (raw == null) return null;
        try {
            var currency = Currency.getInstance(raw.toUpperCase(Locale.ROOT));
            return List.of("XXX", "XTS").contains(currency.getCurrencyCode()) ? null : currency.getCurrencyCode();
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static BigDecimal money(JsonNode node) {
        if (!node.isIntegralNumber() && !node.isBigDecimal()) return null;
        var value = node.decimalValue();
        if (value.signum() < 0 || value.precision() > 20 || value.scale() < -9 || value.scale() > 6
                || value.compareTo(MAX_AMOUNT) > 0) return null;
        return value.stripTrailingZeros();
    }

    private static OffsetDateTime timestamp(JsonNode node, String name) {
        String value = text(node, name, 80);
        if (value == null) return null;
        try {
            var date = OffsetDateTime.parse(value);
            return date.getYear() >= 1900 && date.getYear() <= 2100 ? date : null;
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static List<String> names(JsonNode values) {
        if (!values.isArray()) return null;
        var names = new ArrayList<String>();
        for (var item : values) {
            String name = text(item, "name", 160);
            if (name != null && !names.contains(name)) names.add(name);
            if (names.size() >= 16) break;
        }
        return List.copyOf(names);
    }

    private static String text(JsonNode node, String field, int limit) {
        String value = node.path(field).textValue();
        if (value == null || value.length() > limit || value.codePoints().anyMatch(Character::isISOControl)) return null;
        var stripped = value.strip();
        return stripped.isEmpty() ? null : stripped;
    }

    private static String preferred(JsonNode node, String plain, String html) {
        var description = description(node.path(plain), false);
        return description == null ? description(node.path(html), false) : description;
    }

    private static String description(JsonNode node, boolean encoded) {
        String text = node.textValue();
        if (text == null) return null;
        text = text.substring(0, Math.min(MAX_DESCRIPTION, text.length()));
        return OfferText.externalDescription(encoded ? HtmlUtils.htmlUnescape(text) : text);
    }

    private static void append(StringBuilder result, String part) {
        if (part == null || result.length() >= MAX_DESCRIPTION - 2) return;
        if (!result.isEmpty()) result.append("\n\n");
        result.append(part, 0, Math.min(MAX_DESCRIPTION - result.length(), part.length()));
    }
}
