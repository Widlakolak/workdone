package com.workdone.backend.joboffer.eligibility;

import com.workdone.backend.configuration.ConfigurationException;
import com.workdone.backend.configuration.ConfigurationStore;
import com.workdone.backend.configuration.SearchProfile;
import com.workdone.backend.joboffer.storage.OfferStore;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/admin/eligibility")
@RequiredArgsConstructor
public class EligibilityController {
    private final OfferStore offers;
    private final ConfigurationStore configurations;
    private final Clock clock;

    @ModelAttribute
    void disableCache(HttpServletResponse response) { response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store"); }

    public record ProfileResult(SearchProfile.Key profile, int profileRevision, Eligibility.Result eligibility) {}
    public record Preview(UUID offerId, long offerRevision, int configurationRevision, List<ProfileResult> profiles) {}

    @GetMapping("/{offerId}/revisions/{offerRevision}")
    public Preview preview(@PathVariable UUID offerId, @PathVariable long offerRevision,
                           @RequestParam(required = false) Integer configurationRevision) {
        if (offerRevision < 1 || configurationRevision != null && configurationRevision < 1)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        var offer = offers.findRevision(offerId, offerRevision)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        try {
            var revision = configurationRevision == null ? configurations.active().revision()
                    : configurations.revision(configurationRevision);
            var results = new ArrayList<ProfileResult>();
            var now = clock.instant();
            var context = new EligibilityEvaluator.Context(LocalDate.ofInstant(now, clock.getZone()), null, 7, now);
            var configuration = revision.configuration();
            for (var key : SearchProfile.Key.values()) {
                var profile = configurations.profile(key, configuration.profiles().get(key));
                if (!profile.settings().enabled()) continue;
                results.add(new ProfileResult(key, profile.revision(),
                        EligibilityEvaluator.evaluate(offer, profile.effective(configuration.settings()), context)));
            }
            return new Preview(offerId, offerRevision, revision.revision(), List.copyOf(results));
        } catch (ConfigurationException error) {
            throw new ResponseStatusException(error.reason() == ConfigurationException.Reason.NOT_FOUND
                    ? HttpStatus.NOT_FOUND : HttpStatus.BAD_REQUEST);
        }
    }
}
