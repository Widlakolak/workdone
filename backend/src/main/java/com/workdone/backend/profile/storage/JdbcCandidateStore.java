package com.workdone.backend.profile.storage;

import com.fasterxml.jackson.core.type.TypeReference;
import com.workdone.backend.profile.domain.CandidateDocuments.*;
import com.workdone.backend.profile.domain.CandidateFact;
import com.workdone.backend.profile.domain.CandidateReview;
import com.workdone.backend.profile.domain.CandidateReview.Entry;
import com.workdone.backend.profile.parser.DocumentInventory;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import static com.workdone.backend.profile.domain.CandidateDocuments.PARSER_VERSION;
import static com.workdone.backend.profile.domain.CandidateReview.SCHEMA_VERSION;
import static com.workdone.backend.profile.storage.CandidateConflict.Reason.*;

@Repository
@Profile("!test")
@DependsOnDatabaseInitialization
public class JdbcCandidateStore implements CandidateStore {
    static final int WRITER_LOCK = 574403011;
    public static final int REPRESENTATION_VERSION = 1;
    private static final TypeReference<List<CandidateFact>> PROPOSALS = new TypeReference<>() {};
    private static final TypeReference<ApplicationMetadata> APPLICATION = new TypeReference<>() {};
    private static final TypeReference<List<Entry>> ENTRIES = new TypeReference<>() {};
    private static final String DOCUMENT_FIELDS = """
            r.id, r.document_id, r.content_sha256, r.byte_count, r.detected_at, r.format,
            r.document_type, r.extraction_state, r.parser_version, r.first_relative_ref
            """;

    private final JdbcTemplate jdbc;
    private final CandidateJson json;

    public JdbcCandidateStore(JdbcTemplate jdbc, CandidateJson json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public Optional<Draft> draft() {
        return jdbc.query("SELECT revision, updated_at, entries::text FROM candidate_draft WHERE singleton", (rs, row) -> {
            List<Entry> entries = json.read(rs.getString(3), ENTRIES);
            return new Draft(rs.getLong(1), SCHEMA_VERSION, instant(rs, "updated_at"), entries, CandidateReview.conflicts(entries));
        }).stream().findFirst();
    }

    @Override
    @Transactional
    public Draft edit(Edit update) {
        lock();
        var previous = requireDraft(update.expectedRevision());
        var entries = validate(() -> CandidateReview.normalize(update.entries()));
        verifyEvidence(entries);
        writeDraft(previous.revision(), entries);
        return draft().orElseThrow();
    }

    @Override
    @Transactional
    public ScanResult saveScan(long expectedRevision, List<Observation> observations) {
        lock();
        var previous = requireDraft(expectedRevision);
        var discovered = new ArrayList<Entry>();
        var seenPaths = new String[observations.size()];
        var unique = new HashSet<UUID>();
        var summaries = new ArrayList<DocumentSummary>();
        int changes = 0;
        int extracted = 0;
        int needsReview = 0;
        int failed = 0;
        for (int i = 0; i < observations.size(); i++) {
            var observation = observations.get(i);
            seenPaths[i] = observation.relativeRef();
            if (observation.state() != SourceState.AVAILABLE) {
                changes += writeSource(observation, null);
                needsReview++;
                summaries.add(new DocumentSummary(observation.relativeRef(), observation.key() == null ? null : observation.key().format(),
                        observation.state(), null, null, 0, observation.diagnostic() == null ? List.of() : List.of(observation.diagnostic())));
                continue;
            }
            var content = revision(observation.key().sha256()).orElseGet(() -> insertRevision(observation));
            changes += writeSource(observation, content.id());
            var currentExtraction = observation.extraction();
            var diagnostics = currentExtraction == null ? List.of(Diagnostic.CACHED_REVISION) : currentExtraction.diagnostics();
            summaries.add(new DocumentSummary(observation.relativeRef(), content.format(), observation.state(), content.id(),
                    content.extraction().state(), content.extraction().proposals().size(), diagnostics));
            if (!unique.add(content.id())) continue;
            switch (content.extraction().state()) {
                case EXTRACTED -> extracted++;
                case REVIEW_REQUIRED -> needsReview++;
                case FAILED, LIMITED -> failed++;
            }
            var origin = new CandidateReview.Evidence(CandidateReview.Origin.DOCUMENT, content.id());
            content.extraction().proposals().forEach(fact -> discovered.add(new Entry(fact, List.of(origin), CandidateReview.Decision.PROPOSED)));
        }
        changes += jdbc.update(connection -> {
            var update = connection.prepareStatement("""
                    UPDATE candidate_document_source SET state='UNAVAILABLE', detected_at=statement_timestamp()
                    WHERE state <> 'UNAVAILABLE' AND NOT (relative_ref = ANY (?))
                    """);
            update.setArray(1, connection.createArrayOf("text", seenPaths));
            return update;
        });
        var merged = validate(() -> CandidateReview.mergeScan(previous.entries(), discovered));
        if (previous.revision() == 0 || !merged.entries().equals(previous.entries()) || changes != 0)
            writeDraft(previous.revision(), merged.entries());
        return new ScanResult(observations.size(), changes, extracted, needsReview, failed,
                merged.omittedEntries(), merged.omittedEvidence(), List.copyOf(summaries));
    }

    private record Content(UUID id, Format format, Extraction extraction) {}

    private Optional<Content> revision(String hash) {
        return jdbc.query("""
                SELECT id, format, document_type, extraction_state, proposals::text FROM candidate_document_revision
                WHERE content_sha256=? AND parser_version=?
                """, (rs, row) -> new Content(rs.getObject(1, UUID.class), Format.valueOf(rs.getString(2)),
                new Extraction(DocumentType.valueOf(rs.getString(3)), ExtractionState.valueOf(rs.getString(4)),
                        json.read(rs.getString(5), PROPOSALS))), hash, PARSER_VERSION).stream().findFirst();
    }

    @Override
    public boolean hasRevision(String hash) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM candidate_document_revision WHERE content_sha256=? AND parser_version=?)
                """, Boolean.class, hash, PARSER_VERSION));
    }

    private Content insertRevision(Observation observation) {
        var document = jdbc.query("""
                SELECT document_id FROM candidate_document_revision WHERE content_sha256=?
                ORDER BY parser_version DESC LIMIT 1
                """, (rs, row) -> rs.getObject(1, UUID.class), observation.key().sha256()).stream().findFirst()
                .or(() -> jdbc.query("""
                        SELECT r.document_id FROM candidate_document_source s JOIN candidate_document_revision r ON r.id=s.revision_id
                        WHERE s.relative_ref=?
                        """, (rs, row) -> rs.getObject(1, UUID.class), observation.relativeRef()).stream().findFirst())
                .orElseGet(() -> jdbc.queryForObject("INSERT INTO candidate_document DEFAULT VALUES RETURNING id", UUID.class));
        var extraction = observation.extraction();
        if (extraction == null) throw new IllegalStateException("Missing candidate extraction");
        var id = jdbc.queryForObject("""
                INSERT INTO candidate_document_revision (document_id, content_sha256, byte_count, format,
                    document_type, extraction_state, parser_version, first_relative_ref, proposals, application_metadata)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb) RETURNING id
                """, UUID.class, document, observation.key().sha256(), observation.byteCount(), observation.key().format().name(),
                extraction.type().name(), extraction.state().name(), PARSER_VERSION, observation.relativeRef(),
                json.write(extraction.proposals(), PROPOSALS), extraction.application() == null ? null : json.write(extraction.application()));
        return new Content(id, observation.key().format(), extraction);
    }

    private int writeSource(Observation observation, UUID revision) {
        return jdbc.update("""
                INSERT INTO candidate_document_source (relative_ref, revision_id, state) VALUES (?, ?, ?)
                ON CONFLICT (relative_ref) DO UPDATE SET revision_id=coalesce(EXCLUDED.revision_id,candidate_document_source.revision_id),
                    state=EXCLUDED.state, detected_at=statement_timestamp()
                WHERE candidate_document_source.state IS DISTINCT FROM EXCLUDED.state OR
                    (EXCLUDED.revision_id IS NOT NULL AND candidate_document_source.revision_id IS DISTINCT FROM EXCLUDED.revision_id)
                """, observation.relativeRef(), revision, observation.state().name());
    }

    @Override
    public List<Source> sources(int limit, int offset) {
        if (limit < 1 || limit > 50 || offset < 0 || offset > 10_000) throw new CandidateConflict(VALIDATION);
        return List.copyOf(jdbc.query("SELECT s.relative_ref, s.state, s.detected_at AS source_detected_at, " + DOCUMENT_FIELDS + """
                FROM candidate_document_source s LEFT JOIN candidate_document_revision r ON r.id=s.revision_id
                ORDER BY s.relative_ref LIMIT ? OFFSET ?
                """, (rs, row) -> new Source(rs.getString("relative_ref"), SourceState.valueOf(rs.getString("state")),
                instant(rs, "source_detected_at"), rs.getObject("id") == null ? null : document(rs)), limit, offset));
    }

    @Override
    public Revision documentRevision(UUID id) {
        return jdbc.query("SELECT " + DOCUMENT_FIELDS + " FROM candidate_document_revision r WHERE r.id=?",
                (rs, row) -> document(rs), id).stream().findFirst().orElseThrow(() -> new CandidateConflict(MISSING));
    }

    @Override
    public List<ApplicationDocument> applicationDocuments() {
        return jdbc.query("SELECT " + DOCUMENT_FIELDS + """
                , s.relative_ref, r.application_metadata::text, c.classification, r.proposals::text
                FROM (SELECT revision_id, min(relative_ref COLLATE "C") AS relative_ref FROM candidate_document_source
                    WHERE state='AVAILABLE' GROUP BY revision_id) s
                JOIN candidate_document_revision r ON r.id=s.revision_id
                LEFT JOIN candidate_document_classification c ON c.revision_id=r.id
                ORDER BY s.relative_ref
                """, (rs, row) -> {
            String metadata = rs.getString("application_metadata");
            String classification = rs.getString("classification");
            return new ApplicationDocument(rs.getString("relative_ref"), document(rs),
                    metadata == null ? null : json.read(metadata, APPLICATION),
                    classification == null ? null : Classification.valueOf(classification),
                    json.read(rs.getString("proposals"), PROPOSALS));
        });
    }

    @Override
    @Transactional
    public void confirmClassification(UUID revisionId, Classification classification) {
        if (classification == null) throw new CandidateConflict(VALIDATION);
        lock();
        var target = jdbc.query("""
                SELECT r.application_metadata IS NOT NULL FROM candidate_document_revision r
                WHERE r.id=? AND EXISTS (SELECT 1 FROM candidate_document_source s
                    WHERE s.revision_id=r.id AND s.state='AVAILABLE')
                """, (rs, row) -> rs.getBoolean(1), revisionId).stream().findFirst()
                .orElseThrow(() -> new CandidateConflict(MISSING));
        if (classification == Classification.CV && !target) throw new CandidateConflict(VALIDATION);
        jdbc.update("""
                INSERT INTO candidate_document_classification (revision_id, classification) VALUES (?, ?)
                ON CONFLICT (revision_id) DO UPDATE SET classification=EXCLUDED.classification
                """, revisionId, classification.name());
    }

    @Override
    @Transactional
    public Pointer approve(Approval approval) {
        lock();
        var draft = requireDraft(approval.expectedRevision());
        requireActivation(approval.expectedActivationVersion());
        var entries = validate(() -> CandidateReview.approved(draft.entries()));
        verifyEvidence(entries);
        entries = entries.stream().sorted(Comparator.comparing(json::write)).toList();
        String contents = json.write(entries, ENTRIES);
        String hash = DocumentInventory.sha256((REPRESENTATION_VERSION + "\n" + contents).getBytes(StandardCharsets.UTF_8));
        Integer version = jdbc.query("SELECT version FROM candidate_approved WHERE content_sha256=?", (rs, row) -> rs.getInt(1), hash)
                .stream().findFirst().orElse(null);
        if (version == null) {
            version = jdbc.queryForObject("SELECT coalesce(max(version),0)+1 FROM candidate_profile_version", Integer.class);
            jdbc.update("INSERT INTO candidate_profile_version (version, facts) VALUES (?, jsonb_build_object('entries',?::jsonb))", version, contents);
            for (UUID evidence : evidence(entries)) {
                jdbc.update("INSERT INTO candidate_approved_document (version, revision_id) VALUES (?, ?)", version, evidence);
            }
            jdbc.update("""
                    INSERT INTO candidate_approved (version, schema_version, representation_version, content_sha256)
                    VALUES (?, ?, ?, ?)
                    """, version, SCHEMA_VERSION, REPRESENTATION_VERSION, hash);
        }
        return select(version, approval.expectedActivationVersion());
    }

    @Override
    @Transactional
    public Pointer restore(int version, Restore restore) {
        lock();
        requireActivation(restore.expectedActivationVersion());
        version(version);
        return select(version, restore.expectedActivationVersion());
    }

    private Pointer select(int version, long expected) {
        var current = active().orElse(null);
        if (current != null && current.version() == version) return current;
        if (expected == 0) {
            jdbc.update("INSERT INTO active_candidate_profile (version) VALUES (?)", version);
        } else {
            if (jdbc.update("""
                    UPDATE active_candidate_profile SET version=?, activation_version=activation_version+1
                    WHERE singleton AND activation_version=?
                    """, version, expected) != 1) throw new CandidateConflict(REVISION);
        }
        return new Pointer(version, expected + 1);
    }

    private void requireActivation(long expected) {
        if (expected < 0) throw new CandidateConflict(VALIDATION);
        if (active().map(Pointer::activationVersion).orElse(0L) != expected) throw new CandidateConflict(REVISION);
    }

    @Override
    public Optional<Pointer> active() {
        return jdbc.query("SELECT version, activation_version FROM active_candidate_profile WHERE singleton",
                (rs, row) -> new Pointer(rs.getInt(1), rs.getLong(2))).stream().findFirst();
    }

    @Override
    public Version version(int version) {
        return jdbc.query("""
                SELECT v.version, v.created_at, a.schema_version, a.representation_version, (v.facts->'entries')::text
                FROM candidate_approved a JOIN candidate_profile_version v USING (version) WHERE v.version=?
                """, (rs, row) -> new Version(rs.getInt(1), rs.getInt(3), rs.getInt(4), instant(rs, "created_at"),
                List.copyOf(json.read(rs.getString(5), ENTRIES))), version).stream().findFirst()
                .orElseThrow(() -> new CandidateConflict(MISSING));
    }

    @Override
    public List<Summary> history(int limit, int before) {
        if (limit < 1 || limit > 50 || before < 1) throw new CandidateConflict(VALIDATION);
        return List.copyOf(jdbc.query("""
                SELECT v.version, v.created_at, a.schema_version FROM candidate_approved a JOIN candidate_profile_version v USING (version)
                WHERE v.version < ? ORDER BY v.version DESC LIMIT ?
                """, (rs, row) -> new Summary(rs.getInt(1), rs.getInt(3), instant(rs, "created_at")), before, limit));
    }

    private Draft requireDraft(long expected) {
        var current = draft().orElseGet(() -> new Draft(0, SCHEMA_VERSION, null, List.of(), List.of()));
        if (expected < 0) throw new CandidateConflict(VALIDATION);
        if (current.revision() != expected) throw new CandidateConflict(REVISION);
        return current;
    }

    private void writeDraft(long previous, List<Entry> entries) {
        jdbc.update("""
                INSERT INTO candidate_draft (revision, schema_version, entries) VALUES (?, ?, ?::jsonb)
                ON CONFLICT (singleton) DO UPDATE SET revision=EXCLUDED.revision,
                    updated_at=statement_timestamp(), entries=EXCLUDED.entries
                """, previous + 1, SCHEMA_VERSION, json.write(entries, ENTRIES));
        jdbc.update("DELETE FROM candidate_draft_document");
        for (UUID id : evidence(entries)) jdbc.update("INSERT INTO candidate_draft_document (revision_id) VALUES (?)", id);
    }

    private void verifyEvidence(List<Entry> entries) {
        for (UUID id : evidence(entries)) documentRevision(id);
    }

    private static List<UUID> evidence(List<Entry> entries) {
        return entries.stream().flatMap(entry -> entry.evidence().stream()).map(CandidateReview.Evidence::documentRevision)
                .filter(java.util.Objects::nonNull).distinct().sorted().toList();
    }

    private static <T> T validate(Supplier<T> validation) {
        try {
            return validation.get();
        } catch (IllegalArgumentException e) {
            throw new CandidateConflict(VALIDATION);
        }
    }

    private void lock() {
        jdbc.execute("SET LOCAL lock_timeout='5s'");
        jdbc.query("SELECT pg_advisory_xact_lock(?)", ps -> ps.setInt(1, WRITER_LOCK), rs -> {});
    }

    private static Revision document(ResultSet rs) throws SQLException {
        return new Revision(rs.getObject("id", UUID.class), rs.getObject("document_id", UUID.class), rs.getString("content_sha256"),
                rs.getInt("byte_count"), instant(rs, "detected_at"), Format.valueOf(rs.getString("format")),
                DocumentType.valueOf(rs.getString("document_type")), ExtractionState.valueOf(rs.getString("extraction_state")),
                rs.getInt("parser_version"), rs.getString("first_relative_ref"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, OffsetDateTime.class).toInstant();
    }
}
