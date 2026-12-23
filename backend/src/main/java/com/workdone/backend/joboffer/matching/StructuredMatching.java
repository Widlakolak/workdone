package com.workdone.backend.joboffer.matching;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.configuration.ConfigurationStore;
import com.workdone.backend.configuration.Preferences;
import com.workdone.backend.configuration.SearchProfile;
import com.workdone.backend.joboffer.ingestion.SearchContext;
import com.workdone.backend.joboffer.ingestion.SearchPlanner;
import com.workdone.backend.profile.storage.CandidateStore;
import com.workdone.backend.joboffer.matching.semantic.SemanticService;
import com.workdone.backend.joboffer.storage.OfferStore;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Service
public class StructuredMatching {
    private final ConfigurationStore configurations;
    private final CandidateStore candidates;
    private final Clock clock;
    private final AssessmentEngine engine = new AssessmentEngine();
    private final SemanticService semantic;

    public StructuredMatching(ConfigurationStore configurations, CandidateStore candidates, Clock clock, SemanticService semantic) {
        this.configurations = configurations;
        this.candidates = candidates;
        this.clock = clock;
        this.semantic = semantic;
    }

    public record Cycle(int configurationRevision, int enabledProfiles, Integer candidateVersion,
                        AssessmentEngine.Context context, List<SearchContext> searches) {
        public Cycle { searches = List.copyOf(searches); }
        public boolean usable() { return !searches.isEmpty(); }
    }

    public Cycle pin(ConfigurationStore.Active active) {
        var now = clock.instant();
        var approved = candidates.active().orElse(null);
        var revision = active.revision();
        var profiles = profiles(revision);
        var contexts = profiles.stream().flatMap(profile -> SearchPlanner.structured(revision.configuration().settings(),
                        List.of(profile.revision()), markets(profile.settings().preferences().location())).stream())
                .toList();
        var context = approved == null || contexts.isEmpty() ? null : new AssessmentEngine.Context(revision.revision(),
                active.activationVersion(), candidates.version(approved.version()), approved.activationVersion(), now, profiles, null);
        return new Cycle(revision.revision(), profiles.size(), approved == null ? null : approved.version(), context, contexts);
    }

    public AssessmentBatch evaluate(JobOfferRecord offer, AssessmentEngine.Context context) {
        return engine.evaluate(offer, context);
    }

    public SemanticService.Run semanticRun() {
        return semantic.startRun(false);
    }

    public AssessmentBatch enrich(OfferStore.Claim claim, AssessmentBatch batch, AssessmentEngine.Context context,
                                  SemanticService.Run run) {
        return engine.enrich(claim.offer(), batch, (offer, deterministic) ->
                semantic.evaluate(offer, claim.revisionId(), deterministic, context.candidate(), run, claim.leaseUntil()));
    }

    public SemanticService.Health semanticHealth() {
        return semantic.health();
    }

    public AssessmentBatch preview(JobOfferRecord offer, int configurationRevision, int candidateVersion) {
        return engine.evaluate(offer, previewContext(configurationRevision, candidateVersion));
    }

    public Optional<AssessmentBatch> reassess(JobOfferRecord offer) {
        var active = configurations.active();
        var revision = active.revision();
        return candidates.active().map(candidate -> engine.evaluate(offer, new AssessmentEngine.Context(
                revision.revision(), active.activationVersion(), candidates.version(candidate.version()),
                candidate.activationVersion(), clock.instant(), profiles(revision), null)));
    }

    public Optional<AssessmentBatch> previewWithActiveProfile(JobOfferRecord offer) {
        var active = configurations.active();
        return candidates.active().map(candidate -> preview(offer, active.revision().revision(), candidate.version()));
    }

    public AssessmentBatch semanticPreview(JobOfferRecord offer, long offerRevision, int configurationRevision, int candidateVersion) {
        var context = previewContext(configurationRevision, candidateVersion);
        return engine.enrich(offer, engine.evaluate(offer, context), (record, deterministic) ->
                semantic.evaluate(record, offerRevision, deterministic, context.candidate(), semantic.startRun(true), null));
    }

    private AssessmentEngine.Context previewContext(int configurationRevision, int candidateVersion) {
        var revision = configurations.revision(configurationRevision);
        var candidate = candidates.version(candidateVersion);
        return new AssessmentEngine.Context(revision.revision(), null, candidate, null,
                clock.instant(), profiles(revision), null);
    }

    private List<AssessmentEngine.Profile> profiles(ConfigurationStore.Revision revision) {
        var selection = revision.configuration();
        var enabled = new ArrayList<AssessmentEngine.Profile>();
        for (var key : SearchProfile.Key.values()) {
            var profile = configurations.profile(key, selection.profiles().get(key));
            if (profile.settings().enabled()) enabled.add(new AssessmentEngine.Profile(profile, profile.effective(selection.settings())));
        }
        return List.copyOf(enabled);
    }

    private static List<SearchPlanner.Market> markets(Preferences.Location location) {
        if (location == null) return List.of();
        var result = new ArrayList<SearchPlanner.Market>();
        var modes = location.workModes() == null ? List.<Preferences.WorkMode>of() : location.workModes();
        var countries = location.countriesAllowed() == null ? location.preferredCountries() : location.countriesAllowed();
        if (countries != null) for (String country : countries) {
            if (modes.contains(Preferences.WorkMode.REMOTE)) result.add(new SearchPlanner.Market(country, true));
            if (modes.contains(Preferences.WorkMode.HYBRID) || modes.contains(Preferences.WorkMode.ONSITE))
                result.add(new SearchPlanner.Market(country, false));
        }
        if (location.cities() != null) for (var city : location.cities()) {
            if (Boolean.TRUE.equals(city.emergencyOnly())) continue;
            var cityModes = city.modes() == null ? modes : city.modes();
            if (cityModes.contains(Preferences.WorkMode.REMOTE)) result.add(new SearchPlanner.Market(city.name(), true));
            if (cityModes.contains(Preferences.WorkMode.HYBRID) || cityModes.contains(Preferences.WorkMode.ONSITE))
                result.add(new SearchPlanner.Market(city.name(), false));
        }
        return result.stream().distinct().limit(12).toList();
    }
}
