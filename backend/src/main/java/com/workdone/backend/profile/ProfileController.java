package com.workdone.backend.profile;

import com.workdone.backend.profile.domain.CandidateDocuments.Revision;
import com.workdone.backend.profile.domain.CandidateDocuments.Source;
import com.workdone.backend.profile.domain.CandidateDocuments.ApplicationMetadata;
import com.workdone.backend.profile.domain.CandidateDocuments.Classification;
import com.workdone.backend.profile.domain.CandidateDocuments.DocumentType;
import com.workdone.backend.profile.service.CandidateProfileService;
import com.workdone.backend.profile.storage.CandidateConflict;
import com.workdone.backend.profile.storage.CandidateJson;
import com.workdone.backend.profile.storage.CandidateStore;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/profile")
public class ProfileController {
    private static final int MAX_REQUEST_BYTES = 192 * 1024;
    private final CandidateProfileService service;
    private final CandidateStore store;
    private final CandidateJson json;

    public ProfileController(CandidateProfileService service, CandidateStore store, CandidateJson json) {
        this.service = service;
        this.store = store;
        this.json = json;
    }

    @ModelAttribute
    void privateResponse(HttpServletResponse response) { response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store"); }

    @GetMapping("/status")
    public CandidateProfileService.Status status() { return service.status(); }

    @PostMapping({"/scan", "/rebuild"})
    @ResponseStatus(HttpStatus.ACCEPTED)
    public CandidateProfileService.ScanStatus scan() { return service.initiateScan(); }

    @GetMapping("/scan")
    public CandidateProfileService.ScanStatus scanStatus() { return service.scanStatus(); }

    @GetMapping("/documents")
    public List<Source> documents(@RequestParam(defaultValue = "20") int limit, @RequestParam(defaultValue = "0") int offset) {
        return store.sources(limit, offset);
    }

    @GetMapping("/documents/revisions/{id}")
    public Revision document(@PathVariable UUID id) { return store.documentRevision(id); }

    public record ApplicationDocumentStatus(String name, UUID documentId, UUID revisionId, DocumentType detectedType,
                                            ApplicationMetadata metadata, Classification confirmation, boolean needsClassification) {}

    @GetMapping("/documents/application")
    public List<ApplicationDocumentStatus> applicationDocuments() {
        return store.applicationDocuments().stream().map(document -> new ApplicationDocumentStatus(document.relativeRef(),
                document.revision().documentId(), document.revision().id(), document.revision().documentType(),
                document.metadata(), document.confirmation(), document.needsClassification())).toList();
    }

    @PutMapping("/documents/revisions/{id}/classification")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void confirmClassification(@PathVariable UUID id, @RequestParam Classification classification) {
        store.confirmClassification(id, classification);
    }

    @GetMapping("/draft")
    public CandidateStore.Draft draft() {
        return store.draft().orElseThrow(() -> new CandidateConflict(CandidateConflict.Reason.MISSING));
    }

    @PostMapping(value = "/draft", consumes = MediaType.APPLICATION_JSON_VALUE)
    public CandidateStore.Draft edit(HttpServletRequest request) throws IOException {
        return store.edit(payload(request, CandidateStore.Edit.class));
    }

    @PostMapping(value = "/draft/approve", consumes = MediaType.APPLICATION_JSON_VALUE)
    public CandidateStore.Pointer approve(HttpServletRequest request) throws IOException {
        return service.approve(payload(request, CandidateStore.Approval.class));
    }

    @GetMapping("/active")
    public Map<String, Object> active() {
        var pointer = store.active().orElseThrow(() -> new CandidateConflict(CandidateConflict.Reason.MISSING));
        return Map.of("activationVersion", pointer.activationVersion(), "profile", store.version(pointer.version()));
    }

    @GetMapping("/versions")
    public List<CandidateStore.Summary> history(@RequestParam(defaultValue = "20") int limit,
                                               @RequestParam(defaultValue = "2147483647") int before) {
        return store.history(limit, before);
    }

    @GetMapping("/versions/{version}")
    public CandidateStore.Version version(@PathVariable int version) { return store.version(version); }

    @PostMapping(value = "/versions/{version}/activate", consumes = MediaType.APPLICATION_JSON_VALUE)
    public CandidateStore.Pointer restore(@PathVariable int version, HttpServletRequest request) throws IOException {
        return store.restore(version, payload(request, CandidateStore.Restore.class));
    }

    private <T> T payload(HttpServletRequest request, Class<T> target) throws IOException {
        if (request.getContentLengthLong() > MAX_REQUEST_BYTES) throw new CandidateConflict(CandidateConflict.Reason.VALIDATION);
        byte[] body = request.getInputStream().readNBytes(MAX_REQUEST_BYTES + 1);
        if (body.length > MAX_REQUEST_BYTES) throw new CandidateConflict(CandidateConflict.Reason.VALIDATION);
        return json.request(body, target);
    }

    @ExceptionHandler(CandidateConflict.class)
    ResponseEntity<String> candidateError(CandidateConflict error) {
        var status = switch (error.reason()) {
            case MISSING -> HttpStatus.NOT_FOUND;
            case REVISION, SCANNING -> HttpStatus.CONFLICT;
            case VALIDATION -> HttpStatus.BAD_REQUEST;
        };
        return ResponseEntity.status(status).body(error.getMessage());
    }

    @ExceptionHandler({DataAccessException.class, IllegalStateException.class})
    ResponseEntity<String> unavailable() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body("Profil kandydata jest niedostępny.");
    }
}
