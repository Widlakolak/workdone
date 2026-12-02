package com.workdone.backend.joboffer.analysis;

import com.workdone.backend.configuration.ConfigurationException;
import com.workdone.backend.configuration.ConfigurationJson;
import com.workdone.backend.configuration.ConfigurationStore;
import com.workdone.backend.configuration.SearchProfile;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/admin/config")
@RequiredArgsConstructor
public class ConfigController {
    private static final int MAX_REQUEST_BYTES = 48 * 1024;
    private final DynamicConfigService dynamicConfigService;
    private final ConfigurationStore store;
    private final ConfigurationJson json;

    @ModelAttribute
    void disableCache(HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
    }

    @GetMapping("/status")
    public Map<String, Object> status() {
        var active = dynamicConfigService.active();
        var legacy = active.revision().configuration().settings().legacy();
        var thresholds = legacy.thresholds();
        return Map.of(
                "semanticThreshold", thresholds.semantic(), "instantThreshold", thresholds.instant(),
                "digestThreshold", thresholds.digest(), "archiveThreshold", thresholds.archive(),
                "mustHaveKeywords", legacy.mustHaveKeywords(), "allowRemoteSearch", legacy.allowRemoteSearch(),
                "preferredSeniority", legacy.preferredSeniority(), "bestOfferFallbackEnabled", legacy.bestOfferFallbackEnabled(),
                "revision", active.revision().revision(), "activationVersion", active.activationVersion());
    }

    @PostMapping("/update")
    public ResponseEntity<String> update(@RequestParam String param, @RequestParam String value,
            @RequestParam(required = false) Long expectedActivationVersion) {
        var result = dynamicConfigService.updateConfig(param, value, expectedActivationVersion);
        return result.accepted() ? ResponseEntity.ok(result.message()) : ResponseEntity.badRequest().body(result.message());
    }

    @GetMapping("/active")
    public ConfigurationStore.Active active() { return store.active(); }

    @GetMapping("/revisions")
    public List<ConfigurationStore.RevisionSummary> history(@RequestParam(defaultValue = "20") int limit,
            @RequestParam(defaultValue = "2147483647") int before) { return store.history(limit, before); }

    @GetMapping("/revisions/{revision}")
    public ConfigurationStore.Revision revision(@PathVariable int revision) { return store.revision(revision); }

    @PostMapping(value = "/revisions", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public ConfigurationStore.Revision create(HttpServletRequest request) throws IOException {
        return store.create(payload(request, ConfigurationStore.Draft.class));
    }

    @PostMapping(value = "/revisions/{revision}/activate", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ConfigurationStore.Active activate(@PathVariable int revision, HttpServletRequest request) throws IOException {
        return store.activate(revision, payload(request, ConfigurationStore.Activation.class).expectedActivationVersion());
    }

    @GetMapping("/profiles")
    public List<SearchProfile.Revision> profiles() { return store.profiles(); }

    @GetMapping("/profiles/{key}/revisions/{revision}")
    public SearchProfile.Revision profile(@PathVariable SearchProfile.Key key, @PathVariable int revision) {
        return store.profile(key, revision);
    }

    @GetMapping("/revisions/{revision}/profiles/{key}")
    public SearchProfile.Settings effectiveProfile(@PathVariable int revision, @PathVariable SearchProfile.Key key) {
        var configuration = store.revision(revision).configuration();
        return store.profile(key, configuration.profiles().get(key)).effective(configuration.settings());
    }

    @PostMapping(value = "/profiles/{key}/revisions", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public SearchProfile.Revision createProfile(@PathVariable SearchProfile.Key key, HttpServletRequest request) throws IOException {
        return store.createProfile(key, payload(request, SearchProfile.NewRevision.class));
    }

    private <T> T payload(HttpServletRequest request, Class<T> type) throws IOException {
        if (request.getContentLengthLong() > MAX_REQUEST_BYTES) throw new IllegalArgumentException();
        byte[] body = request.getInputStream().readNBytes(MAX_REQUEST_BYTES + 1);
        if (body.length > MAX_REQUEST_BYTES) throw new IllegalArgumentException();
        return json.request(body, type);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<String> invalid() { return ResponseEntity.badRequest().body("Nieprawidłowa wartość konfiguracji."); }

    @ExceptionHandler(ConfigurationException.class)
    ResponseEntity<String> revisionError(ConfigurationException error) {
        var status = switch (error.reason()) {
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case CONFLICT -> HttpStatus.CONFLICT;
            case INVALID -> HttpStatus.BAD_REQUEST;
        };
        return ResponseEntity.status(status).body(error.getMessage());
    }

    @ExceptionHandler({DataAccessException.class, IllegalStateException.class})
    ResponseEntity<String> unavailable() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body("Konfiguracja jest niedostępna.");
    }
}
