package com.workdone.backend.ai.model;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.cfg.CoercionAction;
import com.fasterxml.jackson.databind.cfg.CoercionInputShape;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.type.LogicalType;
import com.workdone.backend.ai.model.OfferAiDiagnostics.*;
import com.workdone.backend.joboffer.analysis.AiExecutionPolicy.ScanType;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeIn;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.io.IOException;
import java.time.Instant;
import java.util.UUID;

@SecurityScheme(name = "ownerToken", type = SecuritySchemeType.APIKEY, in = SecuritySchemeIn.HEADER,
        paramName = "X-WorkDone-Owner-Token")
@SecurityRequirement(name = "ownerToken")
@RestController
@RequestMapping("/api/admin/ai")
@RequiredArgsConstructor
public class OfferAiAdminController {
    private static final ObjectReader DECISION = JsonMapper.builder()
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .withCoercionConfig(LogicalType.Textual, config -> config
                    .setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
                    .setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
                    .setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail))
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .build().readerFor(OfferAiRelease.Decision.class);
    private final OfferAiDiagnostics diagnostics;
    private final OfferAiRelease releases;

    @GetMapping("/status")
    public AiStatus status() {
        return diagnostics.status();
    }

    @GetMapping("/budgets")
    public Budgets budgets() {
        return diagnostics.budgets();
    }

    @GetMapping("/cache")
    public Cache cache() {
        return diagnostics.cache();
    }

    @GetMapping("/attempts")
    public Page<Attempt> attempts(@RequestParam(required = false) OfferAiClient.Id provider,
                                  @RequestParam(required = false) String model,
                                  @RequestParam(required = false) State state,
                                  @RequestParam(required = false) ScanType scanType,
                                  @RequestParam(required = false) Instant from,
                                  @RequestParam(required = false) Instant to,
                                  @RequestParam(required = false) UUID before,
                                  @RequestParam(defaultValue = "20") int limit) {
        return diagnostics.attempts(provider, model, state, scanType, from, to, before, limit);
    }

    @GetMapping("/unresolved")
    public Page<Unresolved> unresolved(@RequestParam(required = false) UUID before,
                                        @RequestParam(defaultValue = "20") int limit) {
        return diagnostics.unresolved(before, limit);
    }

    @Operation(summary = "Zwolnij jedną wygasłą blokadę po weryfikacji wysyłki",
            requestBody = @RequestBody(required = true, content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = OfferAiRelease.Decision.class))),
            responses = {
                    @ApiResponse(responseCode = "204", description = "Zapisano decyzję i zwolniono blokadę"),
                    @ApiResponse(responseCode = "400", description = "Niepoprawna decyzja lub brak potwierdzenia"),
                    @ApiResponse(responseCode = "401", description = "Brak uwierzytelnienia właściciela"),
                    @ApiResponse(responseCode = "409", description = "Blokada aktywna lub nieaktualna"),
                    @ApiResponse(responseCode = "413", description = "Treść przekracza 4096 bajtów"),
                    @ApiResponse(responseCode = "503", description = "Baza jest niedostępna")
            })
    @PostMapping(value = "/unresolved/{attemptId}/release", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Void> release(@PathVariable UUID attemptId, HttpServletRequest request) throws IOException {
        byte[] body = request.getInputStream().readNBytes(4097);
        if (body.length > 4096) return ResponseEntity.status(HttpStatus.CONTENT_TOO_LARGE).build();
        OfferAiRelease.Decision decision = DECISION.readValue(body);
        if (decision == null) return ResponseEntity.badRequest().build();
        return releases.release(attemptId, decision) ? ResponseEntity.noContent().build()
                : ResponseEntity.status(HttpStatus.CONFLICT).build();
    }

    @ExceptionHandler({IllegalArgumentException.class, IOException.class, MethodArgumentTypeMismatchException.class})
    ResponseEntity<Void> invalid() {
        return ResponseEntity.badRequest().build();
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class, IllegalStateException.class})
    ResponseEntity<Void> unavailable() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
    }
}
