package com.workdone.backend.joboffer.matching;

import com.workdone.backend.ai.embedding.LocalHashEmbeddingModel;
import com.workdone.backend.ai.storage.InMemoryEmbeddingCacheStore;
import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.model.LocationPolicy;
import com.workdone.backend.common.util.OfferContentBuilder;
import com.workdone.backend.common.util.ProviderRunMetrics;
import com.workdone.backend.configuration.LegacySettings;
import com.workdone.backend.configuration.Preferences;
import com.workdone.backend.configuration.SearchProfile;
import com.workdone.backend.configuration.SettingsSnapshot;
import com.workdone.backend.joboffer.analysis.DynamicConfigService;
import com.workdone.backend.joboffer.analysis.FreshnessSignalService;
import com.workdone.backend.joboffer.analysis.JuniorSignalService;
import com.workdone.backend.joboffer.analysis.LocationGuard;
import com.workdone.backend.joboffer.analysis.MatchingBand;
import com.workdone.backend.joboffer.analysis.LocationSignalService;
import com.workdone.backend.joboffer.analysis.MustHaveGroupConfig;
import com.workdone.backend.joboffer.analysis.OfferClassificationService;
import com.workdone.backend.joboffer.analysis.OfferEmbeddingService;
import com.workdone.backend.joboffer.analysis.OfferFingerprintFactory;
import com.workdone.backend.joboffer.analysis.OfferMatchingService;
import com.workdone.backend.joboffer.analysis.OfferPriorityService;
import com.workdone.backend.joboffer.analysis.ScoreThresholds;
import com.workdone.backend.joboffer.ingestion.JobProvider;
import com.workdone.backend.joboffer.ingestion.JobSearchParametersProvider;
import com.workdone.backend.joboffer.ingestion.SearchContext;
import com.workdone.backend.joboffer.ingestion.SearchPlanner;
import com.workdone.backend.joboffer.orchestration.OfferEnricher;
import com.workdone.backend.joboffer.orchestration.OfferProcessor;
import com.workdone.backend.joboffer.storage.OfferVectorStore;
import com.workdone.backend.profile.domain.CandidateFact;
import com.workdone.backend.profile.domain.CandidateReview;
import com.workdone.backend.profile.storage.CandidateStore;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static com.workdone.backend.configuration.Preferences.*;
import static com.workdone.backend.configuration.SearchProfile.Key.*;
import com.workdone.backend.joboffer.matching.OfflineMatchingCorpus.Query;
import static com.workdone.backend.profile.domain.CandidateFact.*;

final class OfflineMatchingScenario {
    static final String VERSION = "quality-context-v1";
    static final Instant AT = Instant.parse("2026-12-01T12:00:00Z");
    private static final LegacySettings LEGACY = new LegacySettings(ScoreThresholds.DEFAULTS, List.of(),
            List.of(new LocationPolicy("Warsaw", true, true, false, 1)), true, false, "junior");
    private static final Location LOCATION = new Location(List.of(WorkMode.REMOTE, WorkMode.HYBRID),
            List.of("PL"), List.of("PL"), null, List.of(new City("Warsaw", "PL", List.of(WorkMode.HYBRID), 1, false)),
            1, Relocation.UNWILLING, null, null, null, null, "PL", null);
    private static final SettingsSnapshot GLOBAL = new SettingsSnapshot(1, LEGACY,
            new Preferences(LOCATION, null,
                    new Experience(null, List.of(Seniority.MID, Seniority.SENIOR), null, null, null, 0, null, null), null),
            null, SettingsSnapshot.MatchingMode.STRUCTURED_V1);
    private static final List<SearchProfile.Revision> PROFILES = List.of(
            profile(JAVA_BACKEND, Query.JAVA, Priority.MAIN, false, null),
            profile(INTEGRATION_AUTOMATION, Query.INTEGRATION, Priority.HIGH, false, null),
            profile(QA_TESTING, Query.QA, Priority.HIGH, false, List.of()),
            profile(FREELANCE_DEVELOPER, Query.PROJECT, Priority.MAIN, true, null),
            profile(AI_TRAINING_EVALUATION, Query.AI, Priority.HIGH, false, null));
    private static final CandidateStore.Version CANDIDATE = new CandidateStore.Version(1, 1, 1, AT, List.of(
            accepted(new Employment("Synthetic employer", "Java Backend Developer", Collaboration.EMPLOYMENT,
                    new DateValue("2021-01-01", Precision.DAY), new DateValue("2024-12-31", Precision.DAY), false,
                    List.of("API testing"), List.of("Java", "Spring Boot", "REST API")), true),
            accepted(new Employment("Synthetic employer", "AI Response Evaluator", Collaboration.EMPLOYMENT,
                    null, null, false, List.of("Quality review"), List.of()), true),
            accepted(new Skill("SQL", List.of(), SkillCategory.DATABASE, Context.PERSONAL_PROJECT, 18, null), false),
            accepted(new Project("Synthetic reporting project", "Consolidating weekly reports", List.of("Regression testing"),
                    List.of("SQL"), null), false),
            accepted(new Language("English", Proficiency.B2), false)));

    static final AssessmentEngine.Context STRUCTURED = new AssessmentEngine.Context(1, null, CANDIDATE, null, AT,
            PROFILES.stream().map(profile -> new AssessmentEngine.Profile(profile, profile.effective(GLOBAL))).toList(), null);

    // One synthetic market and a plan-only provider. Fixture hits stand in for observed search results.
    private static final JobProvider PLAN_ONLY = new JobProvider() {
        @Override public String sourceName() { return "SYNTHETIC"; }
        @Override public List<JobOfferRecord> fetchOffers(SearchContext search, ProviderRunMetrics metrics) {
            throw new UnsupportedOperationException();
        }
    };

    record Plan(List<SearchContext> criteria, List<SearchContext> selected) {
        static Plan from(List<SearchContext> criteria) {
            var selected = SearchPlanner.plan(List.of(PLAN_ONLY), criteria, new ProviderRunMetrics()).stream()
                    .map(SearchPlanner.Request::query).toList();
            return new Plan(criteria, selected);
        }
    }

    static Plan structuredPlan() {
        return Plan.from(SearchPlanner.structured(GLOBAL, PROFILES, List.of(new SearchPlanner.Market("PL", false))));
    }

    static final class Legacy {
        private final DynamicConfigService config = new DynamicConfigService(null, null);
        private final MustHaveGroupConfig groups = new MustHaveGroupConfig();
        private final LocalHashEmbeddingModel model = new LocalHashEmbeddingModel();
        private final OfferEmbeddingService embeddings = new OfferEmbeddingService(model, new OfferContentBuilder(),
                new InMemoryEmbeddingCacheStore());
        private final float[] candidate = model.embed(CandidateReview.matchingText(CANDIDATE.entries()));
        private final OfferEnricher enricher = new OfferEnricher(new OfferFingerprintFactory());
        private final OfferProcessor processor;

        Legacy() {
            var matching = new OfferMatchingService(groups, config);
            var location = new LocationSignalService(new LocationGuard(config));
            var priority = new OfferPriorityService(new JuniorSignalService(), location, new FreshnessSignalService(), matching);
            processor = new OfferProcessor(new OfferVectorStore(null, null), new OfferClassificationService(config),
                    priority, null, matching, config);
        }

        Plan plan() {
            try (var ignored = config.pinLegacySettings(LEGACY)) {
                return Plan.from(new JobSearchParametersProvider(config, groups).getContexts());
            }
        }

        record Graded(double priority, MatchingBand band) {}

        Graded grade(JobOfferRecord raw) {
            try (var ignored = config.pinLegacySettings(LEGACY)) {
                var offer = enricher.cleanAndEnrich(raw);
                var prepared = processor.prepare(offer, candidate, embeddings.embedOffer(offer));
                if (prepared == null) return null;
                var graded = processor.grade(prepared);
                return new Graded(graded.priorityScore(), processor.band(graded));
            }
        }

    }

    private static SearchProfile.Revision profile(SearchProfile.Key key, Query query, Priority priority,
                                                  boolean freelance, List<Route> routes) {
        var minimum = new Money(BigDecimal.valueOf(freelance ? 2500 : 8000), "PLN",
                freelance ? Period.FIXED_PROJECT : Period.MONTHLY, freelance ? Basis.INVOICE : Basis.GROSS,
                freelance ? Contract.FREELANCE : Contract.EMPLOYMENT);
        var rule = new SalaryRule(minimum, null, freelance ? Vat.EXCLUDED : null, false, null, null, null, false);
        var operations = new Operations(null, !freelance, freelance, routes);
        var settings = new SearchProfile.Settings(1, key.name(), true, priority, List.of(key),
                new Criteria(List.of(query.keyword), null, null, null),
                new Preferences(null, new Remuneration(null, null, null, null, List.of(rule)), null, operations));
        var id = UUID.nameUUIDFromBytes(key.name().getBytes(StandardCharsets.UTF_8));
        return new SearchProfile.Revision(key, id, AT, 1, AT, settings);
    }

    private static CandidateReview.Entry accepted(CandidateFact fact, boolean documented) {
        return new CandidateReview.Entry(fact, List.of(new CandidateReview.Evidence(
                documented ? CandidateReview.Origin.DOCUMENT : CandidateReview.Origin.OWNER,
                documented ? new UUID(0, 1) : null)), CandidateReview.Decision.ACCEPTED);
    }

    private OfflineMatchingScenario() {}
}
