package com.workdone.backend.joboffer.ingestion.solidjobs;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

@ConfigurationProperties("workdone.providers.solid-jobs")
public record SolidJobsProperties(String baseUrl, String campaign, List<String> divisions,
                                  List<String> searchTerms, List<String> experiences) {
}
