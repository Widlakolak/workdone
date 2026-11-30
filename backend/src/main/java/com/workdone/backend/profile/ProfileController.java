package com.workdone.backend.profile;

import com.workdone.backend.profile.service.CandidateProfileService;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/profile")
public class ProfileController {

    private final CandidateProfileService profileService;

    public ProfileController(CandidateProfileService profileService) {
        this.profileService = profileService;
    }

    @PostMapping("/rebuild")
    public ResponseEntity<Map<String, Boolean>> rebuildProfile() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(Map.of("refreshed", profileService.refreshProfile()));
    }
}
