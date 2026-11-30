package com.workdone.backend.joboffer.analysis;

import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/admin/config")
@RequiredArgsConstructor
public class ConfigController {

    private final DynamicConfigService dynamicConfigService;

    @GetMapping("/status")
    public Map<String, Object> getStatus() {
        ScoreThresholds thresholds = dynamicConfigService.getThresholds();
        return Map.of(
                "semanticThreshold", thresholds.semantic(),
                "instantThreshold", thresholds.instant(),
                "digestThreshold", thresholds.digest(),
                "archiveThreshold", thresholds.archive(),
                "mustHaveKeywords", dynamicConfigService.getMustHaveKeywords(),
                "allowRemoteSearch", dynamicConfigService.isAllowRemoteSearch(),
                "preferredSeniority", dynamicConfigService.getPreferredSeniority()
        );
    }

    @PostMapping("/update")
    public ResponseEntity<String> update(@RequestParam String param, @RequestParam String value) {
        var result = dynamicConfigService.updateConfig(param, value);
        return result.accepted() ? ResponseEntity.ok(result.message()) : ResponseEntity.badRequest().body(result.message());
    }
}
