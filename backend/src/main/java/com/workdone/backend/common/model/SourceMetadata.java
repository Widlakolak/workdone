package com.workdone.backend.common.model;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;
import java.util.List;

/** Source-reported fields. Missing values retain their original uncertainty. */
public record SourceMetadata(String candidateLocation, String employerLocation, String workMode,
                             List<String> employmentTypes, String seniority, List<String> categories, String updated,
                             @JsonInclude(JsonInclude.Include.NON_NULL) Boolean technologyInferred,
                             @JsonInclude(JsonInclude.Include.NON_NULL) ListingDetails listing,
                             @JsonInclude(JsonInclude.Include.NON_NULL) Opportunity opportunity) {
    public SourceMetadata(String candidateLocation, String employerLocation, String workMode,
                          List<String> employmentTypes, String seniority, List<String> categories, String updated,
                          Boolean technologyInferred, ListingDetails listing) {
        this(candidateLocation, employerLocation, workMode, employmentTypes, seniority, categories, updated,
                technologyInferred, listing, null);
    }

    public SourceMetadata(String candidateLocation, String employerLocation, String workMode,
                          List<String> employmentTypes, String seniority, List<String> categories, String updated,
                          Boolean technologyInferred) {
        this(candidateLocation, employerLocation, workMode, employmentTypes, seniority, categories, updated,
                technologyInferred, null);
    }

    public record ListingDetails(String division, List<String> locations, String workload, List<Skill> skills,
                                 List<Pay> remuneration, String validUntil) {
        public ListingDetails {
            locations = locations == null ? null : List.copyOf(locations);
            skills = skills == null ? null : List.copyOf(skills);
            remuneration = remuneration == null ? null : List.copyOf(remuneration);
        }
    }

    public record Skill(String name, String level) {}

    public record Pay(BigDecimal minimum, BigDecimal maximum, String currency, String period, String contract) {}

    public SourceMetadata(String candidateLocation, String employerLocation, String workMode,
                          List<String> employmentTypes, String seniority, List<String> categories, String updated) {
        this(candidateLocation, employerLocation, workMode, employmentTypes, seniority, categories, updated, null);
    }

    public SourceMetadata {
        employmentTypes = employmentTypes == null ? null : List.copyOf(employmentTypes);
        categories = categories == null ? null : List.copyOf(categories);
    }

    public static SourceMetadata reported(String candidateLocation, String workMode,
                                          List<String> employmentTypes, String seniority, List<String> categories) {
        return new SourceMetadata(candidateLocation, null, workMode, employmentTypes, seniority, categories, null);
    }

    public static List<String> single(String value) {
        return value == null || value.isBlank() ? null : List.of(value);
    }

    public static List<String> labels(List<String> labels) {
        return labels == null ? null : labels.stream().filter(value -> value != null && !value.isBlank()).toList();
    }
}
