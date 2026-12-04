package com.workdone.backend.common.model;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/** Source-reported fields. Missing values retain their original uncertainty. */
public record SourceMetadata(String candidateLocation, String employerLocation, String workMode,
                             List<String> employmentTypes, String seniority, List<String> categories, String updated,
                             @JsonInclude(JsonInclude.Include.NON_NULL) Boolean technologyInferred) {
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
