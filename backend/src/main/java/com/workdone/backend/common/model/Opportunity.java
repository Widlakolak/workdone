package com.workdone.backend.common.model;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;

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
        return origin == Origin.MARKETPLACE_CLASSIFIED && (project == null
                || project.availability() != Availability.OPEN || !Boolean.FALSE.equals(project.plusOnly())
                || !Boolean.FALSE.equals(project.personal()));
    }

    public boolean restrictsNotification(Instant evaluatedAt) {
        return restrictsNotification() || origin == Origin.MARKETPLACE_CLASSIFIED && availabilityAt(evaluatedAt) != Availability.OPEN;
    }

    public Availability availabilityAt(Instant evaluatedAt) {
        if (project == null) return Availability.UNKNOWN;
        if (project.availability() == Availability.UNAVAILABLE) return Availability.UNAVAILABLE;
        var applicationDeadline = project.applicationDeadline();
        if (applicationDeadline != null) {
            try {
                var expires = origin == Origin.OWNER_DECLARED && applicationDeadline.length() == 10
                        ? LocalDate.parse(applicationDeadline).plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC)
                        : Instant.parse(applicationDeadline);
                if (!evaluatedAt.isBefore(expires)) return Availability.UNAVAILABLE;
            } catch (DateTimeParseException invalidDeadline) {
                return Availability.UNKNOWN;
            }
        }
        return project.availability() == null ? Availability.UNKNOWN : project.availability();
    }

    @JsonInclude(NON_NULL)
    public record Project(String scope, BigDecimal estimatedHours, Integer estimatedDurationDays,
                          String deliveryDeadline, String applicationDeadline,
                          SourceMetadata.Pay advertisedBudget, Availability availability,
                          String statusId, String status, Integer proposalCount, Boolean plusOnly, Boolean personal, Boolean remoteReported) {
    }
}
