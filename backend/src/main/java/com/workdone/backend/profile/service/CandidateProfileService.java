package com.workdone.backend.profile.service;

import com.workdone.backend.ai.embedding.LocalHashEmbeddingModel;
import com.workdone.backend.common.config.WorkDoneProperties;
import com.workdone.backend.profile.domain.CandidateDocuments.ScanResult;
import com.workdone.backend.profile.domain.CandidateReview;
import com.workdone.backend.profile.parser.DocumentInventory;
import com.workdone.backend.profile.storage.CandidateConflict;
import com.workdone.backend.profile.storage.CandidateStore;
import com.workdone.backend.profile.storage.JdbcCandidateStore;
import jakarta.annotation.PreDestroy;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Optional;

@Service
public class CandidateProfileService {
    private static final org.slf4j.Logger log = LoggerFactory.getLogger(CandidateProfileService.class);
    public enum ScanState { IDLE, RUNNING, COMPLETE, FAILED, CONFLICT }

    public record ScanStatus(ScanState state, Instant startedAt, Instant finishedAt, ScanResult result) {}
    public record Status(CandidateStore.Pointer active, Long draftRevision, boolean pendingReview, ScanStatus scan) {}
    public record Representation(int version, int algorithmVersion, float[] vector) {
        public Representation { vector = vector.clone(); }

        @Override public float[] vector() { return vector.clone(); }
    }

    private final CandidateStore store;
    private final DocumentInventory inventory;
    private final LocalHashEmbeddingModel model;
    private final WorkDoneProperties properties;
    private volatile ScanStatus scan = new ScanStatus(ScanState.IDLE, null, null, null);
    private Thread scanner;
    private Representation cached;

    public CandidateProfileService(CandidateStore store, DocumentInventory inventory,
                                   LocalHashEmbeddingModel model, WorkDoneProperties properties) {
        this.store = store;
        this.inventory = inventory;
        this.model = model;
        this.properties = properties;
    }

    public synchronized ScanStatus initiateScan() {
        if (scanner != null && scanner.isAlive()) throw new CandidateConflict(CandidateConflict.Reason.SCANNING);
        if (properties.profile() == null || properties.profile().inputDirectory() == null
                || properties.profile().inputDirectory().isBlank()) throw new IllegalStateException("Profile input directory is unavailable");
        long revision = store.draft().map(CandidateStore.Draft::revision).orElse(0L);
        Path path = Path.of(properties.profile().inputDirectory());
        Instant started = Instant.now();
        var running = new ScanStatus(ScanState.RUNNING, started, null, null);
        scan = running;
        scanner = Thread.ofPlatform().daemon().name("candidate-document-scan").start(() -> performScan(path, revision, started));
        return running;
    }

    private void performScan(Path path, long revision, Instant started) {
        ScanState state = ScanState.FAILED;
        ScanResult result = null;
        try {
            var observations = inventory.scan(path, store::hasRevision);
            result = store.saveScan(revision, observations);
            state = ScanState.COMPLETE;
        } catch (CandidateConflict e) {
            if (e.reason() == CandidateConflict.Reason.REVISION) state = ScanState.CONFLICT;
            else log.warn("Candidate scan did not save its draft ({})", e.reason());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            Throwable cause = e;
            while (cause.getCause() != null && cause.getCause() != cause) cause = cause.getCause();
            log.warn("Candidate scan failed ({}, {})", e.getClass().getSimpleName(),
                    cause instanceof java.sql.SQLException sql ? sql.getSQLState() : cause.getClass().getSimpleName());
        } finally {
            scan = new ScanStatus(state, started, Instant.now(), result);
        }
    }

    public boolean refreshProfile() {
        try {
            initiateScan();
            return true;
        } catch (CandidateConflict e) {
            if (e.reason() == CandidateConflict.Reason.SCANNING) return false;
            throw e;
        }
    }

    public ScanStatus scanStatus() { return scan; }

    public Status status() {
        var active = store.active().orElse(null);
        var draft = store.draft().orElse(null);
        var currentScan = scan;
        var result = currentScan.result();
        boolean overflow = result != null && (result.omittedDraftEntries() > 0 || result.omittedEvidence() > 0);
        var pending = draft != null && (active == null || overflow || !draft.conflicts().isEmpty()
                || draft.entries().stream().anyMatch(entry -> entry.decision() == CandidateReview.Decision.PROPOSED));
        return new Status(active, draft == null ? null : draft.revision(), pending, currentScan);
    }

    public String privateStatus() {
        Status status = status();
        ScanResult result = status.scan().result();
        return "Profil kandydata: %s. Skan: %s. Dokumenty: %d, zmienione źródła: %d, odczytane: %d, do sprawdzenia: %d, błędy: %d. Oczekuje na przegląd: %s."
                .formatted(status.active() == null ? "brak zatwierdzonej wersji" : status.active().version(), status.scan().state(),
                        result == null ? 0 : result.discovered(), result == null ? 0 : result.changed(),
                        result == null ? 0 : result.extracted(), result == null ? 0 : result.reviewRequired(),
                        result == null ? 0 : result.failed(), status.pendingReview() ? "tak" : "nie");
    }

    public synchronized CandidateStore.Pointer approve(CandidateStore.Approval approval) {
        if (scanner != null && scanner.isAlive()) throw new CandidateConflict(CandidateConflict.Reason.SCANNING);
        return store.approve(approval);
    }

    public boolean hasApprovedProfile() { return store.active().isPresent(); }

    public synchronized Optional<Representation> approvedRepresentation() {
        var active = store.active().orElse(null);
        if (active == null) return Optional.empty();
        if (cached == null || active.version() != cached.version()) {
            var version = store.version(active.version());
            if (version.representationVersion() != JdbcCandidateStore.REPRESENTATION_VERSION)
                throw new IllegalStateException("Unsupported candidate representation");
            float[] vector = model.embed(CandidateReview.matchingText(version.entries()));
            if (vector.length != model.dimensions()) throw new IllegalStateException("Invalid candidate representation");
            cached = new Representation(version.version(), version.representationVersion(), vector);
        }
        return Optional.of(cached);
    }

    @PreDestroy
    synchronized void stopScan() {
        if (scanner != null) scanner.interrupt();
    }
}
