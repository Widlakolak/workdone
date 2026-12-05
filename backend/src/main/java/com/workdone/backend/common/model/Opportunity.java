package com.workdone.backend.common.model;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;

import static com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL;

@JsonInclude(NON_NULL)
public record Opportunity(Type type, Origin origin, Project project) {
    public enum Type {
        EMPLOYMENT, FREELANCE_PROJECT, SHORT_TERM_CONTRACT, CONSULTING, OTHER, UNKNOWN;

        public boolean freelance() {
            return this == FREELANCE_PROJECT || this == CONSULTING;
        }
    }
    public enum Origin { OWNER_DECLARED, MARKETPLACE_CLASSIFIED, EMPLOYER_BOARD_CLASSIFIED }
    public enum Availability { OPEN, UNAVAILABLE, UNKNOWN }

    public Type typeOrUnknown() {
        return type == null ? Type.UNKNOWN : type;
    }

    public boolean restrictsNotification() {
        return origin == Origin.MARKETPLACE_CLASSIFIED && project != null
                && (project.availability() != Availability.OPEN || !Boolean.FALSE.equals(project.plusOnly())
                || !Boolean.FALSE.equals(project.personal()));
    }

    @JsonInclude(NON_NULL)
    public record Project(String scope, BigDecimal estimatedHours, Integer estimatedDurationDays,
                          String deliveryDeadline, String applicationDeadline,
                          SourceMetadata.Pay advertisedBudget, Availability availability,
                          String statusId, String status, Integer proposalCount, Boolean plusOnly, Boolean personal, Boolean remoteReported) {
    }
}
