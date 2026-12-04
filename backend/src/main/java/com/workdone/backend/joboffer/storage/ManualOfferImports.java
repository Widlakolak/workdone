package com.workdone.backend.joboffer.storage;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.workdone.backend.joboffer.analysis.TechStackExtractor;
import com.workdone.backend.joboffer.manual.ManualOfferException;
import com.workdone.backend.joboffer.manual.ManualOfferJson;
import com.workdone.backend.joboffer.manual.ManualOfferRequest;
import com.workdone.backend.joboffer.orchestration.OfferEnricher;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import static com.workdone.backend.joboffer.manual.ManualOfferException.*;

@Service
@Profile("!test")
@RequiredArgsConstructor
public class ManualOfferImports {
    private static final UUID FIRST_PAGE = new UUID(0, 0);
    static final int MAX_DRAFTS = 100;
    private static final int MAX_PAGE_SIZE = 50;
    private static final String COLUMNS = """
            id, state, source_url, source_platform, draft_version,
            offer_id, offer_revision, observation, completion_key, created_at, completed_at
            """;

    private final JdbcOfferStore offers;
    private final JdbcTemplate jdbc;
    private final ManualOfferJson json;
    private final TechStackExtractor extractor;
    private final OfferEnricher enricher;

    public enum State { DRAFT, COMPLETED, CANCELLED }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Result(UUID importId, State state, UUID offerId, Long offerRevision, OfferStore.ObservationState observation,
                         boolean duplicate, Integer draftVersion, List<String> missing,
                         String sourceUrl, String sourcePlatform, OffsetDateTime createdAt, OffsetDateTime importedAt) {}

    public record Detail(Result result, ManualOfferRequest draft) {}

    private record Row(Result result, ManualOfferRequest draft, String completionKey) {
        Result response(boolean repeated) {
            return new Result(result.importId(), result.state(), result.offerId(), result.offerRevision(),
                    repeated && result.state() == State.COMPLETED ? OfferStore.ObservationState.UNCHANGED : result.observation(),
                    repeated || result.duplicate(), result.draftVersion(), result.missing(),
                    result.sourceUrl(), result.sourcePlatform(), result.createdAt(), result.importedAt());
        }
    }

    @Transactional
    public Result create(ManualOfferRequest request) {
        offers.lockIdentity();
        String canonical = OfferIdentity.manualCanonicalUrl(request.sourceUrl());
        if (!request.missing().isEmpty()) {
            if (canonical == null) throw invalid("DESCRIPTION");
            var existing = openDraft(canonical);
            if (existing != null) return existing.response(true);
            Integer open = jdbc.queryForObject("SELECT count(*) FROM manual_offer_import WHERE state = 'DRAFT'", Integer.class);
            if (open >= MAX_DRAFTS) throw conflict("DRAFT_LIMIT");
            return jdbc.queryForObject("""
                    INSERT INTO manual_offer_import (state, source_url, canonical_url, source_platform, draft)
                    VALUES ('DRAFT', ?, ?, ?, ?::jsonb) RETURNING %s, draft
                    """.formatted(COLUMNS), this::read, request.sourceUrl(), canonical, request.sourcePlatform(),
                    json.write(request)).response(false);
        }
        var observation = observe(request, null, null);
        return receipt(request, observation);
    }

    public List<Result> list(UUID after, int limit) {
        if (limit < 1 || limit > MAX_PAGE_SIZE) throw invalid("LIMIT");
        return jdbc.query("""
                SELECT %s, NULL::jsonb AS draft FROM manual_offer_import WHERE id > ? ORDER BY id LIMIT ?
                """.formatted(COLUMNS), (rs, row) -> read(rs, row).result(), after == null ? FIRST_PAGE : after, limit);
    }

    public Detail get(UUID id) {
        var row = byId(id);
        return new Detail(row.result(), row.draft());
    }

    @Transactional
    public Result complete(UUID id, int expectedDraftVersion, ManualOfferRequest replacement) {
        if (expectedDraftVersion < 1) throw invalid("DRAFT_VERSION");
        offers.lockIdentity();
        var row = byId(id);
        String key = json.key(replacement);
        if (row.result().state() == State.COMPLETED && key.equals(row.completionKey())) return row.response(true);
        requireDraft(row);
        if (row.result().draftVersion() != expectedDraftVersion) {
            throw conflict("DRAFT_VERSION_CONFLICT");
        }

        var request = replacement.empty() ? row.draft() : replacement;
        if (request.sourceUrl() == null) request = request.withSourceUrl(row.result().sourceUrl());
        if (!request.missing().isEmpty()) {
            if (request.equals(row.draft())) return row.response(true);
            String canonical = OfferIdentity.manualCanonicalUrl(request.sourceUrl());
            var other = openDraft(canonical);
            if (other != null && !id.equals(other.result().importId())) throw conflict("DRAFT_URL_CONFLICT");
            return jdbc.queryForObject("""
                    UPDATE manual_offer_import SET source_url = ?, canonical_url = ?, source_platform = ?,
                        draft = ?::jsonb, draft_version = draft_version + 1
                    WHERE id = ? RETURNING %s, draft
                    """.formatted(COLUMNS), this::read, request.sourceUrl(), canonical, request.sourcePlatform(),
                    json.write(request), id).response(false);
        }

        var observation = observe(request, null, null);
        return jdbc.queryForObject("""
                UPDATE manual_offer_import SET state = 'COMPLETED', source_url = ?, source_platform = ?,
                    canonical_url = NULL, draft = NULL, offer_id = ?, offer_revision = ?, observation = ?,
                    completion_key = ?, completed_at = statement_timestamp()
                WHERE id = ? RETURNING %s, draft
                """.formatted(COLUMNS), this::read, request.sourceUrl(), request.sourcePlatform(), observation.offerId(),
                observation.revisionId(), observation.state().name(), key, id).response(false);
    }

    @Transactional
    public Result cancel(UUID id) {
        offers.lockIdentity();
        var row = byId(id);
        if (row.result().state() == State.CANCELLED) return row.response(true);
        requireDraft(row);
        return jdbc.queryForObject("""
                UPDATE manual_offer_import SET state = 'CANCELLED', canonical_url = NULL, draft = NULL
                WHERE id = ? RETURNING %s, draft
                """.formatted(COLUMNS), this::read, id).response(false);
    }

    @Transactional
    public Result revise(UUID offerId, long expectedRevision, ManualOfferRequest request) {
        if (expectedRevision < 1) throw invalid("OFFER_REVISION");
        offers.lockIdentity();
        var previous = offers.findRevision(offerId, expectedRevision)
                .orElseThrow(() -> offers.exists(offerId) ? conflict("OFFER_REVISION_CONFLICT") : missing());
        if (request.sourceUrl() == null) request = request.withSourceUrl(previous.sourceUrl());
        if (!request.missing().isEmpty()) throw invalid("OFFER_CONTENT");
        return receipt(request, observe(request, offerId, expectedRevision));
    }

    private OfferStore.Observation observe(ManualOfferRequest request, UUID target, Long expectedRevision) {
        var offer = enricher.withSimilarityHint(request.toOffer(extractor));
        var observation = offers.observeManual(offer, request.sourceUrl() == null ? json.key(request) : null,
                target, expectedRevision);
        return switch (observation.state()) {
            case CONFLICT -> throw conflict("OFFER_IDENTITY_OR_REVISION_CONFLICT");
            case INVALID -> throw invalid("OFFER_CONTENT");
            default -> observation;
        };
    }

    private Result receipt(ManualOfferRequest request, OfferStore.Observation observation) {
        var existing = jdbc.query("""
                SELECT %s, draft FROM manual_offer_import WHERE offer_id = ? AND offer_revision = ?
                  AND source_url IS NOT DISTINCT FROM ? AND source_platform IS NOT DISTINCT FROM ?
                ORDER BY created_at, id LIMIT 1
                """.formatted(COLUMNS), this::read, observation.offerId(), observation.revisionId(),
                request.sourceUrl(), request.sourcePlatform()).stream().findFirst().orElse(null);
        if (existing != null) return existing.response(true);
        return jdbc.queryForObject("""
                INSERT INTO manual_offer_import
                    (state, source_url, source_platform, offer_id, offer_revision, observation, completed_at)
                VALUES ('COMPLETED', ?, ?, ?, ?, ?, statement_timestamp()) RETURNING %s, draft
                """.formatted(COLUMNS), this::read, request.sourceUrl(), request.sourcePlatform(),
                observation.offerId(), observation.revisionId(), observation.state().name()).response(false);
    }

    private Row openDraft(String canonical) {
        return jdbc.query("SELECT " + COLUMNS + ", draft FROM manual_offer_import WHERE canonical_url = ? AND state = 'DRAFT'",
                this::read, canonical).stream().findFirst().orElse(null);
    }

    private Row byId(UUID id) {
        return jdbc.query("SELECT " + COLUMNS + ", draft FROM manual_offer_import WHERE id = ?", this::read, id)
                .stream().findFirst().orElseThrow(ManualOfferException::missing);
    }

    private void requireDraft(Row row) {
        if (row.result().state() != State.DRAFT) throw conflict("IMPORT_CLOSED");
    }

    private Row read(ResultSet rs, int index) throws SQLException {
        var state = State.valueOf(rs.getString("state"));
        String stored = rs.getString("draft");
        var draft = stored == null ? null : json.readStored(stored);
        String observation = rs.getString("observation");
        var result = new Result(rs.getObject("id", UUID.class), state, rs.getObject("offer_id", UUID.class),
                rs.getObject("offer_revision", Long.class), observation == null ? null : OfferStore.ObservationState.valueOf(observation),
                Objects.equals(observation, "UNCHANGED"), state == State.DRAFT ? rs.getInt("draft_version") : null,
                draft == null ? null : draft.missing(), rs.getString("source_url"), rs.getString("source_platform"),
                rs.getObject("created_at", OffsetDateTime.class), rs.getObject("completed_at", OffsetDateTime.class));
        return new Row(result, draft, rs.getString("completion_key"));
    }
}
