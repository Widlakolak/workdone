package com.workdone.backend.joboffer.orchestration;

import com.workdone.backend.ai.embedding.LocalHashEmbeddingModel;
import com.workdone.backend.ai.model.AiConfig;
import com.workdone.backend.ai.model.OfferAiProperties;
import com.workdone.backend.ai.storage.JdbcEmbeddingCacheStore;
import com.workdone.backend.common.config.WorkDoneProperties;
import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.model.SourceMetadata;
import com.workdone.backend.common.util.OfferContentBuilder;
import com.workdone.backend.common.util.ProviderErrorMetrics;
import com.workdone.backend.common.util.ProviderRunMetrics;
import com.workdone.backend.configuration.ConfigurationException;
import com.workdone.backend.configuration.ConfigurationJson;
import com.workdone.backend.configuration.ConfigurationStore;
import com.workdone.backend.configuration.JdbcConfigurationStore;
import com.workdone.backend.configuration.Preferences;
import com.workdone.backend.configuration.SearchProfile;
import com.workdone.backend.configuration.SettingsSnapshot;
import com.workdone.backend.joboffer.analysis.AiExecutionPolicy;
import com.workdone.backend.joboffer.analysis.DynamicConfigService;
import com.workdone.backend.joboffer.analysis.FreshnessSignalService;
import com.workdone.backend.joboffer.analysis.JuniorSignalService;
import com.workdone.backend.joboffer.analysis.LocationGuard;
import com.workdone.backend.joboffer.analysis.LocationSignalService;
import com.workdone.backend.joboffer.analysis.MustHaveGroupConfig;
import com.workdone.backend.joboffer.analysis.OfferAnalysisFacade;
import com.workdone.backend.joboffer.analysis.OfferClassificationService;
import com.workdone.backend.joboffer.analysis.OfferEmbeddingService;
import com.workdone.backend.joboffer.analysis.OfferFingerprintFactory;
import com.workdone.backend.joboffer.analysis.OfferMatchingService;
import com.workdone.backend.joboffer.analysis.OfferPriorityService;
import com.workdone.backend.joboffer.ingestion.JobProvider;
import com.workdone.backend.joboffer.ingestion.JobSearchParametersProvider;
import com.workdone.backend.joboffer.ingestion.SearchContext;
import com.workdone.backend.joboffer.matching.AssessmentBatch;
import com.workdone.backend.joboffer.matching.StructuredMatching;
import com.workdone.backend.joboffer.matching.semantic.SemanticService;
import com.workdone.backend.joboffer.matching.semantic.SemanticCache;
import com.workdone.backend.joboffer.matching.semantic.SemanticWorkerClient;
import com.workdone.backend.joboffer.matching.semantic.Embedding;
import com.workdone.backend.joboffer.matching.semantic.EmbeddingIdentity;
import com.workdone.backend.joboffer.notification.DiscordDestination;
import com.workdone.backend.joboffer.notification.OfferNotifications;
import com.workdone.backend.joboffer.storage.AssessmentHistory;
import com.workdone.backend.joboffer.storage.JdbcOfferStore;
import com.workdone.backend.joboffer.storage.OfferStore;
import com.workdone.backend.joboffer.storage.OfferVectorStore;
import com.workdone.backend.profile.domain.CandidateFact;
import com.workdone.backend.profile.domain.CandidateReview;
import com.workdone.backend.profile.service.CandidateProfileService;
import com.workdone.backend.profile.storage.CandidateJson;
import com.workdone.backend.profile.storage.CandidateStore;
import com.workdone.backend.profile.storage.JdbcCandidateStore;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.annotation.PersistenceExceptionTranslationPostProcessor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.orm.jpa.vendor.HibernateJpaDialect;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.util.DigestUtils;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executors;

import static com.workdone.backend.common.util.ProviderRunMetrics.Counter.REQUESTS;
import static com.workdone.backend.joboffer.storage.OfferStore.Completion.STALE;

public final class PostgresMatchingProbe {
    private static final String BASE = "https://jobs.test/stage-05a/";
    private final JdbcTemplate jdbc;
    private final OfferStore offers;
    private final CandidateStore candidates;
    private final ConfigurationStore configs;
    private final StructuredMatching matching;
    private final AssessmentHistory history;
    private final Clock clock;

    private PostgresMatchingProbe(AnnotationConfigApplicationContext context) {
        jdbc = context.getBean(JdbcTemplate.class);
        offers = context.getBean(OfferStore.class);
        candidates = context.getBean(CandidateStore.class);
        configs = context.getBean(ConfigurationStore.class);
        matching = context.getBean(StructuredMatching.class);
        history = context.getBean(AssessmentHistory.class);
        clock = context.getBean(Clock.class);
    }

    public static void main(String[] args) throws Exception {
        var env = System.getenv();
        var source = new DriverManagerDataSource("jdbc:postgresql://" + env.get("DB_HOST") + ":"
                + env.get("DB_PORT") + "/" + env.get("DB_NAME"), env.get("DB_USERNAME"), env.get("DB_PASSWORD"));
        boolean localInference = args.length == 1 && args[0].equals("legacy-inference");
        boolean legacy = localInference || (args.length == 1 && args[0].equals("legacy-cache"));
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(DataSource.class, () -> source);
            context.registerBean(JdbcTemplate.class, () -> new JdbcTemplate(source));
            context.registerBean(Clock.class, Clock::systemUTC);
            context.registerBean(JdbcTransactionManager.class, () -> new JdbcTransactionManager(source));
            context.registerBean(HibernateJpaDialect.class);
            context.registerBean(PersistenceExceptionTranslationPostProcessor.class);
            context.getEnvironment().getPropertySources().addFirst(new org.springframework.core.env.MapPropertySource(
                    "matching-fixture", java.util.Map.of("workdone.semantic.enabled", Boolean.toString(!legacy),
                            "workdone.discord.instant.enabled", Boolean.toString(!legacy))));
            var webhook = new WorkDoneProperties.Webhook(!legacy, null);
            context.registerBean(DiscordDestination.class, () -> new DiscordDestination(new WorkDoneProperties(
                    null, null, null, new WorkDoneProperties.Discord(null, null, webhook, webhook), null, null)));
            context.register(AiConfig.class, Transactions.class, JdbcOfferStore.class, JdbcConfigurationStore.class, ConfigurationJson.class,
                    JdbcCandidateStore.class, CandidateJson.class, StructuredMatching.class, AssessmentHistory.class,
                    SemanticService.class, SemanticCache.class, SemanticWorkerClient.class);
            context.refresh();
            var probe = new PostgresMatchingProbe(context);
            if (legacy) {
                probe.legacyCache(localInference);
                return;
            }
            if (args.length > 0) probe.restarted();
            else probe.run();
            semanticCache(context.getBean(SemanticCache.class), context.getBean(JdbcTemplate.class), args.length > 0);
        }
    }

    private void legacyCache(boolean localInference) {
        check(jdbc.queryForObject("""
                SELECT current_setting('server_version_num')::int / 10000 = 17
                   AND (SELECT max(version::int) FROM flyway_schema_history WHERE success) IN (24, 25, 26, 27)
                   AND NOT EXISTS (SELECT FROM offer_lifecycle)
                   AND NOT EXISTS (SELECT FROM active_candidate_profile)
                   AND NOT EXISTS (SELECT FROM embedding_cache)
                """, Boolean.class), "LEGACY cache probe requires a clean PG17 fixture with Flyway V24 through V27");

        var defaults = configs.active().revision().configuration();
        var legacy = defaults.settings().legacy().withMustHaveKeywords(List.of())
                .withAllowRemoteSearch(true).withBestOfferFallbackEnabled(false);
        var settings = new SettingsSnapshot(1, legacy, Preferences.EMPTY, null, SettingsSnapshot.MatchingMode.LEGACY);
        var active = activate(configs.create(new ConfigurationStore.Draft(settings, defaults.profiles())).revision());
        var approved = approveSynthetic();
        var observation = offers.observe(offer("legacy-cache").withLocation("Remote").withPublishedAt(null));
        check(observation.state() == OfferStore.ObservationState.CREATED, "Fixture offer was not created");
        var storedOffer = offers.findRevision(observation.offerId(), observation.revisionId()).orElseThrow();
        var enricher = new OfferEnricher(new OfferFingerprintFactory());
        var content = new OfferContentBuilder();
        var offerInput = content.buildTechnicalContent(enricher.cleanAndEnrich(storedOffer));
        check(!offerInput.isBlank(), "Fixture did not produce an embedding cache key");
        var hits = new ArrayList<String>();
        var cache = new JdbcEmbeddingCacheStore(jdbc) {
            @Override public Optional<float[]> get(String key) {
                var vector = super.get(key);
                if (vector.isPresent()) hits.add(key);
                return vector;
            }
        };
        String candidateKey = "fixture-candidate:" + approved.version();
        String offerKey = "local-v1:" + DigestUtils.md5DigestAsHex(offerInput.getBytes(StandardCharsets.UTF_8));

        var inferenceInputs = new ArrayList<String>();
        var model = new LocalHashEmbeddingModel() {
            @Override public float[] embed(String text) {
                check(localInference, "LEGACY unexpectedly called the embedding model");
                inferenceInputs.add(text);
                return super.embed(text);
            }

            @Override public EmbeddingResponse call(EmbeddingRequest request) {
                throw new AssertionError("LEGACY unexpectedly called the embedding model");
            }
        };
        var candidate = localInference ? new CandidateProfileService(candidates, null, model, null)
                : preparedCandidate(cache, model, candidateKey, offerKey);
        var embeddings = new OfferEmbeddingService(model, content, cache);
        var config = new DynamicConfigService(new WorkDoneProperties(null, null, null, null, null, null), configs);
        var groups = new MustHaveGroupConfig();
        var rules = new OfferMatchingService(groups, config);
        var priority = new OfferPriorityService(new JuniorSignalService(),
                new LocationSignalService(new LocationGuard(config)), new FreshnessSignalService(), rules);
        var vectorMath = new OfferVectorStore(null, null) {
            @Override public List<String> findSimilarOfferIds(float[] vector, double threshold, int topK) {
                throw new AssertionError("LEGACY unexpectedly requested vector search");
            }

            @Override public List<String> findSimilarOfferIds(String input, double threshold, int topK) {
                throw new AssertionError("LEGACY unexpectedly requested vector search");
            }

            @Override public void save(JobOfferRecord offer, String input) {
                throw new AssertionError("LEGACY unexpectedly wrote to the vector store");
            }
        };
        var classification = new OfferClassificationService(config);
        var processor = new OfferProcessor(vectorMath, classification, priority,
                new OfferAnalysisFacade(Optional.empty()), rules, config);
        var ai = new AiExecutionPolicy(new OfferAiProperties(List.of(), "0", null, null, null, null), new StandardEnvironment());
        var cycle = new OfferIngestionOrchestrator(List.of(), enricher, offers, processor, candidate,
                new OfferNotifications(offers, content, false, false), embeddings,
                new JobSearchParametersProvider(config, groups), config, ai, new ProviderErrorMetrics());
        cycle.initializeStructuredMatching(matching);
        cycle.runIngestion();

        var report = cycle.lastReport();
        check(report.completed() && report.matchingMode() == SettingsSnapshot.MatchingMode.LEGACY
                && report.configurationRevision() == active.revision().revision()
                && report.candidateProfileVersion() == approved.version()
                && report.processed() == 1 && report.resumed() == 1 && report.returnedOffers() == 0
                && report.localOnly() == 1 && report.aiAttempts() == 0 && report.aiCached() == 0
                && report.providers().values().stream().allMatch(provider -> provider.total().counts().get(REQUESTS) == 0),
                "LEGACY did not score exactly one offer offline");
        double expectedMatching = 60;
        if (localInference) {
            var version = candidates.version(approved.version());
            var inputs = List.of(CandidateReview.matchingText(version.entries()), offerInput);
            check(hits.isEmpty() && inferenceInputs.equals(inputs),
                    "LEGACY did not infer the approved profile and offer from an empty cache");
            var representation = candidate.approvedRepresentation().orElseThrow();
            check(representation.version() == approved.version()
                    && representation.algorithmVersion() == version.representationVersion(),
                    "Wrong approved profile representation");
            var cachedOffer = cache.get(offerKey).orElseThrow();
            hits.clear();
            check(Arrays.equals(cachedOffer, embeddings.embed(offerInput)) && hits.equals(List.of(offerKey))
                    && candidate.approvedRepresentation().orElseThrow() == representation
                    && inferenceInputs.equals(inputs), "LEGACY did not reuse both embeddings");
            expectedMatching = normalizedMatching(representation.vector(), cachedOffer);
        } else {
            check(hits.equals(List.of(candidateKey, offerKey)), "LEGACY did not use both prepared cache entries");
        }
        // Remote adds 20 (halved below 50), and matching all must-have requirements adds 10.
        double expectedPriority = Math.min(100, expectedMatching + (expectedMatching < 50 ? 10 : 20) + 10);
        check(jdbc.queryForObject("""
                SELECT l.processing_state='PROCESSED' AND l.attempts=1
                    AND abs(l.matching_score-?) < 1e-5 AND abs(l.priority_score-?) < 1e-5
                    AND l.recommendation_band=? AND l.notification_state='NOT_SENT'
                FROM offer_lifecycle l JOIN offer_content_revision r
                  ON r.offer_id=l.offer_id AND r.id=l.current_revision_id
                WHERE l.offer_id=? AND r.id=?
                """, Boolean.class, expectedMatching, expectedPriority, classification.classify(expectedPriority).name(),
                observation.offerId(), observation.revisionId()),
                "Wrong score, offer or revision (expected " + expectedMatching + "/" + expectedPriority + ")");
        check(jdbc.queryForObject("""
                SELECT NOT EXISTS (SELECT FROM notification_outbox)
                   AND NOT EXISTS (SELECT FROM vector_store)
                   AND (SELECT count(*) FROM embedding_cache) = ?
                """, Boolean.class, localInference ? 1 : 2), "LEGACY probe produced unexpected side effects");
        if (localInference) {
            System.out.printf(java.util.Locale.ROOT, "PASS LEGACY local inference on PG17. "
                    + "Two unit 1024D vectors reused, matching=%.6f, priority=%.6f, "
                    + "correct offer and revision, zero external calls and notifications.%n", expectedMatching, expectedPriority);
            return;
        }
        System.out.println("PASS LEGACY cache on PG17. Two 1024D cache hits, matching=60, priority=90,"
                + " correct offer and revision, zero inference and notifications.");
    }

    private CandidateProfileService preparedCandidate(JdbcEmbeddingCacheStore cache, LocalHashEmbeddingModel model,
                                                       String candidateKey, String offerKey) {
        float[] candidateVector = new float[1024];
        candidateVector[0] = 1;
        float[] offerVector = new float[1024];
        offerVector[0] = 3;
        offerVector[1] = 4;
        cache.put(candidateKey, candidateVector);
        cache.put(offerKey, offerVector);
        // Supply the prepared representation at the boundary of the production in-memory candidate cache.
        return new CandidateProfileService(candidates, null, model, null) {
            @Override public synchronized Optional<Representation> approvedRepresentation() {
                var pointer = candidates.active().orElseThrow();
                var version = candidates.version(pointer.version());
                return Optional.of(new Representation(pointer.version(), version.representationVersion(),
                        cache.get(candidateKey).orElseThrow()));
            }
        };
    }

    private static double normalizedMatching(float[] candidate, float[] offer) {
        check(candidate.length == 1024 && offer.length == 1024, "Expected two 1024D vectors");
        double dot = 0;
        double candidateNormSquared = 0;
        double offerNormSquared = 0;
        for (int i = 0; i < candidate.length; i++) {
            check(Float.isFinite(candidate[i]) && Float.isFinite(offer[i]), "Non-finite embedding value");
            dot += (double) candidate[i] * offer[i];
            candidateNormSquared += (double) candidate[i] * candidate[i];
            offerNormSquared += (double) offer[i] * offer[i];
        }
        check(Math.abs(candidateNormSquared - 1) < 1e-6 && Math.abs(offerNormSquared - 1) < 1e-6,
                "Expected two unit embeddings");
        check(dot > 0 && dot < 1, "Expected a nontrivial match between the synthetic profile and offer");
        return 100 * dot / Math.sqrt(candidateNormSquared * offerNormSquared);
    }

    private static EmbeddingIdentity identity(char tokenizer) {
        return new EmbeddingIdentity(EmbeddingIdentity.MODEL, EmbeddingIdentity.REPRESENTATION,
                "intfloat/multilingual-e5-small", "Xenova/multilingual-e5-small",
                "761b726dd34fb83930e26aab4e9ac3899aa1fa78",
                "f80102d3f2a1229f387d3c81909990d8945513e347b0eab049f7de3c6f98c193",
                "ONNX_INT8", 384, "attention-mask-mean-l2", 128, "nfc-whitespace-v1",
                "a".repeat(64), String.valueOf(tokenizer).repeat(64));
    }

    private static void semanticCache(SemanticCache cache, JdbcTemplate jdbc, boolean restart) throws Exception {
        var query = Embedding.Purpose.QUERY;
        var identity = identity('a');
        var hash = "b".repeat(64);
        var otherHash = "c".repeat(64);
        if (restart) {
            check(cache.get(identity, hash, query).isPresent() && cache.count() == SemanticCache.MAX_ENTRIES,
                    "Semantic embeddings did not survive PostgreSQL restart");
            return;
        }
        check(cache.get(identity, hash, query).isEmpty(), "Unexpected semantic cache hit");
        float[] x = new float[384], y = new float[384];
        x[0] = 1;
        y[0] = 0.6f;
        y[1] = 0.8f;
        var first = new Embedding(identity, query, 8, false, x);
        var second = new Embedding(identity, query, 128, true, y);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = workers.submit(() -> cache.put(hash, first));
            var b = workers.submit(() -> cache.put(hash, first));
            a.get();
            b.get();
        }
        check(cache.count() == 1 && cache.get(identity, hash, query).isPresent()
                        && cache.get(identity('b'), hash, query).isEmpty()
                        && cache.get(identity, hash, Embedding.Purpose.PASSAGE).isEmpty(),
                "Duplicate cache entry or incompatible vector reuse");
        check(jdbc.queryForObject("SELECT pg_try_advisory_xact_lock(384, 18)", Boolean.class),
                "Cache transaction retained its lock");
        cache.put(otherHash, second);
        double sql = jdbc.queryForObject("""
                SELECT 1 - (a.embedding <=> b.embedding) FROM semantic_embedding_cache a
                JOIN semantic_embedding_cache b ON b.representation_id = a.representation_id
                WHERE a.input_sha256=? AND b.input_sha256=?
                """, Double.class, hash, otherHash);
        check(Math.abs(sql - first.cosine(cache.get(identity, otherHash, query).orElseThrow())) < 1e-6,
                "Java and pgvector cosine disagree");
        jdbc.update("""
                INSERT INTO semantic_embedding_cache (representation_id, input_sha256, purpose, embedding,
                    token_count, truncated, created_at)
                SELECT repeat('d',64), lpad(to_hex(n),64,'0'), 'QUERY', base.embedding, 1, FALSE,
                    '2000-01-01'::timestamptz FROM generate_series(1,9998) n
                CROSS JOIN semantic_embedding_cache base WHERE base.input_sha256=?
                """, hash);
        cache.put("e".repeat(64), first);
        check(cache.count() == SemanticCache.MAX_ENTRIES
                        && jdbc.queryForObject("SELECT count(*) FROM semantic_embedding_cache WHERE input_sha256=lpad('1',64,'0')",
                        Integer.class) == 0,
                "Semantic cache did not evict the oldest entry deterministically");
        System.out.println("Semantic cache verified concurrent writes, isolation, cosine parity, and retention.");
    }

    @EnableTransactionManagement(proxyTargetClass = true)
    static class Transactions {}

    private void run() throws Exception {
        var before = configs.active();
        check(before.revision().configuration().settings().effectiveMatchingMode() == SettingsSnapshot.MatchingMode.LEGACY,
                "Structured matching was automatically active");
        var selected = new EnumMap<SearchProfile.Key, Integer>(SearchProfile.Key.class);
        for (var key : SearchProfile.Key.values()) selected.put(key, 1);
        var settings = structured(before);
        var unusable = configs.create(new ConfigurationStore.Draft(settings, selected));
        check(configs.active().equals(before), "Saving an inactive structured revision activated it");
        activate(unusable.revision());

        var first = offers.observe(offer("retained"));
        var gated = cycle(List.of(offer("must-not-fetch")), () -> { throw new AssertionError("Invalid config collected"); });
        gated.runIngestion();
        check(gated.lastReport().assessments().waitingForConfiguration()
                && gated.lastReport().processed() == 0 && state(first.offerId(), "processing_state").equals("PENDING"),
                "Unusable structured configuration consumed pending work");

        for (var key : List.of(SearchProfile.Key.JAVA_BACKEND, SearchProfile.Key.INTEGRATION_AUTOMATION)) {
            var latest = configs.profiles().stream().filter(profile -> profile.key() == key).findFirst().orElseThrow();
            var profile = new SearchProfile.Settings(1, "Synthetic " + key, true,
                    key == SearchProfile.Key.JAVA_BACKEND ? Preferences.Priority.MAIN : Preferences.Priority.HIGH, List.of(key),
                    new Preferences.Criteria(List.of("Java"), null, null, null), preferences());
            var revision = configs.createProfile(key, new SearchProfile.NewRevision(latest.revision(), profile));
            selected.put(key, revision.revision());
        }

        var ready = configs.create(new ConfigurationStore.Draft(settings, selected));
        try {
            configs.activate(ready.revision(), before.activationVersion());
            throw new AssertionError("Stale activation version accepted");
        } catch (ConfigurationException expected) {
            check(expected.reason() == ConfigurationException.Reason.CONFLICT, "Unexpected activation error");
        }
        var active = activate(ready.revision());
        var previousCandidate = candidates.active().orElseThrow();
        var approved = approveSynthetic();
        var pinned = cycle(List.of(offer("pinned")), () -> {
            activate(before.revision().revision());
            var pointer = candidates.active().orElseThrow();
            candidates.restore(previousCandidate.version(), new CandidateStore.Restore(pointer.activationVersion()));
        });
        pinned.runIngestion();
        var report = pinned.lastReport();
        check(report.matchingMode() == SettingsSnapshot.MatchingMode.STRUCTURED_V1
                && report.configurationRevision() == active.revision().revision() && report.candidateProfileVersion() == approved.version()
                && report.processed() == 2 && report.assessments().evaluatedProfiles() == 4 && report.aiAttempts() == 0,
                "Structured run did not pin its configuration and candidate facts");
        var stale = current("pinned");
        check(stale.state().equals("STALE") && stale.assessment().candidateVersion() == approved.version()
                && stale.assessment().profiles().size() == 2 && queued().isEmpty(), "Stale profile authorized a send or mixed evidence");
        check(state(id("pinned"), "outbox_eligible").equals("true")
                && state(id("pinned"), "notifications_allowed").equals("true"),
                "Stale assessment fixture lost its notification permission before the reservation check");
        checkDigestRejected("pinned", stale, "Direct digest reservation bypassed the pinned version guard");

        activate(ready.revision());
        candidates.restore(approved.version(), new CandidateStore.Restore(candidates.active().orElseThrow().activationVersion()));
        check(offers.requeue(id("pinned"), stale.offerRevision()), "Safe individual reassessment was rejected");
        var next = cycle(List.of(offer("current")), () -> {});
        next.runIngestion();
        var current = current("current");
        check(current.state().equals("CURRENT") && current.assessment().profiles().size() == 2
                && current.assessment().summary().path("primaryProfile").asText().equals("JAVA_BACKEND"),
                "Two independent profiles did not produce one deterministic primary");
        check(queued().equals(List.of(BASE + "current")) && history.history(id("pinned"), stale.offerRevision(), Long.MAX_VALUE, 10).size() == 2,
                "Multiple profiles or explicit reevaluation sent repeated notifications");
        var semantic = current.assessment().summary().path("semantic");
        check(semantic.path("candidateVersion").asInt() == approved.version()
                        && semantic.path("offerRevision").asLong() == current.offerRevision()
                        && !Instant.parse(semantic.path("evaluatedAt").asText()).isAfter(clock.instant())
                        && semantic.path("status").asText().matches("WORKER_UNAVAILABLE|COOLDOWN")
                        && semantic.path("cosine").isNull(),
                "Unavailable worker prevented deterministic completion or lost semantic provenance");
        checkDigestRejected("current", current, "An instant reservation could be reserved again through digest");

        retryAfterWriteFailure();
        atomic();
        System.out.println("Structured matching verified explicit activation, pinned context, profile isolation, atomic completion and routing.");
    }

    private void checkDigestRejected(String name, AssessmentHistory.Current assessment, String message) {
        var offerId = id(name);
        check(jdbc.queryForObject("""
                SELECT b.route_digest FROM offer_lifecycle l
                JOIN offer_assessment_batch b ON b.id=l.current_assessment_batch_id
                WHERE l.offer_id=?
                """, Boolean.class, offerId), "Digest fixture has no digest route");
        long revision = assessment.offerRevision();
        var offer = offers.findRevision(offerId, revision).orElseThrow();
        var primary = SearchProfile.Key.valueOf(assessment.assessment().summary().path("primaryProfile").asText());
        var candidate = new OfferStore.NotificationCandidate(revision, offer, null, primary);
        var before = queued();
        long digestsBefore = digestCount();

        // Bypass candidate selection to exercise the guards at reservation time.
        offers.enqueueDigest(List.of(List.of(candidate)));

        check(queued().equals(before) && digestCount() == digestsBefore, message);
    }

    private long digestCount() {
        return jdbc.queryForObject("SELECT count(*) FROM notification_outbox WHERE route='DIGEST'", Long.class);
    }

    private void retryAfterWriteFailure() {
        var incoming = offer("retry").withSourcePlatform("JOBICY");
        var observed = offers.observe(incoming);
        var cycle = cycle(List.of(incoming), () -> {});
        var disabled = new SemanticService(null, null, clock, false,
                EmbeddingIdentity.MODEL, EmbeddingIdentity.REPRESENTATION, 0, 0);
        cycle.initializeStructuredMatching(new StructuredMatching(configs, candidates, clock, disabled));
        var queuedBefore = queued();
        jdbc.execute("""
                ALTER TABLE offer_assessment ADD CONSTRAINT fixture_reject_retry
                    CHECK (offer_id <> '%s'::uuid) NOT VALID
                """.formatted(observed.offerId()));
        try {
            cycle.runIngestion();
            var report = cycle.lastReport();
            check(report.completed() && report.duplicates() == 1 && report.processed() == 0
                            && report.writeFailures() == 1 && report.assessments().assessmentWriteFailures() == 1
                            && state(observed.offerId(), "processing_state").equals("FAILED")
                            && history.history(observed.offerId(), observed.revisionId(), Long.MAX_VALUE, 10).isEmpty()
                            && queued().equals(queuedBefore),
                    "A failed child write did not roll back the batch and leave retryable work");
        } finally {
            jdbc.execute("ALTER TABLE offer_assessment DROP CONSTRAINT fixture_reject_retry");
        }

        jdbc.update("UPDATE offer_lifecycle SET work_due_at=statement_timestamp() WHERE offer_id=?", observed.offerId());
        cycle.runIngestion();
        var report = cycle.lastReport();
        var current = history.current(observed.offerId()).orElseThrow();
        check(report.completed() && report.duplicates() == 1 && report.resumed() == 1 && report.processed() == 1
                        && report.writeFailures() == 0 && report.aiAttempts() == 0
                        && current.state().equals("CURRENT") && current.offerRevision() == observed.revisionId()
                        && current.assessment().source().equals("AUTOMATED") && current.assessment().profiles().size() == 2
                        && current.assessment().summary().path("semantic").path("status").asText().equals("DISABLED"),
                "Unchanged observation prevented recovery of the original content revision");
        check(jdbc.queryForObject("""
                SELECT count(*) FROM offer_assessment a
                JOIN offer_assessment_batch b ON b.id=a.batch_id
                JOIN configuration_search_profile p ON p.configuration_revision=b.configuration_revision
                    AND p.search_profile_id=a.search_profile_id AND p.search_profile_revision=a.search_profile_revision
                WHERE b.id=? AND a.offer_revision_id=b.offer_revision_id
                    AND a.configuration_revision=b.configuration_revision
                    AND a.candidate_profile_version=b.candidate_profile_version
                """, Integer.class, current.assessment().id()) == 2, "Recovered profile assessments lost their pinned revisions");
        check(jdbc.queryForObject("""
                SELECT count(*) FROM offer_content_revision WHERE offer_id=?
                """, Integer.class, observed.offerId()) == 1, "Recovery duplicated the content revision");

        cycle.runIngestion();
        check(cycle.lastReport().duplicates() == 1 && cycle.lastReport().processed() == 0
                        && history.history(observed.offerId(), observed.revisionId(), Long.MAX_VALUE, 10).size() == 1
                        && queued().equals(queuedBefore),
                "Duplicate input repeated a successful retry or queued a notification");
    }

    private void atomic() throws Exception {
        var record = offers.observe(offer("atomic"));
        var claim = claim(record.offerId());
        var valid = matching.evaluate(claim.offer(), matching.pin(configs.active()).context());
        var invalid = new AssessmentBatch(Integer.MAX_VALUE, valid.configurationActivation(), valid.candidateVersion(),
                valid.candidateActivation(), valid.evaluatedAt(), valid.algorithm(), valid.vocabulary(), valid.status(),
                valid.requirements(), valid.assessments(), valid.primaryProfile(), valid.selectionOrder(), valid.semanticAvailable());
        try {
            offers.finishStructured(claim, invalid);
            throw new AssertionError("Invalid provenance unexpectedly persisted");
        } catch (DataIntegrityViolationException expected) {
            check(state(record.offerId(), "processing_state").equals("CLAIMED")
                    && history.current(record.offerId()).orElseThrow().assessment() == null, "Failed assessment committed its lifecycle");
        }
        var wrong = new OfferStore.Claim(claim.offerId(), claim.revisionId(), UUID.randomUUID(), claim.attempt(), claim.offer());
        check(offers.finishStructured(wrong, valid) == STALE, "Invalid token completed pending work");
        jdbc.update("UPDATE offer_lifecycle SET work_due_at = statement_timestamp() - INTERVAL '1 second' WHERE offer_id=?", record.offerId());
        check(offers.finishStructured(claim, valid) == STALE, "Expired lease completed pending work");
        var retry = claim(record.offerId());
        check(retry.attempt() == 2, "Expired work did not retain bounded retries");
        var updated = offers.observe(offer("atomic").withRawDescription("Requirements:\nJava and Spring Boot.\nRevised description."));
        check(offers.finishStructured(retry, valid) == STALE, "Previous revision completed after content changed");
        var next = claim(record.offerId());
        var batch = matching.evaluate(next.offer(), matching.pin(configs.active()).context());
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = workers.submit(() -> offers.finishStructured(next, batch));
            var second = workers.submit(() -> offers.finishStructured(next, batch));
            check(first.get().stored() != second.get().stored(), "Concurrent claims published duplicate assessments");
        }
        check(history.history(record.offerId(), updated.revisionId(), Long.MAX_VALUE, 10).size() == 1,
                "Claimed content revision was not linked to exactly one assessment batch");
        var metadata = SourceMetadata.reported("Worldwide", "REMOTE", List.of("B2B"), null, null);
        var changed = offers.observe(offer("atomic").withRawDescription(next.offer().rawDescription())
                .withPublishedAt(next.offer().publishedAt()).withSourceMetadata(metadata));
        check(changed.state() == OfferStore.ObservationState.UPDATED && current("atomic").state().equals("STALE")
                && !offers.reserveNotification(record.offerId(), changed.revisionId(), OfferStore.NotificationRoute.INSTANT),
                "Metadata revision authorized delivery using old evidence");
        try {
            jdbc.update("UPDATE offer_assessment SET vocabulary_version='changed' WHERE offer_id=?", record.offerId());
            throw new AssertionError("Assessment history could be edited");
        } catch (org.springframework.dao.DataAccessException expected) {
            check(history.history(record.offerId(), updated.revisionId(), Long.MAX_VALUE, 10).size() == 1,
                    "Rejected history write changed stored results");
        }
    }

    private void restarted() {
        check(current("current").state().equals("CURRENT") && current("atomic").state().equals("STALE")
                && !offers.reserveNotification(id("current"), current("current").offerRevision(), OfferStore.NotificationRoute.INSTANT),
                "Restart lost assessment state or replay protection");
        System.out.println("Current and stale structured assessments survived backend restart.");
    }

    private CandidateStore.Pointer approveSynthetic() {
        var origin = new CandidateReview.Evidence(CandidateReview.Origin.OWNER, null);
        var entries = List.of(
                new CandidateReview.Entry(new CandidateFact.Employment("Synthetic Engineering", "Senior Backend Developer",
                        CandidateFact.Collaboration.EMPLOYMENT,
                        new CandidateFact.DateValue("2019-01-01", CandidateFact.Precision.DAY),
                        new CandidateFact.DateValue("2024-12-31", CandidateFact.Precision.DAY), false,
                        List.of("API testing"), List.of("Java", "Spring Boot")), List.of(origin), CandidateReview.Decision.ACCEPTED),
                new CandidateReview.Entry(new CandidateFact.Skill("Java", List.of(), CandidateFact.SkillCategory.LANGUAGE,
                        CandidateFact.Context.COMMERCIAL, 60, null), List.of(origin), CandidateReview.Decision.ACCEPTED));
        var draft = candidates.edit(new CandidateStore.Edit(candidates.draft().map(CandidateStore.Draft::revision).orElse(0L), entries));
        return candidates.approve(new CandidateStore.Approval(draft.revision(),
                candidates.active().map(CandidateStore.Pointer::activationVersion).orElse(0L)));
    }

    private OfferIngestionOrchestrator cycle(List<JobOfferRecord> incoming, Runnable duringCollection) {
        JobProvider source = new JobProvider() {
            @Override public String sourceName() { return "synthetic-structured"; }
            @Override public Scope scope() { return Scope.GLOBAL; }
            @Override public List<JobOfferRecord> fetchOffers(SearchContext search, ProviderRunMetrics metrics) {
                check(search.target() == SearchContext.Target.EMPLOYMENT && search.keywords().equals(List.of("java"))
                        && search.location().equals("PL"), "Structured search used unexpected or private input");
                duringCollection.run();
                return incoming;
            }
        };
        var settings = new DynamicConfigService(new WorkDoneProperties(null, null, null, null, null, null), configs);
        var model = new LocalHashEmbeddingModel();
        var candidate = new CandidateProfileService(candidates, null, model, null);
        var ai = new AiExecutionPolicy(new OfferAiProperties(List.of(), "0", null, null, null, null), new StandardEnvironment());
        var cycle = new OfferIngestionOrchestrator(List.of(source), new OfferEnricher(new OfferFingerprintFactory()), offers,
                null, candidate, new OfferNotifications(offers, new OfferContentBuilder(), true, true),
                new OfferEmbeddingService(model, new OfferContentBuilder(), new JdbcEmbeddingCacheStore(jdbc)),
                new JobSearchParametersProvider(settings, new MustHaveGroupConfig()), settings, ai, new ProviderErrorMetrics());
        cycle.initializeStructuredMatching(matching);
        return cycle;
    }

    private SettingsSnapshot structured(ConfigurationStore.Active before) {
        var old = before.revision().configuration().settings();
        return new SettingsSnapshot(1, old.legacy(), Preferences.EMPTY, null, SettingsSnapshot.MatchingMode.STRUCTURED_V1);
    }

    private static Preferences preferences() {
        var location = new Preferences.Location(List.of(Preferences.WorkMode.REMOTE), List.of("PL"), List.of("PL"),
                null, null, null, null, null, null, null, null, "PL", null);
        var experience = new Preferences.Experience(null, List.of(Preferences.Seniority.SENIOR), null, null, null, null, null, null);
        return new Preferences(location, null, experience, new Preferences.Operations(null, null, null,
                List.of(Preferences.Route.INSTANT, Preferences.Route.DIGEST, Preferences.Route.PENDING)));
    }

    private ConfigurationStore.Active activate(int revision) { return configs.activate(revision, configs.active().activationVersion()); }

    private JobOfferRecord offer(String id) {
        return JobOfferRecord.builder().sourceUrl(BASE + id).externalId(id).sourcePlatform("SYNTHETIC_ATS")
                .title("Senior Java Backend Developer / Integration Engineer").companyName("Synthetic employer")
                .publishedAt(clock.instant()).rawDescription("Requirements:\nJava and Spring Boot.\n3 years of commercial experience with Java.")
                .sourceMetadata(SourceMetadata.reported("Poland", "REMOTE", List.of("B2B"), null, null)).build();
    }

    private OfferStore.Claim claim(UUID id) {
        return offers.claimPending().stream().filter(claim -> claim.offerId().equals(id)).findFirst().orElseThrow();
    }

    private UUID id(String name) {
        return jdbc.queryForObject("SELECT offer_id FROM offer_lifecycle WHERE actionable_url=?", UUID.class, BASE + name);
    }

    private AssessmentHistory.Current current(String name) { return history.current(id(name)).orElseThrow(); }

    private String state(UUID id, String column) {
        return jdbc.queryForObject("SELECT " + column + "::text FROM offer_lifecycle WHERE offer_id=?", String.class, id);
    }

    private static void check(boolean passed, String message) { if (!passed) throw new AssertionError(message); }

    private List<String> queued() {
        return jdbc.queryForList("""
                SELECT l.actionable_url FROM notification_item i JOIN offer_lifecycle l USING (offer_id)
                WHERE l.actionable_url LIKE ? ORDER BY i.notification_id
                """, String.class, BASE + "%");
    }
}
