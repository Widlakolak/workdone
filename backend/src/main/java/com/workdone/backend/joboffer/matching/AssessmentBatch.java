package com.workdone.backend.joboffer.matching;

import com.workdone.backend.configuration.Preferences;
import com.workdone.backend.configuration.SearchProfile;
import com.workdone.backend.joboffer.analysis.MatchingBand;
import com.workdone.backend.joboffer.eligibility.Eligibility;
import com.workdone.backend.joboffer.matching.semantic.SemanticDiagnostic;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public record AssessmentBatch(int configurationRevision, Long configurationActivation, int candidateVersion,
                              Long candidateActivation, Instant evaluatedAt, String algorithm, String vocabulary,
                              Status status, OfferRequirements requirements, List<Assessment> assessments,
                              SearchProfile.Key primaryProfile, List<String> selectionOrder, boolean semanticAvailable,
                              @JsonInclude(JsonInclude.Include.NON_NULL) SemanticDiagnostic semantic) {
    public enum Status { RECOMMENDATION, EXCLUDED, NO_APPLICABLE_PROFILE }

    public AssessmentBatch {
        assessments = List.copyOf(assessments);
        selectionOrder = List.copyOf(selectionOrder);
    }

    public AssessmentBatch(int configurationRevision, Long configurationActivation, int candidateVersion,
                           Long candidateActivation, Instant evaluatedAt, String algorithm, String vocabulary,
                           Status status, OfferRequirements requirements, List<Assessment> assessments,
                           SearchProfile.Key primaryProfile, List<String> selectionOrder, boolean semanticAvailable) {
        this(configurationRevision, configurationActivation, candidateVersion, candidateActivation, evaluatedAt, algorithm,
                vocabulary, status, requirements, assessments, primaryProfile, selectionOrder, semanticAvailable, null);
    }

    AssessmentBatch withSemantic(SemanticDiagnostic diagnostic) {
        return new AssessmentBatch(configurationRevision, configurationActivation, candidateVersion, candidateActivation,
                evaluatedAt, algorithm, vocabulary, status, requirements, assessments, primaryProfile, selectionOrder,
                diagnostic.status() == SemanticDiagnostic.Status.AVAILABLE, diagnostic);
    }

    public Assessment primary() {
        return assessments.stream().filter(assessment -> assessment.profile() == primaryProfile).findFirst().orElse(null);
    }

    public record Restrictions(boolean instant, boolean pending, boolean digest, List<String> reasons) {
        public Restrictions { reasons = List.copyOf(reasons); }
        public boolean any() { return instant || pending || digest; }
    }

    public record Rule(Eligibility.Dimension dimension, Eligibility.Reason reason, Eligibility.Outcome outcome,
                       Eligibility.EvidenceStatus status) {}
    public record ExchangeProvenance(String source, LocalDate date) {}
    public record Priority(double matching, double location, double salary, double profile, double freshness) {
        public double score() { return (50 * matching + 20 * location + 15 * salary + 10 * profile + 5 * freshness) / 100; }
    }
    public record Assessment(SearchProfile.Key profile, UUID profileId, int profileRevision, Preferences.Priority profilePriority,
                             Eligibility.Outcome eligibility, List<Rule> findings, Qualification.Result qualification,
                             Double matchingScore, Priority priority, Double priorityScore, MatchingBand band,
                             Restrictions restrictions, List<ExchangeProvenance> rates) {
        public Assessment {
            findings = List.copyOf(findings);
            rates = List.copyOf(rates);
        }
    }
}
