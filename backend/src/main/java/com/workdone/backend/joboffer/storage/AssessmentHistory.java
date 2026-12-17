package com.workdone.backend.joboffer.storage;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.workdone.backend.joboffer.matching.AssessmentBatch;
import com.workdone.backend.joboffer.matching.semantic.SemanticDiagnostic;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class AssessmentHistory {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public AssessmentHistory(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    record StoredSummary(AssessmentBatch.Status status, com.workdone.backend.joboffer.matching.OfferRequirements requirements,
                         com.workdone.backend.configuration.SearchProfile.Key primaryProfile, List<String> selectionOrder,
                         boolean semanticAvailable,
                         @JsonInclude(JsonInclude.Include.NON_NULL) SemanticDiagnostic semantic) {}
    public record Reference(long id, long offerRevision, int configurationRevision, int candidateVersion,
                            String algorithm, String vocabulary, Instant evaluatedAt, String source,
                            JsonNode summary, List<JsonNode> profiles) {}
    public record Current(long offerRevision, String state, Reference assessment) {}
    public record Selection(long id, int candidateVersion, Instant evaluatedAt, AssessmentBatch.Status status) {}
    public record Legacy(long id, UUID profileId, int profileRevision, Integer configurationRevision,
                         Integer candidateVersion, Instant evaluatedAt, String source, String algorithm,
                         Double matchingScore, Double priorityScore, String band) {}

    static long append(JdbcTemplate jdbc, ObjectMapper json, UUID offerId, long offerRevision,
                       AssessmentBatch batch, boolean automated) {
        var primary = batch.primary();
        if (batch.semantic() != null && (batch.semantic().offerRevision() != offerRevision
                || batch.semantic().candidateVersion() != batch.candidateVersion()))
            throw new IllegalArgumentException("Invalid semantic assessment provenance");
        var summary = new StoredSummary(batch.status(), batch.requirements(), batch.primaryProfile(), batch.selectionOrder(),
                batch.semanticAvailable(), batch.semantic());
        var restrictions = primary == null ? null : primary.restrictions();
        var evaluated = batch.evaluatedAt().atOffset(ZoneOffset.UTC);
        String source = automated ? "AUTOMATED" : "MANUAL";
        long id = jdbc.queryForObject("""
                INSERT INTO offer_assessment_batch (offer_id, offer_revision_id, configuration_revision,
                    configuration_activation_version, candidate_profile_version, candidate_activation_version,
                    algorithm_version, vocabulary_version, evaluated_at, evaluation_source, status, primary_profile_id,
                    route_instant, route_pending, route_digest, summary)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?::jsonb) RETURNING id
                """, Long.class, offerId, offerRevision, batch.configurationRevision(), batch.configurationActivation(),
                batch.candidateVersion(), batch.candidateActivation(), batch.algorithm(), batch.vocabulary(), evaluated,
                source, batch.status().name(), primary == null ? null : primary.profileId(),
                automated && restrictions != null && restrictions.instant(), automated && restrictions != null && restrictions.pending(),
                automated && restrictions != null && restrictions.digest(), encode(json, summary));

        for (var assessment : batch.assessments()) {
            jdbc.update("""
                    INSERT INTO offer_assessment (offer_id, search_profile_id, search_profile_revision, candidate_profile_version,
                        configuration_revision, algorithm_version, evaluated_at, evaluation_source, match_score, priority_score,
                        band, evidence, offer_revision_id, batch_id, vocabulary_version)
                    VALUES (?,?,?,?,?,?,?,?,?,?,?,?::jsonb,?,?,?)
                    """, offerId, assessment.profileId(), assessment.profileRevision(), batch.candidateVersion(),
                    batch.configurationRevision(), batch.algorithm(), evaluated, source, assessment.matchingScore(),
                    assessment.priorityScore(), assessment.band() == null ? "UNKNOWN" : assessment.band().name(),
                    encode(json, assessment), offerRevision, id, batch.vocabulary());
        }
        return id;
    }

    @Transactional
    public long saveManual(UUID offerId, long offerRevision, AssessmentBatch batch) {
        return append(jdbc, json, offerId, offerRevision, batch, false);
    }

    public Optional<Current> current(UUID offerId) {
        return jdbc.query("""
                SELECT l.current_revision_id, b.id,
                    COALESCE(b.offer_revision_id = l.current_revision_id
                        AND b.configuration_revision = c.revision AND b.configuration_activation_version = c.activation_version
                        AND b.candidate_profile_version = p.version AND b.candidate_activation_version = p.activation_version,
                        FALSE) AS current
                FROM offer_lifecycle l LEFT JOIN offer_assessment_batch b ON b.id = l.current_assessment_batch_id
                LEFT JOIN active_configuration c ON c.singleton LEFT JOIN active_candidate_profile p ON p.singleton
                WHERE l.offer_id = ?
                """, (rs, row) -> new CurrentKey(rs.getLong(1), rs.getObject(2, Long.class), rs.getBoolean(3)), offerId)
                .stream().findFirst().map(key -> new Current(key.offerRevision(), key.batch() == null ? "NONE"
                    : key.current() ? "CURRENT" : "STALE", key.batch() == null ? null : detail(key.batch())));
    }

    public List<Reference> history(UUID offerId, long offerRevision, long before, int limit) {
        return jdbc.query("""
                SELECT * FROM offer_assessment_batch WHERE offer_id=? AND offer_revision_id=? AND id<?
                ORDER BY id DESC LIMIT ?
                """, (rs, row) -> read(rs), offerId, offerRevision, before, limit)
                .stream().map(this::attachProfiles).toList();
    }

    public Optional<Selection> selection(UUID offerId, long offerRevision, long assessmentId) {
        return jdbc.query("""
                SELECT id, candidate_profile_version, evaluated_at, status FROM offer_assessment_batch
                WHERE offer_id=? AND offer_revision_id=? AND id=?
                """, (rs, row) -> new Selection(rs.getLong("id"), rs.getInt("candidate_profile_version"),
                rs.getObject("evaluated_at", OffsetDateTime.class).toInstant(),
                AssessmentBatch.Status.valueOf(rs.getString("status"))), offerId, offerRevision, assessmentId).stream().findFirst();
    }

    public List<Legacy> legacy(UUID offerId, long before, int limit) {
        return jdbc.query("""
                SELECT * FROM offer_assessment WHERE offer_id=? AND batch_id IS NULL AND id<?
                ORDER BY id DESC LIMIT ?
                """, (rs, row) -> new Legacy(rs.getLong("id"), rs.getObject("search_profile_id", UUID.class),
                rs.getInt("search_profile_revision"), rs.getObject("configuration_revision", Integer.class),
                rs.getObject("candidate_profile_version", Integer.class), rs.getObject("evaluated_at", OffsetDateTime.class).toInstant(),
                rs.getString("evaluation_source"), rs.getString("algorithm_version"), rs.getObject("match_score", Double.class),
                rs.getObject("priority_score", Double.class), rs.getString("band")), offerId, before, limit);
    }

    private Reference detail(long id) {
        return attachProfiles(jdbc.queryForObject("SELECT * FROM offer_assessment_batch WHERE id=?", (rs, row) -> read(rs), id));
    }

    private Reference attachProfiles(Reference reference) {
        var rows = jdbc.query("""
                SELECT a.evidence FROM offer_assessment a JOIN search_profile p ON p.id=a.search_profile_id
                WHERE a.batch_id=? ORDER BY p.profile_key
                """, (rs, row) -> decode(rs.getString(1)), reference.id());
        return new Reference(reference.id(), reference.offerRevision(), reference.configurationRevision(), reference.candidateVersion(),
                reference.algorithm(), reference.vocabulary(), reference.evaluatedAt(), reference.source(), reference.summary(), rows);
    }

    private Reference read(ResultSet rs) throws SQLException {
        return new Reference(rs.getLong("id"), rs.getLong("offer_revision_id"), rs.getInt("configuration_revision"),
                rs.getInt("candidate_profile_version"), rs.getString("algorithm_version"), rs.getString("vocabulary_version"),
                rs.getObject("evaluated_at", OffsetDateTime.class).toInstant(), rs.getString("evaluation_source"),
                decode(rs.getString("summary")), List.of());
    }

    private JsonNode decode(String raw) {
        try {
            return json.readTree(raw);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Invalid stored assessment evidence", e);
        }
    }

    private static String encode(ObjectMapper json, Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Invalid structured assessment", e);
        }
    }

    private record CurrentKey(long offerRevision, Long batch, boolean current) {}
}
