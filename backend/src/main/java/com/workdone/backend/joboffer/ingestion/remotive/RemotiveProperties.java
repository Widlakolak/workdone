package com.workdone.backend.joboffer.ingestion.remotive;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(prefix = "workdone.providers.remotive")
public record RemotiveProperties(String baseUrl, boolean enabled, String category, String search,
                                 @DefaultValue("100") int limit) {
    @org.springframework.boot.context.properties.bind.ConstructorBinding
    public RemotiveProperties {
        category = clean(category, 100);
        search = clean(search, 140);
        if (limit < 1 || limit > 100) throw new IllegalArgumentException("Invalid Remotive result limit");
    }

    public RemotiveProperties(String baseUrl, boolean enabled) { this(baseUrl, enabled, null, null, 100); }

    private static String clean(String value, int maxLength) {
        if (value == null || value.isBlank()) return null;
        value = value.strip();
        if (value.length() > maxLength || value.codePoints().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("Invalid Remotive query");
        return value;
    }
}
