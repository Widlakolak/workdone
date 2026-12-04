package com.workdone.backend.common.model;

import lombok.Builder;
import lombok.With;

import java.time.Instant;
import java.util.List;
import java.util.Map;

@With
@Builder(toBuilder = true)
public record JobOfferRecord(
        String id,
        String fingerprint,
        String externalId,
        String title,
        String companyName,
        String sourceUrl,
        String location,
        String rawDescription,
        String salaryRange,
        Map<String, String> rawSalary,
        List<String> techStack,
        Double matchingScore,
        Double priorityScore,
        Instant publishedAt,
        String sourceDate,
        String sourcePlatform,
        SourceMetadata sourceMetadata,
        String ingestionProvider,
        Provenance provenance
) {
    public Opportunity opportunity() {
        return sourceMetadata == null ? null : sourceMetadata.opportunity();
    }

    public Opportunity.Type opportunityType() {
        var opportunity = opportunity();
        return opportunity == null ? Opportunity.Type.UNKNOWN : opportunity.typeOrUnknown();
    }

    public enum Provenance { LEGACY_IMPORT, PROVIDER, MANUAL }
}
