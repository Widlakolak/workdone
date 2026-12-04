package com.workdone.backend.joboffer.ingestion.freelancehunt;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("workdone.providers.freelancehunt")
public record FreelancehuntProperties(String accessConfirmed, String token, String skillIds, String maxPages,
                                     String maxResults, String pollIntervalMinutes) {
    @Override
    public String toString() {
        return "FreelancehuntProperties";
    }
}
