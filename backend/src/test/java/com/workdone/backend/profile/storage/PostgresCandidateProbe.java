package com.workdone.backend.profile.storage;

import com.workdone.backend.ai.embedding.LocalHashEmbeddingModel;
import com.workdone.backend.profile.domain.CandidateDocuments.*;
import com.workdone.backend.profile.domain.CandidateFact;
import com.workdone.backend.profile.domain.CandidateReview;
import com.workdone.backend.profile.parser.DocumentInventory;
import com.workdone.backend.profile.service.CandidateProfileService;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import static com.workdone.backend.profile.domain.CandidateFact.*;
import static com.workdone.backend.profile.domain.CandidateReview.*;
import static com.workdone.backend.profile.storage.CandidateStore.*;

public final class PostgresCandidateProbe {
    private final CandidateStore store;
    private final JdbcTemplate jdbc;

    private PostgresCandidateProbe(CandidateStore store, JdbcTemplate jdbc) {
        this.store = store;
        this.jdbc = jdbc;
    }

    public static void main(String[] args) throws Exception {
        var env = System.getenv();
        var ds = new DriverManagerDataSource("jdbc:postgresql://" + env.get("DB_HOST") + ":"
                + env.get("DB_PORT") + "/" + env.get("DB_NAME"), env.get("DB_USERNAME"), env.get("DB_PASSWORD"));
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(DataSource.class, () -> ds);
            context.registerBean(JdbcTemplate.class, () -> new JdbcTemplate(ds));
            context.registerBean(JdbcTransactionManager.class, () -> new JdbcTransactionManager(ds));
            context.register(Transactions.class, CandidateJson.class, JdbcCandidateStore.class);
            context.refresh();
            new PostgresCandidateProbe(context.getBean(CandidateStore.class), context.getBean(JdbcTemplate.class)).verify();
        }
        System.out.println("Candidate PostgreSQL probe passed (identity, evidence, transactions, concurrency and activation).");
    }

    @EnableTransactionManagement
    static class Transactions {}

    private void verify() throws Exception {
        var initial = store.active().orElseThrow();
        var originalDraft = store.draft().orElseThrow();
        var originalEntries = store.version(initial.version()).entries();
        check(originalEntries.stream().anyMatch(entry -> entry.evidence().stream().anyMatch(ref -> ref.origin() == Origin.DOCUMENT)),
                "REST approval lost document evidence");
        check(store.approve(new Approval(originalDraft.revision(), initial.activationVersion())).equals(initial),
                "Identical approval changed the pointer or created history");
        var firstVector = new CandidateProfileService(store, null, new LocalHashEmbeddingModel(), null)
                .approvedRepresentation().orElseThrow().vector();
        check(firstVector.length == 1024, "Wrong approved feature dimensions");

        inventoryAndReview(initial);
        var draft = store.draft().orElseThrow();
        expect(CandidateConflict.class, () -> store.approve(new Approval(originalDraft.revision(), initial.activationVersion())));
        expect(CandidateConflict.class, () -> store.approve(new Approval(draft.revision(), initial.activationVersion())));
        var fabricated = new Entry(new Language("Synthetic Language", Proficiency.UNKNOWN),
                List.of(new Evidence(Origin.DOCUMENT, UUID.randomUUID())), Decision.ACCEPTED);
        expect(CandidateConflict.class, () -> store.edit(new Edit(draft.revision(), List.of(fabricated))));
        check(store.draft().orElseThrow().equals(draft), "Invalid evidence changed the draft");

        var repaired = new ArrayList<Entry>(originalEntries);
        repaired.add(new Entry(new Skill("Kotlin", List.of("Kotlin"), SkillCategory.LANGUAGE, Context.PERSONAL_PROJECT,
                null, null), List.of(new Evidence(Origin.OWNER, null)), Decision.ACCEPTED));
        Draft reviewed = editConcurrently(draft, repaired);
        verifyAtomicApproval(reviewed, initial);
        var next = store.approve(new Approval(reviewed.revision(), initial.activationVersion()));
        check(next.version() != initial.version() && store.history(10, Integer.MAX_VALUE).size() == 2, "New approved version missing");
        expect(org.springframework.dao.DataAccessException.class, () -> jdbc.update(
                "UPDATE candidate_profile_version SET facts='{}' WHERE version=?", next.version()));
        var knownEvidence = originalEntries.stream().flatMap(entry -> entry.evidence().stream())
                .map(Evidence::documentRevision).filter(java.util.Objects::nonNull).findFirst().orElseThrow();
        expect(org.springframework.dao.DataAccessException.class, () -> jdbc.update("""
                INSERT INTO candidate_approved_document (version, revision_id)
                SELECT ?, id FROM candidate_document_revision WHERE id<>? LIMIT 1
                """, next.version(), knownEvidence));
        expect(org.springframework.dao.DataAccessException.class, () -> jdbc.update(
                "DELETE FROM candidate_document_revision WHERE id=?", knownEvidence));
        var restored = store.restore(initial.version(), new Restore(next.activationVersion()));
        check(restored.version() == initial.version() && restored.activationVersion() > next.activationVersion(),
                "Restore did not switch the immutable pointer");
        var reloaded = new CandidateProfileService(store, null, new LocalHashEmbeddingModel(), null)
                .approvedRepresentation().orElseThrow();
        check(Arrays.equals(firstVector, reloaded.vector()), "Restored local vector is not deterministic");
    }

    private void inventoryAndReview(Pointer initial) {
        var existing = store.sources(50, 0).stream().filter(source -> source.state() == SourceState.AVAILABLE).toList();
        check(existing.size() == 1, "Expected the first REST fixture source");
        var original = existing.getFirst();
        var hash = original.revision().contentSha256();
        var previous = store.draft().orElseThrow();
        var originalFile = new Observation(original.relativeRef(), SourceState.AVAILABLE, new Key(hash, Format.TXT),
                original.revision().byteCount(), null);
        var renamed = new Observation("renamed-fixture.txt", SourceState.AVAILABLE, new Key(hash, Format.TXT),
                original.revision().byteCount(), null);
        store.saveScan(previous.revision(), List.of(originalFile, renamed));
        var first = store.draft().orElseThrow();
        check(store.saveScan(first.revision(), List.of(renamed)).changed() == 1, "Removed source not detected");
        check(source("renamed-fixture.txt").revision().id().equals(original.revision().id()), "Same bytes created independent evidence");
        check(source(original.relativeRef()).state() == SourceState.UNAVAILABLE, "Removed source lost availability state");
        var stable = store.draft().orElseThrow();
        check(store.saveScan(stable.revision(), List.of(renamed)).changed() == 0
                && store.draft().orElseThrow().equals(stable), "Unchanged scan produced a new draft");

        var newBytes = "synthetic-modified-document".getBytes(StandardCharsets.UTF_8);
        var newKey = new Key(DocumentInventory.sha256(newBytes), Format.TXT);
        var deferred = new Observation(renamed.relativeRef(), SourceState.DEFERRED, newKey, newBytes.length,
                null, Diagnostic.WORKER_TIMEOUT);
        var attempt = store.saveScan(stable.revision(), List.of(deferred));
        check(attempt.documents().getFirst().diagnostics().equals(List.of(Diagnostic.WORKER_TIMEOUT)),
                "Transient parser failure was not included in the private summary");
        check(!store.hasRevision(newKey.sha256()) && source(renamed.relativeRef()).revision().id().equals(original.revision().id()),
                "Transient parser failure replaced the last usable revision or blocked a future attempt");

        var metadata = new ApplicationMetadata(TextLanguage.EN, List.of());
        var replacement = new Observation(renamed.relativeRef(), SourceState.AVAILABLE, newKey, newBytes.length,
                new Extraction(DocumentType.UNKNOWN, ExtractionState.REVIEW_REQUIRED,
                        List.of(new CandidateFact.Language("English", Proficiency.B2)), List.of(), metadata));
        store.saveScan(store.draft().orElseThrow().revision(), List.of(replacement));
        var newRevision = source(renamed.relativeRef()).revision();
        check(newRevision.documentId().equals(original.revision().documentId()) && !newRevision.id().equals(original.revision().id()),
                "Modification failed to preserve document identity and exact revisions");
        var applicationDocument = store.applicationDocuments().getFirst();
        check(applicationDocument.needsClassification() && applicationDocument.metadata().equals(metadata)
                && applicationDocument.proposals().equals(replacement.extraction().proposals()), "Missing revision-specific document data");
        expect(CandidateConflict.class, () -> store.confirmClassification(original.revision().id(), Classification.CV));
        store.confirmClassification(newRevision.id(), Classification.CV);
        store.confirmClassification(newRevision.id(), Classification.CV);
        check(store.applicationDocuments().getFirst().isCv(), "Owner confirmation did not classify the available revision");
        store.confirmClassification(newRevision.id(), Classification.OTHER);
        check(!store.applicationDocuments().getFirst().isCv(), "An excluded attachment was still eligible as a CV");
        check(store.active().orElseThrow().equals(initial), "Discovery changed the approved profile");
        check(store.documentRevision(original.revision().id()).firstRelativeRef().equals(original.relativeRef()), "Historical provenance lost");
    }

    private Source source(String path) {
        return store.sources(50, 0).stream().filter(source -> source.relativeRef().equals(path)).findFirst().orElseThrow();
    }

    private Draft editConcurrently(Draft draft, List<Entry> repaired) throws Exception {
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<Boolean> update = () -> {
                start.await();
                try {
                    store.edit(new Edit(draft.revision(), repaired));
                    return true;
                } catch (CandidateConflict e) {
                    check(e.reason() == CandidateConflict.Reason.REVISION, "Unexpected concurrent write error");
                    return false;
                }
            };
            var first = executor.submit(update);
            var second = executor.submit(update);
            start.countDown();
            check(first.get() != second.get(), "Expected one successful edit with the same revision");
        }
        return store.draft().orElseThrow();
    }

    private void verifyAtomicApproval(Draft reviewed, Pointer initial) {
        jdbc.execute("""
                CREATE FUNCTION fixture_block_candidate_activation() RETURNS TRIGGER LANGUAGE plpgsql AS $$
                BEGIN RAISE EXCEPTION 'fixture activation failure'; END; $$;
                CREATE TRIGGER fixture_fail_candidate_activation BEFORE UPDATE ON active_candidate_profile
                FOR EACH ROW EXECUTE FUNCTION fixture_block_candidate_activation()
                """);
        try {
            expect(org.springframework.dao.DataAccessException.class,
                    () -> store.approve(new Approval(reviewed.revision(), initial.activationVersion())));
            check(store.active().orElseThrow().equals(initial) && store.history(10, Integer.MAX_VALUE).size() == 1,
                    "Partial candidate approval survived a transaction failure");
        } finally {
            jdbc.execute("DROP TRIGGER fixture_fail_candidate_activation ON active_candidate_profile");
            jdbc.execute("DROP FUNCTION fixture_block_candidate_activation()");
        }
    }

    private static void expect(Class<? extends RuntimeException> expected, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException error) {
            if (expected.isInstance(error)) return;
            throw new AssertionError("Unexpected failure type: " + error.getClass().getName(), error);
        }
        throw new AssertionError("Expected operation to fail");
    }

    private static void check(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }
}
