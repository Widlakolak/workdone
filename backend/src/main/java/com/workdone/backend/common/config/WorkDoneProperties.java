package com.workdone.backend.common.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.util.List;

@ConfigurationProperties(prefix = "workdone")
public record WorkDoneProperties(
        Profile profile,
        Matching matching,
        Scheduling scheduling,
        Discord discord,
        Providers providers,
        Search search 
) {
    public record Profile(String inputDirectory) {}

    public record Matching(
            @DefaultValue("90") double instantThreshold,
            @DefaultValue("60") double digestThreshold,
            @DefaultValue("40") double archiveThreshold,
            @DefaultValue("70") double semanticThreshold,
            List<String> mustHaveKeywords
    ) {}

    public record Scheduling(String ingestionCron, String digestCron, String zoneId) {}

    public record Discord(String token, String channelId, Webhook instant, Webhook digest) {}

    public record Webhook(boolean enabled, String url) {}

    public record Providers(ProviderConfig jooble) {}

    public record ProviderConfig(
            boolean enabled,
            String url,
            String priority,
            Filters filters
    ) {}

    public record Filters(
            List<String> keywords,
            List<String> allowedCities,
            Boolean allowRemote,
            Boolean allowHybrid,
            String query,
            Integer minBudgetUsd
    ) {}

    public record Search(
            String defaultLocation,
            boolean allowRemote
    ) {}
}
