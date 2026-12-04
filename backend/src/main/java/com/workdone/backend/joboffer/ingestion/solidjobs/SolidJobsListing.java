package com.workdone.backend.joboffer.ingestion.solidjobs;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;
import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = true)
record SolidJobsListing(String jobOfferKey, String title, String division, String category, String subCategory,
                        String company, Salary salary, Salary secondarySalary, String contractTime,
                        List<String> locations, Boolean isRemote, Boolean isHybrid, String url,
                        String experienceLevel, List<Skill> skills, String description,
                        String validFrom, String validTo, String updatedAt) {
    @JsonIgnoreProperties(ignoreUnknown = true)
    record Salary(BigDecimal from, BigDecimal to, String currency, String period, String employmentType) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Skill(String name, String level) {}
}
