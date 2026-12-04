package com.workdone.backend.joboffer.ingestion.jobicy;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.util.Locale;

@ConfigurationProperties(prefix = "workdone.providers.jobicy")
public record JobicyProperties(String baseUrl, boolean enabled, @DefaultValue("50") int count,
                               @DefaultValue("europe") String geo, String industry, String tag) {
    @org.springframework.boot.context.properties.bind.ConstructorBinding
    public JobicyProperties {
        if (count < 1 || count > 100) throw new IllegalArgumentException("Invalid Jobicy count");
        geo = slugs(geo);
        industry = slugs(industry);
        tag = tag == null || tag.isBlank() ? null : tag.strip().toLowerCase(Locale.ROOT);
        if (tag != null && (tag.length() > 140 || tag.codePoints().anyMatch(Character::isISOControl)
                || java.util.Arrays.stream(tag.split(",", -1)).anyMatch(term -> term.strip().length() < 2)))
            throw new IllegalArgumentException("Invalid Jobicy tag");
    }

    public JobicyProperties(String baseUrl, boolean enabled) { this(baseUrl, enabled, 50, "europe", null, null); }

    private static String slugs(String value) {
        if (value == null || value.isBlank()) return null;
        String cleaned = value.strip().toLowerCase(Locale.ROOT).replaceAll("\\s*,\\s*", ",");
        if (cleaned.length() > 200 || !cleaned.matches("[a-z0-9]+(?:-[a-z0-9]+)*(?:,[a-z0-9]+(?:-[a-z0-9]+)*)*"))
            throw new IllegalArgumentException("Invalid Jobicy taxonomy slug");
        return cleaned;
    }
}
