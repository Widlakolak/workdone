package com.workdone.backend.joboffer.manual;

import com.workdone.backend.joboffer.storage.ManualOfferImports;
import com.workdone.backend.joboffer.storage.NfjLeadHandoff;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

@RestController
@Profile("!test")
@RequestMapping("/api/admin/offers")
@RequiredArgsConstructor
public class ManualOfferController {
    static final int MAX_BODY_BYTES = 64 * 1024;
    private final ManualOfferImports imports;
    private final ManualOfferJson json;
    private final NfjLeadHandoff nfjLeadHandoff;

    @ModelAttribute
    void privateResponse(HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
    }

    @PostMapping(value = "/import", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ManualOfferImports.Result> create(HttpServletRequest request) throws IOException {
        return response(imports.create(payload(request)));
    }

    @PostMapping(value = "/gmail/nofluffjobs/{externalId}/handoff", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<NfjLeadHandoff.Result> handoff(@PathVariable String externalId, HttpServletRequest request)
            throws IOException {
        var result = nfjLeadHandoff.submit(externalId, payload(request));
        var status = !result.replayed() && result.observation() == NfjLeadHandoff.Outcome.CREATED
                ? HttpStatus.CREATED : HttpStatus.OK;
        return ResponseEntity.status(status).body(result);
    }

    @GetMapping("/imports")
    public List<ManualOfferImports.Result> list(@RequestParam(required = false) UUID after,
                                                @RequestParam(defaultValue = "20") int limit) {
        return imports.list(after, limit);
    }

    @GetMapping("/imports/{importId}")
    public ManualOfferImports.Detail get(@PathVariable UUID importId) {
        return imports.get(importId);
    }

    @PostMapping(value = "/imports/{importId}/complete", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ManualOfferImports.Result> complete(@PathVariable UUID importId,
            @RequestParam int expectedDraftVersion, HttpServletRequest request) throws IOException {
        return response(imports.complete(importId, expectedDraftVersion, payload(request)));
    }

    @PostMapping("/imports/{importId}/cancel")
    public ManualOfferImports.Result cancel(@PathVariable UUID importId) {
        return imports.cancel(importId);
    }

    @PostMapping(value = "/{offerId}/revisions", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ManualOfferImports.Result> revise(@PathVariable UUID offerId,
            @RequestParam long expectedRevision, HttpServletRequest request) throws IOException {
        return response(imports.revise(offerId, expectedRevision, payload(request)));
    }

    private ResponseEntity<ManualOfferImports.Result> response(ManualOfferImports.Result result) {
        var status = switch (result.state()) {
            case DRAFT -> HttpStatus.ACCEPTED;
            case COMPLETED -> result.duplicate() ? HttpStatus.OK : HttpStatus.CREATED;
            case CANCELLED -> HttpStatus.OK;
        };
        return ResponseEntity.status(status).body(result);
    }

    private ManualOfferRequest payload(HttpServletRequest request) throws IOException {
        if (request.getContentLengthLong() > MAX_BODY_BYTES) throw oversized();
        byte[] body = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
        if (body.length > MAX_BODY_BYTES) throw oversized();
        return json.readRequest(body);
    }

    private ManualOfferException oversized() {
        return new ManualOfferException(HttpStatus.CONTENT_TOO_LARGE, "BODY_TOO_LARGE");
    }

    public record Error(String code) {}

    @ExceptionHandler(ManualOfferException.class)
    ResponseEntity<Error> manualError(ManualOfferException error) {
        return ResponseEntity.status(error.getStatus()).body(new Error(error.getCode()));
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class, IllegalStateException.class})
    ResponseEntity<Error> unavailable() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(new Error("IMPORT_UNAVAILABLE"));
    }
}
