package com.workdone.backend.joboffer.ingestion.solidjobs;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.model.SourceMetadata;
import com.workdone.backend.common.model.SourceMetadata.ListingDetails;
import com.workdone.backend.common.model.SourceMetadata.Pay;
import com.workdone.backend.common.model.SourceMetadata.Skill;
import com.workdone.backend.joboffer.ingestion.JobProvider;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.stream.Stream;

final class SolidJobsMapper {
    private SolidJobsMapper() {}

    static JobOfferRecord toOffer(SolidJobsListing row, String division) {
        String title = text(row.title(), 240);
        String id = text(row.jobOfferKey(), 255);
        if (title == null || id == null || !validListingUrl(row.url())
                || row.division() != null && !division.equals(row.division())) return null;
        var places = row.locations() == null ? List.<String>of() : row.locations().stream()
                .limit(16).map(location -> text(location, 100)).filter(Objects::nonNull).distinct().toList();
        var skills = row.skills() == null ? List.<Skill>of() : row.skills().stream().limit(40)
                .filter(Objects::nonNull)
                .map(skill -> new Skill(text(skill.name(), 64), text(skill.level(), 40)))
                .filter(skill -> skill.name() != null).distinct().toList();
        var pay = Stream.of(row.salary(), row.secondarySalary()).filter(Objects::nonNull)
                .map(SolidJobsMapper::pay).distinct().toList();
        var contracts = pay.stream().map(Pay::contract).filter(Objects::nonNull).distinct().toList();
        var categories = Stream.of(row.category(), row.subCategory()).map(value -> text(value, 80))
                .filter(Objects::nonNull).distinct().toList();
        var updated = date(row.updatedAt());
        var published = date(row.validFrom());
        var end = date(row.validTo());
        var listed = new ListingDetails(text(row.division(), 40), known(places),
                text(row.contractTime(), 40), known(skills), known(pay), end == null ? null : end.toString());
        String location = places.isEmpty() ? null : String.join(", ", places);
        var metadata = new SourceMetadata(null, null, workMode(row),
                known(contracts), text(row.experienceLevel(), 40), known(categories),
                updated == null ? null : updated.toString(), null, listed);
        return JobOfferRecord.builder().externalId(id).sourcePlatform(SolidJobsProvider.SOURCE).sourceUrl(row.url())
                .title(title).companyName(text(row.company(), 160)).location(location)
                .rawDescription(description(row.description()))
                .publishedAt(published).sourceDate(published == null ? null : row.validFrom())
                .techStack(known(skills.stream().map(Skill::name).distinct().toList()))
                .sourceMetadata(metadata).build();
    }

    private static boolean validListingUrl(String value) {
        if (!JobProvider.validUrl(value)) return false;
        String host = URI.create(value).getHost().toLowerCase(Locale.ROOT);
        return host.equals("solid.jobs") || host.equals("www.solid.jobs");
    }

    private static String workMode(SolidJobsListing row) {
        boolean remote = Boolean.TRUE.equals(row.isRemote());
        boolean hybrid = Boolean.TRUE.equals(row.isHybrid());
        if (remote && hybrid) return "REMOTE / HYBRID";
        if (remote) return "REMOTE";
        if (hybrid) return "HYBRID";
        return Boolean.FALSE.equals(row.isRemote()) && Boolean.FALSE.equals(row.isHybrid()) ? "ONSITE" : null;
    }

    private static Pay pay(SolidJobsListing.Salary entry) {
        return new Pay(amount(entry.from()), amount(entry.to()), text(entry.currency(), 12),
                text(entry.period(), 40), text(entry.employmentType(), 40));
    }

    private static BigDecimal amount(BigDecimal value) {
        if (value == null || value.signum() < 0 || value.precision() > 16 || value.scale() < -12 || value.scale() > 4
                || value.compareTo(BigDecimal.valueOf(999_999_999_999L)) > 0) return null;
        return value.stripTrailingZeros();
    }

    static Instant date(String value) {
        if (value == null || value.length() > 64) return null;
        try {
            var date = OffsetDateTime.parse(value);
            return date.getYear() < 1900 || date.getYear() > 2100 ? null : date.toInstant();
        } catch (DateTimeParseException ignored) {
            return null;
        }
    }

    private static String description(String value) {
        if (value == null) return null;
        int end = Math.min(value.length(), 24_000);
        if (end > 0 && end < value.length() && Character.isHighSurrogate(value.charAt(end - 1))) end--;
        return text(value.substring(0, end), 24_000);
    }

    private static String text(String value, int limit) {
        if (value == null || value.length() > limit) return null;
        String normalized = value.replace("\u0000", "").replaceAll("\\p{Cs}", "").strip();
        return normalized.isEmpty() ? null : normalized;
    }

    private static <T> List<T> known(List<T> values) {
        return values.isEmpty() ? null : values;
    }
}
