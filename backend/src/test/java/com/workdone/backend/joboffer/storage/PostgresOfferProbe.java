package com.workdone.backend.joboffer.storage;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.workdone.backend.ai.embedding.LocalHashEmbeddingModel;
import com.workdone.backend.ai.model.OfferAiProperties;
import com.workdone.backend.ai.storage.JdbcEmbeddingCacheStore;
import com.workdone.backend.common.config.WorkDoneProperties;
import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.model.Opportunity;
import com.workdone.backend.common.model.SourceMetadata;
import com.workdone.backend.common.util.OfferContentBuilder;
import com.workdone.backend.common.util.ProviderCallExecutor;
import com.workdone.backend.common.util.ProviderErrorMetrics;
import com.workdone.backend.common.util.ProviderPollStore;
import com.workdone.backend.common.util.ProviderRunMetrics;
import com.workdone.backend.configuration.ConfigurationJson;
import com.workdone.backend.configuration.ConfigurationStore;
import com.workdone.backend.configuration.JdbcConfigurationStore;
import com.workdone.backend.joboffer.analysis.*;
import com.workdone.backend.joboffer.ingestion.JobProvider;
import com.workdone.backend.joboffer.ingestion.JobSearchParametersProvider;
import com.workdone.backend.joboffer.ingestion.SearchContext;
import com.workdone.backend.joboffer.ingestion.employer.PostgresEmployerProbe;
import com.workdone.backend.joboffer.ingestion.freelancehunt.FreelancehuntProperties;
import com.workdone.backend.joboffer.ingestion.freelancehunt.FreelancehuntProvider;
import com.workdone.backend.joboffer.ingestion.solidjobs.SolidJobsProperties;
import com.workdone.backend.joboffer.ingestion.solidjobs.SolidJobsProvider;
import com.workdone.backend.joboffer.manual.ManualOfferException;
import com.workdone.backend.joboffer.manual.ManualOfferJson;
import com.workdone.backend.joboffer.manual.ManualOfferRequest;
import com.workdone.backend.joboffer.notification.DiscordDestination;
import com.workdone.backend.joboffer.notification.OfferNotifications;
import com.workdone.backend.joboffer.orchestration.OfferEnricher;
import com.workdone.backend.joboffer.orchestration.OfferIngestionOrchestrator;
import com.workdone.backend.joboffer.orchestration.OfferProcessor;
import com.workdone.backend.profile.service.CandidateProfileService;
import com.workdone.backend.profile.storage.CandidateJson;
import com.workdone.backend.profile.storage.CandidateStore;
import com.workdone.backend.profile.storage.JdbcCandidateStore;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.web.client.RestClient;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static com.workdone.backend.joboffer.storage.OfferStore.Completion.*;
import static com.workdone.backend.joboffer.storage.OfferStore.ObservationState.*;

public final class PostgresOfferProbe {
    private static final String SOLID_URL = "https://solid.jobs/offer/synthetic-stage-04d?ref=source#details";
    private static final String FREELANCE_URL = "https://freelancehunt.com/project/integration/41004.html";
    private static final String ATS_URL = "https://jobs.ashbyhq.com/synthetic-ats/backend";
    private static final String BATCH_URL = "https://jobs.test/batch/";
    private static final int DEFERRED = 5;

    private final OfferStore store;
    private final JdbcTemplate jdbc;
    private final OfferEmbeddingService embeddings;
    private final DynamicConfigService config;
    private final ManualOfferImports imports;
    private final ManualOfferJson manualJson;

    private final CandidateProfileService candidate;
    private final ProviderCallExecutor providerCalls;

    private PostgresOfferProbe(OfferStore store, JdbcTemplate jdbc, ConfigurationStore settings, CandidateStore candidates,
                               ManualOfferImports imports, ManualOfferJson manualJson, ProviderCallExecutor providerCalls) {
        this.candidate = new CandidateProfileService(candidates, null, new LocalHashEmbeddingModel(), null);
        this.store = store;
        this.jdbc = jdbc;
        this.imports = imports;
        this.providerCalls = providerCalls;
        this.manualJson = manualJson;
        this.config = new DynamicConfigService(new WorkDoneProperties(null, null, null, null, null, null), settings);
        config.init();
        embeddings = new OfferEmbeddingService(new LocalHashEmbeddingModel(), new OfferContentBuilder(),
                new JdbcEmbeddingCacheStore(jdbc));
    }

    public static void main(String[] args) throws Exception {
        var env = System.getenv();
        var datasource = new DriverManagerDataSource("jdbc:postgresql://" + env.get("DB_HOST") + ":"
                + env.get("DB_PORT") + "/" + env.get("DB_NAME"), env.get("DB_USERNAME"), env.get("DB_PASSWORD"));
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(DataSource.class, () -> datasource);
            context.registerBean(JdbcTemplate.class, () -> new JdbcTemplate(datasource));
            context.registerBean(ObjectMapper.class, () -> new ObjectMapper());
            context.registerBean(JdbcTransactionManager.class, () -> new JdbcTransactionManager(datasource));
            context.registerBean(ProviderCallExecutor.class,
                    () -> new ProviderCallExecutor(new ProviderErrorMetrics(), Clock.systemUTC()));
            context.getEnvironment().getPropertySources().addFirst(new org.springframework.core.env.MapPropertySource(
                    "notification-fixture", java.util.Map.of("workdone.discord.instant.enabled", "true")));
            var webhook = new WorkDoneProperties.Webhook(true, null);
            context.registerBean(DiscordDestination.class, () -> new DiscordDestination(new WorkDoneProperties(
                    null, null, null, new WorkDoneProperties.Discord(null, null, webhook, webhook), null, null)));
            context.register(Transactions.class, JdbcOfferStore.class, JdbcConfigurationStore.class, ConfigurationJson.class,
                    JdbcCandidateStore.class, CandidateJson.class, ManualOfferImports.class, ManualOfferJson.class,
                    TechStackExtractor.class, OfferEnricher.class, OfferFingerprintFactory.class, ProviderPollStore.class);
            context.refresh();
            var probe = new PostgresOfferProbe(context.getBean(OfferStore.class), context.getBean(JdbcTemplate.class), context.getBean(ConfigurationStore.class), context.getBean(CandidateStore.class),
                    context.getBean(ManualOfferImports.class), context.getBean(ManualOfferJson.class), context.getBean(ProviderCallExecutor.class));
            if (args.length == 1 && args[0].equals("wait-for-profile")) {
                probe.waitForProfile();
                probe.solidJobsWhileWaiting();
                probe.freelanceWhileWaiting();
                probe.employerWhileWaiting();
                return;
            }
            if (args.length == 1 && args[0].equals("resume-notification-batch")) {
                probe.resumeNotificationBatch();
                return;
            }
            if (args.length == 1 && args[0].equals("provider-search-rotation")) {
                probe.providerSearchRotation();
                return;
            }
            probe.remotivePolling(datasource);
            if (args.length == 1 && args[0].equals("remotive-polling")) return;
            probe.activeIngestion();
            probe.freelanceRevisions();
            probe.employerRevisions();
            probe.identitiesAndRevisions();
            probe.claimsAndDecisions();
            probe.providerMetadataAndPolling();
            probe.providerSearchRotation();
            probe.notificationGuards();
            probe.manualImports();
            probe.prepareNotificationBatch();
            System.out.println("03B PostgreSQL Java probe passed (ingestion, identities, claims, notification guards, first batch).");
        }
    }

    @EnableTransactionManagement(proxyTargetClass = true)
    static class Transactions {}

    private void waitForProfile() {
        long beforeQueue = lastNotification();
        var before = jdbc.queryForObject("SELECT count(*) FROM offer_lifecycle WHERE processing_state='PENDING' AND attempts=0", Long.class);
        long manualBefore = count("SELECT count(*) FROM offer_content_revision WHERE provenance = ?", "MANUAL");
        var offer = offer("waiting-for-approval", "feed", "waiting-for-approval", "synthetic");
        var cycle = orchestrator(List.of(offer));
        cycle.runIngestion();
        check(cycle.lastReport().waitingForCandidateApproval() && cycle.lastReport().created() == 1
                && cycle.lastReport().processed() == 0 && queuedSince(beforeQueue).isEmpty(), "Unapproved profile blocked observation or processed offers");
        check(jdbc.queryForObject("SELECT count(*) FROM offer_lifecycle WHERE processing_state='PENDING' AND attempts=0", Long.class) == before + 1,
                "Waiting for candidate approval consumed a queue attempt");
        check(manualBefore > 0 && count("""
                SELECT count(*) FROM offer_lifecycle l JOIN offer_content_revision r ON r.id=l.current_revision_id
                WHERE r.provenance=? AND l.processing_state='PENDING' AND l.attempts=0 AND NOT l.notifications_allowed
                """, "MANUAL") == manualBefore, "Unapproved profile consumed manual work");
        check("true".equals(state(offer.sourceUrl(), "notifications_allowed")), "Observation lost initial eligibility");
        check(store.decide(offer.sourceUrl(), OfferStore.Decision.APPLIED), "Could not decide while waiting");
        System.out.println("Candidate approval gate retained unclaimed offers and their retry budget.");
    }

    private void solidJobsWhileWaiting() throws Exception {
        var server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        byte[] response = ("""
                {"pageIndex":0,"pageSize":25,"totalCount":1,"totalPages":1,"jobs":[{
                  "jobOfferKey":"synthetic-stage-04d","title":"QA automation engineer","company":"Spółka Przykład",
                  "division":"IT","category":"Tester","locations":["Łódź"],"isRemote":true,"isHybrid":false,
                  "description":"Praca dla kandydatów z Polski. QA automation i testy integracyjne.",
                  "experienceLevel":"Regular","validFrom":"2025-02-01T10:00:00+01:00","validTo":"2035-01-01T10:00:00Z",
                  "contractTime":"full_time","salary":{"from":10000,"to":14000,"currency":"PLN","period":"Month","employmentType":"UoP"},
                  "secondarySalary":{"from":110,"to":130,"currency":"PLN","period":"Hour","employmentType":"B2B"},
                  "skills":[{"name":"Playwright","level":"Advanced"}],"url":"%s"
                }]}
                """.formatted(SOLID_URL)).getBytes(StandardCharsets.UTF_8);
        var hits = new java.util.concurrent.atomic.AtomicInteger();
        server.createContext("/offers/IT", exchange -> {
            try (exchange) {
                hits.incrementAndGet();
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            }
        });
        server.start();
        try {
            var properties = new SolidJobsProperties("http://127.0.0.1:" + server.getAddress().getPort(),
                    "workdone-smoke", List.of("IT"), List.of("qa automation"), List.of());
            var provider = new SolidJobsProvider(RestClient.builder(), properties, providerCalls, Clock.systemUTC());
            long beforeQueue = lastNotification();
            var cycle = orchestratorWithProviders(List.of(provider));
            cycle.runIngestion();
            check(hits.get() > 0 && cycle.lastReport().waitingForCandidateApproval() && cycle.lastReport().created() == 1
                    && cycle.lastReport().processed() == 0 && queuedSince(beforeQueue).isEmpty(), "SOLID.Jobs failed before approval");
            check("PENDING".equals(state(SOLID_URL, "processing_state")) && "0".equals(state(SOLID_URL, "attempts")),
                    "SOLID.Jobs consumed an unapproved offer's queue attempt");

            var completed = imports.create(manualFixture(SOLID_URL, "Weryfikacja duplikatu syntetycznej oferty z checklistą testów integracyjnych."));
            var prior = store.findRevision(completed.offerId(), completed.offerRevision()).orElseThrow();
            check(completed.duplicate() && prior.provenance() == JobOfferRecord.Provenance.PROVIDER
                    && prior.sourceMetadata().listing().remuneration().size() == 2, "Manual duplicate displaced SOLID.Jobs content");
            var crossSource = store.observe(prior.withSourcePlatform("JOOBLE").withExternalId("foreign-id")
                    .withRawDescription("Short cross-source summary"));
            check(crossSource.state() == CONFLICT, "Cross-provider conflict displaced a direct SOLID.Jobs revision");
            var repeat = store.observe(prior.withExternalId("synthetic-stage-04d")
                    .withSourceUrl("HTTPS://SOLID.JOBS/offer/synthetic-stage-04d?ref=source#details"));
            check(repeat.state() == UNCHANGED && repeat.offerId().equals(completed.offerId())
                    && repeat.revisionId() == completed.offerRevision(), "Canonical SOLID.Jobs repeat changed identity");
            check(store.decideById(completed.offerId(), OfferStore.Decision.REJECTED), "SOLID.Jobs fixture decision failed");

            var manual = imports.create(manualFixture("https://solid.jobs/offer/synthetic-stage-04d-manual",
                    "Wiadomość syntetyczna o projekcie integracji z opisem zadań i kryteriami akceptacji."));
            var attempted = store.observe(prior.withSourceUrl("https://solid.jobs/offer/synthetic-stage-04d-manual")
                    .withExternalId("synthetic-stage-04d-manual").withRawDescription(null));
            check(attempted.state() == UNCHANGED && attempted.offerId().equals(manual.offerId())
                    && attempted.revisionId() == manual.offerRevision(), "Short SOLID.Jobs observation displaced manual offer");

            var oldHits = hits.get();
            cycle.runIngestion();
            check(hits.get() == oldHits, "Second cycle bypassed SOLID.Jobs poll window");
            System.out.println("SOLID.Jobs queued real adapter output, persisted salary alternatives and preserved decisions and source identities.");
        } finally {
            server.stop(0);
        }
    }

    private void freelanceWhileWaiting() throws Exception {
        var server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        byte[] response = ("""
                {"data":[{"id":41004,"type":"project","attributes":{
                   "name":"Synthetic integration project","description":"<p>Build and document a test integration.</p>",
                   "budget":{"amount":500,"currency":"EUR"},"skills":[{"id":101,"name":"Java"}],
                   "published_at":"2024-02-29T10:00:00+01:00","expired_at":"2035-01-01T10:00:00Z",
                   "status":{"id":11,"name":"Open for proposals"},"bid_count":3,"is_remote_job":true,
                   "is_only_for_plus":false,"is_personal":false},"links":{"self":{"web":"%s"}}}],
                 "links":{"next":"https://untrusted.invalid/projects?page=2"}}
                """.formatted(FREELANCE_URL)).getBytes(StandardCharsets.UTF_8);
        var hits = new AtomicInteger();
        server.createContext("/v2/projects", exchange -> {
            try (exchange) {
                if (hits.incrementAndGet() == 1) {
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, response.length);
                    exchange.getResponseBody().write(response);
                } else if (hits.get() == 2) {
                    exchange.getResponseHeaders().set("Retry-After", "10800");
                    exchange.sendResponseHeaders(429, -1);
                } else {
                    byte[] empty = "{\"data\":[]}".getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, empty.length);
                    exchange.getResponseBody().write(empty);
                }
            }
        });
        server.start();
        try {
            var factory = new SimpleClientHttpRequestFactory();
            var client = RestClient.builder().requestFactory((uri, method) -> factory.createRequest(
                    URI.create("http://127.0.0.1:" + server.getAddress().getPort() + uri.getRawPath() + "?" + uri.getRawQuery()), method));
            var settings = new FreelancehuntProperties("true", "fixture-token", "101", "3", "30", "120");
            var provider = new FreelancehuntProvider(client, settings, providerCalls, Clock.systemUTC());
            long beforeQueue = lastNotification();
            var cycle = orchestratorWithProviders(List.of(provider));
            cycle.runIngestion();
            check(hits.get() == 2 && cycle.lastReport().waitingForCandidateApproval() && cycle.lastReport().created() == 1
                    && cycle.lastReport().processed() == 0 && queuedSince(beforeQueue).isEmpty(), "Freelancehunt failed before approval");
            check("PENDING".equals(state(FREELANCE_URL, "processing_state")) && "0".equals(state(FREELANCE_URL, "attempts")),
                    "Freelancehunt consumed an unapproved offer's queue attempt");
            check(count("SELECT count(*) FROM provider_poll_window WHERE provider=? AND next_at > statement_timestamp() + INTERVAL '170 minutes'",
                    FreelancehuntProvider.SOURCE) == 1, "Retry-After was not saved in PostgreSQL");
            var id = freelanceId();
            check(store.decideById(id, OfferStore.Decision.APPLIED), "Freelancehunt fixture decision failed");
            cycle.runIngestion();
            check(hits.get() == 2, "A manual rerun bypassed the cooldown");
            var before = state(FREELANCE_URL, "current_revision_id");
            var freshExecutor = new ProviderCallExecutor(new ProviderErrorMetrics(), Clock.systemUTC());
            var emptyFeed = new FreelancehuntProvider(client, settings, freshExecutor, Clock.systemUTC());
            orchestratorWithProviders(List.of(emptyFeed)).runIngestion();
            check(hits.get() == 3 && before.equals(state(FREELANCE_URL, "current_revision_id"))
                    && "APPLIED".equals(state(FREELANCE_URL, "user_decision")), "An empty page changed project history");
            System.out.println("Freelancehunt retained a successful page before HTTP 429 and persisted its cooldown.");
        } finally {
            server.stop(0);
        }
    }

    private UUID freelanceId() {
        return jdbc.queryForObject("SELECT offer_id FROM offer_lifecycle WHERE actionable_url=?", UUID.class, FREELANCE_URL);
    }

    private void freelanceRevisions() throws Exception {
        var id = freelanceId();
        var firstId = jdbc.queryForObject("SELECT current_revision_id FROM offer_lifecycle WHERE offer_id=?", Long.class, id);
        var first = store.findRevision(id, firstId).orElseThrow().withExternalId("41004");
        var repeated = parallel(() -> store.observe(first), () -> store.observe(first));
        check(repeated.stream().allMatch(item -> item.state() == UNCHANGED && item.offerId().equals(id)
                && item.revisionId() == firstId), "Concurrent project observations changed identity or history");

        var edited = freelanceRevision(first, 850, Opportunity.Availability.OPEN);
        var changed = store.observe(edited);
        check(changed.state() == UPDATED && changed.offerId().equals(id) && changed.revisionId() != firstId
                && store.findRevision(id, firstId).orElseThrow().opportunity().project().advertisedBudget().minimum().intValueExact() == 500
                && store.findRevision(id, changed.revisionId()).orElseThrow().opportunity().project().advertisedBudget().minimum().intValueExact() == 850,
                "A changed project budget did not append an independent revision");
        jdbc.update("UPDATE offer_lifecycle SET notification_state='UNKNOWN', notification_attempted_at=statement_timestamp() WHERE offer_id=?", id);
        var attempted = state(FREELANCE_URL, "notification_attempted_at");
        var closed = store.observe(freelanceRevision(edited, 850, Opportunity.Availability.UNAVAILABLE).withRawDescription(null).withTechStack(null));
        var unavailable = store.findRevision(id, closed.revisionId()).orElseThrow();
        check(closed.state() == UPDATED && unavailable.opportunity().project().availability() == Opportunity.Availability.UNAVAILABLE
                && unavailable.rawDescription().equals(first.rawDescription()) && unavailable.techStack().equals(first.techStack())
                && "PROCESSED".equals(state(FREELANCE_URL, "processing_state")) && "false".equals(state(FREELANCE_URL, "notifications_allowed"))
                && "APPLIED".equals(state(FREELANCE_URL, "user_decision")) && "UNKNOWN".equals(state(FREELANCE_URL, "notification_state"))
                && attempted.equals(state(FREELANCE_URL, "notification_attempted_at")), "Project closure changed historical work or decisions");

        var url = "https://freelancehunt.com/project/import/41005.html";
        var manual = imports.create(manualFixture(url, "Ręczny opis syntetycznego projektu i jego warunków rozliczenia."));
        var incoming = first.withSourceUrl(url).withExternalId("41005").withRawDescription(null);
        var observation = store.observe(incoming);
        check(observation.state() == UPDATED && observation.offerId().equals(manual.offerId())
                && store.findRevision(manual.offerId(), observation.revisionId()).orElseThrow().provenance() == JobOfferRecord.Provenance.PROVIDER
                && store.observe(incoming).state() == UNCHANGED
                && Long.toString(manual.offerRevision()).equals(state(url, "current_revision_id"))
                && "false".equals(state(url, "notifications_allowed")), "Provider observation displaced the manual copy or its work");
        System.out.println("Freelancehunt preserved project identity, budget revisions, access restrictions, decisions and manual content.");
    }

    private static JobOfferRecord freelanceRevision(JobOfferRecord offer, long amount, Opportunity.Availability availability) {
        var source = offer.sourceMetadata();
        var project = source.opportunity().project();
        var value = BigDecimal.valueOf(amount);
        var revised = new Opportunity.Project(project.scope(), project.estimatedHours(), project.estimatedDurationDays(),
                project.deliveryDeadline(), project.applicationDeadline(), new SourceMetadata.Pay(value, value, "EUR", null, "freelance"),
                availability, availability == Opportunity.Availability.OPEN ? "11" : null,
                availability == Opportunity.Availability.OPEN ? "Open for proposals" : "Closed", project.proposalCount(),
                project.plusOnly(), project.personal(), project.remoteReported());
        return offer.withSourceMetadata(new SourceMetadata(source.candidateLocation(), source.employerLocation(), source.workMode(),
                source.employmentTypes(), source.seniority(), source.categories(), source.updated(), source.technologyInferred(),
                source.listing(), new Opportunity(source.opportunity().type(), source.opportunity().origin(), revised)));
    }

    private void employerWhileWaiting() throws Exception {
        String config = """
                [{"key":"fixture-ashby","ats":"ASHBY","employer":"Synthetic employer","slug":"synthetic-ats",
                  "enabled":true,"accessConfirmed":true,"maxResults":5}]
                """;
        byte[] response = ("""
                {"jobs":[{"title":"Synthetic backend engineer","descriptionPlain":"Develop and document a test integration.",
                    "jobUrl":"%s","isListed":true,"workplaceType":"Remote","isRemote":true,"location":"Europe",
                    "employmentType":"FullTime","publishedAt":"2026-11-20T10:00:00Z",
                    "compensation":{"summaryComponents":[{"compensationType":"Salary","minValue":50000,"maxValue":70000,
                        "interval":"1 YEAR","currencyCode":"EUR"},{"compensationType":"Bonus","minValue":5000}]}}]}
                """.formatted(ATS_URL)).getBytes(StandardCharsets.UTF_8);
        var server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        var hits = new AtomicInteger();
        server.createContext("/posting-api/job-board/synthetic-ats", exchange -> {
            try (exchange) {
                var body = hits.incrementAndGet() == 1 ? response : "{\"jobs\":[]}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        try {
            var origin = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
            var employer = PostgresEmployerProbe.fixture(RestClient.builder(), config, jdbc, providerCalls, Clock.systemUTC(), origin);
            long beforeQueue = lastNotification();
            var cycle = orchestratorWithProviders(List.of(employer));
            cycle.runIngestion();
            check(hits.get() == 1 && cycle.lastReport().waitingForCandidateApproval() && cycle.lastReport().created() == 1
                    && cycle.lastReport().processed() == 0 && queuedSince(beforeQueue).isEmpty(), "Employer ingestion failed before profile approval");
            check("PENDING".equals(state(ATS_URL, "processing_state")) && "0".equals(state(ATS_URL, "attempts")),
                    "Employer observation consumed an unapproved offer's queue attempt");
            check(store.decide(ATS_URL, OfferStore.Decision.REJECTED), "Employer decision failed");
            cycle.runIngestion();
            check(hits.get() == 1, "Manual ingestion bypassed employer polling restrictions");
            var before = state(ATS_URL, "current_revision_id");
            jdbc.update("""
                    UPDATE employer_board_poll_window SET next_at=statement_timestamp() - INTERVAL '1 second'
                    WHERE board_identity='ashby:synthetic-ats'
                    """);
            cycle.runIngestion();
            check(hits.get() == 2 && before.equals(state(ATS_URL, "current_revision_id")),
                    "An empty ATS snapshot changed the existing listing");
            System.out.println("Employer ATS collected before approval and respected cooldown on manual rerun.");
        } finally {
            server.stop(0);
        }
    }

    private void employerRevisions() {
        check("PROCESSED".equals(state(ATS_URL, "processing_state")) && "REJECTED".equals(state(ATS_URL, "user_decision"))
                && "NOT_SENT".equals(state(ATS_URL, "notification_state")), "Employer queue did not resume safely after approval");
        var id = jdbc.queryForObject("SELECT offer_id FROM offer_lifecycle WHERE actionable_url=?", UUID.class, ATS_URL);
        long firstRevision = Long.parseLong(state(ATS_URL, "current_revision_id"));
        var first = store.findRevision(id, firstRevision).orElseThrow();
        var duplicate = store.observe(first.withSourceUrl("HTTPS://JOBS.ASHBYHQ.COM/synthetic-ats/backend"));
        check(duplicate.state() == UNCHANGED && duplicate.offerId().equals(id), "Ashby URL-only revision lost canonical identity");
        check(store.observe(first.withSourceMetadata(null).withSourcePlatform("JOOBLE").withExternalId("other")).state() == CONFLICT,
                "A cross-source observation displaced the direct listing");
        var differentBoard = employerIdentity(first, "ASHBY", "ashby:other", null, ATS_URL);
        check(store.observe(differentBoard).state() == CONFLICT && !store.markProviderUnavailable(ATS_URL, "ashby:other"),
                "An unrelated employer board could mutate the listing");

        var changedDescription = first.withRawDescription("Revised requirements for the synthetic employer integration.");
        var revised = store.observe(changedDescription);
        check(revised.state() == UPDATED && revised.offerId().equals(id)
                && store.findRevision(id, firstRevision).orElseThrow().rawDescription().equals(first.rawDescription()),
                "Changed ATS description did not append an independent revision");
        var updatedPay = employerPay(changedDescription, new BigDecimal("52000"));
        var salaryRevision = store.observe(updatedPay);
        check(salaryRevision.state() == UPDATED && salaryRevision.offerId().equals(id)
                && store.findRevision(id, revised.revisionId()).orElseThrow().sourceMetadata().listing()
                    .remuneration().getFirst().minimum().intValueExact() == 50000
                && store.findRevision(id, salaryRevision.revisionId()).orElseThrow().sourceMetadata().listing()
                    .remuneration().getFirst().minimum().intValueExact() == 52000,
                "Changed compensation did not append an independent revision");
        jdbc.update("UPDATE offer_lifecycle SET notification_state='UNKNOWN', notification_attempted_at=statement_timestamp() WHERE offer_id=?", id);
        String attempted = state(ATS_URL, "notification_attempted_at");
        check(store.markProviderUnavailable(ATS_URL, "ashby:synthetic-ats")
                && !store.markProviderUnavailable(ATS_URL, "ashby:synthetic-ats")
                && !store.markProviderUnavailable("https://jobs.ashbyhq.com/synthetic-ats/unknown", "ashby:synthetic-ats"),
                "Explicit unlisting was not scoped to the existing matching listing");
        check("false".equals(state(ATS_URL, "notifications_allowed")) && "REJECTED".equals(state(ATS_URL, "user_decision"))
                && attempted.equals(state(ATS_URL, "notification_attempted_at")), "Explicit unlisting overwrote notification or decision history");
        long unavailable = Long.parseLong(state(ATS_URL, "current_revision_id"));
        check(Boolean.FALSE.equals(store.findRevision(id, unavailable).orElseThrow().sourceMetadata().employerPosting().publiclyListed()),
                "Explicit unlisting was not recorded with its revision");

        var greenhouseA = employerIdentity(first, "GREENHOUSE", "greenhouse:against-a", "123", "https://jobs.example/a/123");
        var greenhouseB = employerIdentity(first, "GREENHOUSE", "greenhouse:against-b", "123", "https://jobs.example/b/123");
        var leverA = employerIdentity(first, "LEVER", "lever_eu:against-a", "123", "https://jobs.example/eu/123");
        var a = store.observe(greenhouseA);
        var b = store.observe(greenhouseB);
        var c = store.observe(leverA);
        check(a.state() == CREATED && b.state() == CREATED && c.state() == CREATED
                && List.of(a.offerId(), b.offerId(), c.offerId()).stream().distinct().count() == 3,
                "Stable ATS IDs collided across boards or providers");
        check(store.observe(greenhouseA.withSourceUrl("https://jobs.example/a/moved")).offerId().equals(a.offerId()),
                "Stable ATS identity did not survive a listing URL change");

        var url = "https://jobs.ashbyhq.com/synthetic-ats/manual";
        var manual = imports.create(manualFixture(url, "Dłuższy ręcznie zapisany opis syntetycznej oferty pracodawcy."));
        var observed = store.observe(first.withSourceUrl(url).withRawDescription(null));
        check(observed.state() == UPDATED && observed.offerId().equals(manual.offerId())
                && Long.toString(manual.offerRevision()).equals(state(url, "current_revision_id"))
                && !store.markProviderUnavailable(url, "ashby:synthetic-ats"),
                "A direct ATS observation displaced the manual copy or its work");
        System.out.println("Employer ATS identities, revisions, explicit unlisting and manual provenance verified.");
    }

    private static JobOfferRecord employerIdentity(JobOfferRecord offer, String platform, String namespace, String externalId, String url) {
        var source = offer.sourceMetadata();
        var prior = source.employerPosting();
        return offer.withSourcePlatform(platform).withExternalId(externalId).withSourceUrl(url)
                .withSourceMetadata(source.withEmployerPosting(new SourceMetadata.EmployerPosting(prior.boardKey(), namespace,
                        prior.commitment(), prior.team(), prior.workplaceType(), prior.remoteReported(), prior.publiclyListed(),
                        prior.departments(), prior.offices(), prior.compensation(), prior.compensationSummary())));
    }

    private static JobOfferRecord employerPay(JobOfferRecord offer, BigDecimal minimum) {
        var source = offer.sourceMetadata();
        var listing = source.listing();
        var prior = source.employerPosting();
        var pay = new SourceMetadata.Pay(minimum, BigDecimal.valueOf(70000L), "EUR", "year", null);
        var salary = new SourceMetadata.Compensation(SourceMetadata.CompensationKind.SALARY, "Salary", "1 YEAR", pay);
        var posting = new SourceMetadata.EmployerPosting(prior.boardKey(), prior.identityNamespace(), prior.commitment(),
                prior.team(), prior.workplaceType(), prior.remoteReported(), prior.publiclyListed(), prior.departments(),
                prior.offices(), List.of(salary, prior.compensation().getLast()), prior.compensationSummary());
        return offer.withSourceMetadata(new SourceMetadata(source.candidateLocation(), source.employerLocation(), source.workMode(),
                source.employmentTypes(), source.seniority(), source.categories(), source.updated(), source.technologyInferred(),
                new SourceMetadata.ListingDetails(listing.division(), listing.locations(), listing.workload(), listing.skills(),
                        List.of(pay), listing.validUntil()), source.opportunity(), posting));
    }

    private void activeIngestion() {
        long beforeQueue = lastNotification();
        var recovery = orchestrator(List.of());
        recovery.runIngestion();
        check(recovery.lastReport().completed() && recovery.lastReport().resumed() >= 1 && queuedSince(beforeQueue).isEmpty(),
                "Legacy queue must resume without providers or alerts");
        check(count("""
                SELECT count(*) FROM offer_lifecycle l JOIN offer_content_revision r ON r.id=l.current_revision_id
                WHERE r.provenance=? AND l.processing_state='PROCESSED' AND l.attempts=1
                  AND NOT l.notifications_allowed AND l.notification_state='NOT_SENT'
                """, "MANUAL") >= 1, "Manual work did not resume after candidate approval");
        check("PROCESSED".equals(state(SOLID_URL, "processing_state"))
                && "REJECTED".equals(state(SOLID_URL, "user_decision"))
                && "NOT_SENT".equals(state(SOLID_URL, "notification_state"))
                && state(SOLID_URL, "notification_attempted_at") == null,
                "SOLID.Jobs did not resume after approval or replayed a notification");
        check(!new ProviderPollStore(jdbc).reserve(SolidJobsProvider.SOURCE, Duration.ofHours(1)),
                "SOLID.Jobs poll window did not survive a fresh probe process");
        check("PROCESSED".equals(state(FREELANCE_URL, "processing_state"))
                && "APPLIED".equals(state(FREELANCE_URL, "user_decision"))
                && "NOT_SENT".equals(state(FREELANCE_URL, "notification_state")),
                "Freelancehunt did not resume after approval or replayed a notification");
        check(!new ProviderPollStore(jdbc).reserve(FreelancehuntProvider.SOURCE, Duration.ofHours(2)),
                "Freelancehunt cooldown did not survive a fresh probe process");
        var fresh = offer("new", "feed", "new", "fresh content");
        var filtered = offer("filtered", "feed", "filtered", "filter this fixture");
        var cycle = orchestrator(List.of(fresh, filtered, fresh));
        cycle.runIngestion();
        var report = cycle.lastReport();
        check(report.completed() && report.created() == 2 && report.duplicates() == 1 && report.processed() == 1
                && report.mustHaveFiltered() == 1 && report.aiAttempts() == 0, "Incorrect pipeline metrics");
        check(queuedSince(beforeQueue).equals(List.of(fresh.sourceUrl())), "Only the fresh eligible offer may notify");
        check("FILTERED".equals(state(filtered.sourceUrl(), "processing_state")), "Filtering must be durable");
        check("false".equals(state(filtered.sourceUrl(), "notifications_allowed")), "Filtered offer kept notification eligibility");
        check("NOT_SENT".equals(state(fresh.sourceUrl(), "notification_state")), "Queueing must not imply delivery");
        orchestrator(List.of(fresh.withRawDescription("substantive edit"))).runIngestion();
        check(queuedSince(beforeQueue).size() == 1, "A revision must not notify");
    }

    private void identitiesAndRevisions() throws Exception {
        for (String legacy : List.of("sent", "archived", "ghost", "unknown")) {
            var edited = offer(legacy, "synthetic", null, "new observation").withSourceUrl("https://fixture.invalid/" + legacy);
            check(store.observe(edited).state() == UPDATED && "UNKNOWN".equals(state(edited.sourceUrl(), "processing_state")),
                    "Previously inactive historical offer became pending automatically");
        }
        check("LEGACY_SENT".equals(state("https://fixture.invalid/sent", "notification_state")), "Legacy delivery marker was lost");
        var raw = offer("first?job=1", "provider", "42", "alpha\r\njava")
                .withRawSalary(Map.of("salaryMin", "120", "salaryPeriod", "day"));
        var a = store.observe(raw);
        check(a.state() == CREATED, "Missing initial offer");
        var same = store.observe(raw.withRawDescription("alpha\njava").withRawSalary(Map.of("salaryPeriod", "day", "salaryMin", "120")));
        check(same.state() == UNCHANGED && same.revisionId() == a.revisionId(), "Hash must be deterministic");
        var withAlias = raw.withSourceUrl("HTTPS://JOBS.TEST/new-location?job=42&utm_source=fixture#details");
        var alias = store.observe(withAlias);
        check(alias.state() == UNCHANGED && alias.offerId().equals(a.offerId()), "Reliable ID did not resolve URL change");
        check(store.decide(raw.sourceUrl(), OfferStore.Decision.APPLIED), "Original alias lost");
        var b = store.observe(withAlias.withRawDescription("beta rust"));
        check(b.state() == UPDATED && b.offerId().equals(a.offerId()), "Material change did not create revision");
        var c = store.observe(withAlias);
        check(c.state() == UPDATED && c.revisionId() != a.revisionId() && c.revisionId() != b.revisionId(), "A/B/A history lost");
        check(count("SELECT count(*) FROM offer_content_revision WHERE offer_id = ?", a.offerId()) == 3, "Wrong revision count");
        check(count("SELECT count(DISTINCT content_hash) FROM offer_content_revision WHERE offer_id = ?", a.offerId()) == 2,
                "Restored content must regain the same hash");
        check(!Arrays.equals(embeddings.embedOffer(raw), embeddings.embedOffer(raw.withRawDescription("beta rust"))),
                "Changed embedding input reused stale cached vector");
        var distinct = store.observe(offer("first?job=2", "provider", "43", "same title"));
        check(distinct.state() == CREATED && !distinct.offerId().equals(a.offerId()), "Similarity hint became identity");
        check(store.observe(offer("other", "other-provider", "42", "same")).state() == CREATED, "Namespace leaked");
        check(store.observe(raw.withSourceUrl("https://jobs.test/first?job=2")).state() == CONFLICT, "Crossed identity was merged");
        check(store.observe(offer("first?job=2", "provider", "99", "other")).state() == CONFLICT, "Reliable IDs were merged");
        check(store.observe(offer("unused", "provider", null, "none").withSourceUrl("file:///fixture")).state() == INVALID,
                "Invalid URL accepted");
        var noId = offer("canonical?job=5", "rss", null, "no external ID");
        check(store.observe(noId).state() == CREATED && store.observe(noId.withSourceUrl("HTTPS://JOBS.TEST/canonical?job=5")).state() == UNCHANGED,
                "Canonical URL without external ID did not resolve");
        check(store.observe(offer("ambiguous", "provider", null, "irrelevant")
                .withSourceUrl("https://AMBIGUOUS.test/job")).state() == CONFLICT, "Historical canonical collision was merged");
        var concurrent = offer("concurrent", "provider", "concurrent", "initial");
        var inserts = parallel(() -> store.observe(concurrent), () -> store.observe(concurrent));
        check(inserts.get(0).offerId().equals(inserts.get(1).offerId())
                && inserts.stream().filter(value -> value.state() == CREATED).count() == 1, "Concurrent observation inserted twice");
        var edits = parallel(() -> store.observe(concurrent.withRawDescription("edit")), () -> store.observe(concurrent.withRawDescription("edit")));
        check(edits.stream().filter(value -> value.state() == UPDATED).count() == 1, "Concurrent revision appended twice");
        var claims = store.claimPending();
        var entry = claims.stream().filter(claim -> claim.offerId().equals(a.offerId())).findFirst().orElseThrow();
        check(entry.offer().rawSalary().equals(raw.rawSalary()) && entry.offer().publishedAt() == null, "Salary/date did not round-trip");
        check(entry.offer().sourceUrl().equals(withAlias.sourceUrl()), "Latest actionable URL not stored");
        claims.forEach(claim -> check(store.finish(claim, result(90)).stored(), "Concurrent fixture completion failed"));
        check("APPLIED".equals(state(raw.sourceUrl(), "user_decision")), "Revision or completion reset APPLIED");
    }

    private void providerSearchRotation() throws Exception {
        var windows = new ProviderPollStore(jdbc);
        windows.reserve("SOLID_JOBS", Duration.ofHours(1));
        var cooldownEnd = jdbc.queryForObject("SELECT next_at::text FROM provider_poll_window WHERE provider='SOLID_JOBS'", String.class);
        windows.recordSearchAttempts("SOLID_JOBS", Map.of(
                "JAVA_BACKEND/0/IT", "covered-alias-a", "QA_TESTING/0/IT", "covered-alias-b"));
        var restarted = new ProviderPollStore(jdbc);
        var solid = restarted.searchAttempts("SOLID_JOBS");
        check(solid.size() == 2 && solid.get("JAVA_BACKEND/0/IT").attemptedAt()
                .equals(solid.get("QA_TESTING/0/IT").attemptedAt()), "Equivalent queries did not share an attempt timestamp");
        check(cooldownEnd.equals(jdbc.queryForObject(
                "SELECT next_at::text FROM provider_poll_window WHERE provider='SOLID_JOBS'", String.class)),
                "Recording a search modified the existing poll window");

        var pool = Executors.newFixedThreadPool(2);
        try {
            for (var write : pool.invokeAll(List.<Callable<Void>>of(
                    () -> { windows.recordSearchAttempts("JOOBLE", Map.of("QA_TESTING/0/", "first")); return null; },
                    () -> { windows.recordSearchAttempts("JOOBLE", Map.of("JAVA_BACKEND/1/", "second")); return null; })))
                write.get();
        } finally {
            pool.shutdownNow();
        }
        var jooble = restarted.searchAttempts("JOOBLE");
        check(jooble.size() == 2 && "first".equals(jooble.get("QA_TESTING/0/").signature())
                && "second".equals(jooble.get("JAVA_BACKEND/1/").signature()), "Concurrent searches lost persisted history");
        System.out.println("Provider search history survives a new store and preserves existing poll windows.");
    }

    private void remotivePolling(DriverManagerDataSource datasource) throws Exception {
        // The V12 fixture keeps a live REMOTIVE window. Both callers and the injected
        // executor need the same empty table across independent JDBC connections.
        var schema = "remotive_" + java.util.UUID.randomUUID().toString().replace("-", "");
        var previous = datasource.getSchema();
        jdbc.execute("CREATE SCHEMA " + schema);
        try {
            jdbc.execute("CREATE TABLE " + schema + ".provider_poll_window (LIKE public.provider_poll_window INCLUDING ALL)");
            datasource.setSchema(schema);
            verifyRemotivePolling();
        } finally {
            datasource.setSchema(previous);
            jdbc.execute("DROP SCHEMA " + schema + " CASCADE");
        }
    }

    private OffsetDateTime remotiveNextAt() {
        return jdbc.queryForObject("SELECT next_at FROM provider_poll_window WHERE provider='REMOTIVE'", OffsetDateTime.class);
    }

    private void verifyRemotivePolling() throws Exception {
        var interval = Duration.ofHours(6);
        var first = new ProviderPollStore(jdbc);
        var restarted = new ProviderPollStore(jdbc);
        var start = jdbc.queryForObject("SELECT statement_timestamp()", OffsetDateTime.class);
        var attempts = parallel(() -> first.reserve("REMOTIVE", interval), () -> restarted.reserve("REMOTIVE", interval));
        long wins = attempts.stream().filter(Boolean::booleanValue).count();
        check(wins == 1, "Expected one concurrent Remotive reservation, got " + wins);
        var reserved = remotiveNextAt();
        check(!reserved.isBefore(start.plus(interval)), "Short Remotive interval");
        check(!new ProviderPollStore(jdbc).reserve("REMOTIVE", interval), "Restart bypassed 6h window");
        check(remotiveNextAt().equals(reserved), "Restart moved the Remotive window");
        var row = new ProviderRunMetrics.Row();
        check(providerCalls.deferPollUntilRetryAfter("REMOTIVE", row, "28800"), "Rejected 8h Retry-After");
        var deferred = remotiveNextAt();
        check(deferred.isAfter(reserved) && !deferred.isBefore(start.plusHours(8)),
                "ProviderCallExecutor did not persist the 8h Retry-After");
        check(providerCalls.deferPollUntilRetryAfter("REMOTIVE", row, "60"), "Rejected 60s Retry-After");
        check(remotiveNextAt().equals(deferred), "Retry-After changed the longer window");
        jdbc.update("UPDATE provider_poll_window SET next_at=statement_timestamp() WHERE provider='REMOTIVE'");
        check(new ProviderPollStore(jdbc).reserve("REMOTIVE", interval), "Expired window blocked Remotive");
    }

    private void providerMetadataAndPolling() throws Exception {
        var raw = offer("source-metadata", "fixture", "source-metadata", "synthetic");
        var first = store.observe(raw);
        var claim = store.claimPending().stream().filter(item -> item.offerId().equals(first.offerId())).findFirst().orElseThrow();
        var metadata = com.workdone.backend.common.model.SourceMetadata.reported("Europe", "REMOTE",
                List.of("part_time"), "Senior", List.of("Data"));
        var revised = raw.withSourceMetadata(metadata);
        check(store.observe(revised).state() == UNCHANGED, "Metadata-only observation interrupted a live claim");
        check(store.finish(claim, result(90)).stored(), "Metadata-only observation invalidated claim");
        store.decide(raw.sourceUrl(), OfferStore.Decision.APPLIED);
        var next = store.observe(revised);
        check(next.state() == UPDATED && next.offerId().equals(first.offerId()), "Metadata did not create an immutable revision");
        check(store.observe(revised).state() == UNCHANGED, "Repeated metadata appended a duplicate revision");
        check("PROCESSED".equals(state(raw.sourceUrl(), "processing_state"))
                && "APPLIED".equals(state(raw.sourceUrl(), "user_decision")), "Metadata-only revision reset offer state");
        check(count("SELECT count(*) FROM offer_content_revision WHERE id=? AND source_metadata->>'candidateLocation'='Europe'",
                next.revisionId()) == 1, "Source metadata did not persist");
        check(store.requeue(next.offerId(), next.revisionId()), "Cannot prepare metadata round-trip fixture");
        var reopened = store.claimPending().stream().filter(item -> item.offerId().equals(first.offerId())).findFirst().orElseThrow();
        check(metadata.equals(reopened.offer().sourceMetadata()), "Source metadata was lost when reading a queued offer");
        check(store.finish(reopened, result(90)).stored(), "Metadata fixture was not completed");

        var firstStore = new com.workdone.backend.common.util.ProviderPollStore(jdbc);
        var freshStore = new com.workdone.backend.common.util.ProviderPollStore(jdbc);
        var interval = java.time.Duration.ofHours(1);
        var reservations = parallel(() -> firstStore.reserve("JOBICY", interval), () -> freshStore.reserve("JOBICY", interval));
        check(reservations.stream().filter(Boolean::booleanValue).count() == 1, "Two callers reserved the same poll window");
        check(!freshStore.reserve("JOBICY", interval), "Fresh poll store bypassed database cooldown");
    }

    private void claimsAndDecisions() throws Exception {
        var raw = offer("leased", "feed", "leased", "A");
        var created = store.observe(raw);
        var claimed = parallel(store::claimPending, store::claimPending);
        check(claimed.stream().mapToInt(List::size).sum() == 1, "Two workers claimed the same revision");
        var old = claimed.stream().flatMap(List::stream).findFirst().orElseThrow();
        var revision = store.observe(raw.withRawDescription("B"));
        check(store.finish(old, result(99)) == STALE, "Superseded claim wrote stale scores");
        var first = store.claimPending().getFirst();
        check(first.revisionId() == revision.revisionId() && store.fail(first), "Processing failure was not stored");
        check(store.claimPending().isEmpty(), "Retry must respect the delay");
        expire(created.offerId());
        var expired = store.claimPending().getFirst();
        check(expired.attempt() == 2, "Retry counter was not durable");
        expire(created.offerId());
        var last = store.claimPending().getFirst();
        check(last.attempt() == 3 && !last.token().equals(expired.token()) && store.finish(expired, result(99)) == STALE,
                "Expired claim overwrote its successor");
        expire(created.offerId());
        check(store.claimPending().isEmpty() && "FAILED".equals(state(raw.sourceUrl(), "processing_state")), "Retry cap was ignored");
        check(store.requeue(created.offerId(), revision.revisionId()), "Explicit requeue failed");
        var high = store.claimPending().getFirst();
        check(store.finish(high, result(95)).stored(), "High score was not written");
        check(store.requeue(created.offerId(), revision.revisionId()), "Processed work could not be requeued");
        var low = store.claimPending().getFirst();
        var concurrent = parallel(() -> store.finish(low, result(30)).stored(),
                () -> store.decide(raw.sourceUrl(), OfferStore.Decision.REJECTED));
        check(concurrent.stream().allMatch(Boolean::booleanValue), "Concurrent explicit decision and completion failed");
        check("REJECTED".equals(state(raw.sourceUrl(), "user_decision")) && "30".equals(state(raw.sourceUrl(), "priority_score")),
                "Lower score or protected decision was not persisted");
        check(!store.reserveNotification(created.offerId(), revision.revisionId()) && store.notificationCandidates(null).stream()
                .noneMatch(candidate -> candidate.offer().id().equals(created.offerId().toString())), "Rejected offer selected for notification");
    }

    private void notificationGuards() {
        var digest = new OfferStore.ProcessingResult(90.0, 90.0, MatchingBand.DIGEST, false);

        var revised = offer("guard/revised", "guard", "revised", "original");
        store.observe(revised);
        var change = store.observe(revised.withRawDescription("changed before first claim"));
        check(store.finish(onlyClaim(), digest) == STORED, "New revision qualified for a notification");
        assertSuppressed(change);

        var requeued = store.observe(offer("guard/requeued", "guard", "requeued", "original"));
        check(!store.reserveNotification(requeued.offerId(), requeued.revisionId()), "Pending offer authorized a send");
        var initial = onlyClaim();
        check(!store.reserveNotification(requeued.offerId(), requeued.revisionId()), "Claimed offer authorized a send");
        check(store.finish(initial, digest) == NOTIFICATION_ELIGIBLE, "Initial digest did not qualify");
        check(store.requeue(requeued.offerId(), requeued.revisionId()), "Eligible unsent offer could not be requeued");
        var reassessment = onlyClaim();
        check(reassessment.attempt() == 1 && store.finish(reassessment, digest) == STORED,
                "Explicit reassessment restored notification eligibility");
        assertSuppressed(requeued);

        var failed = store.observe(offer("guard/failed", "guard", "failed", "original"));
        check(store.fail(onlyClaim()), "First failure was not stored");
        expire(failed.offerId());
        var retry = onlyClaim();
        check(retry.attempt() == 2 && store.finish(retry, digest) == STORED, "Retry qualified for a notification");
        assertSuppressed(failed);

        var interrupted = store.observe(offer("guard/interrupted", "guard", "interrupted", "original"));
        var stale = onlyClaim();
        expire(interrupted.offerId());
        check(store.finish(stale, digest) == STALE, "Expired first claim qualified for a notification");
        var recovered = onlyClaim();
        check(recovered.attempt() == 2 && store.finish(stale, digest) == STALE,
                "Superseded first claim qualified for a notification");
        check(store.finish(recovered, digest) == STORED, "Recovered claim qualified for a notification");
        assertSuppressed(interrupted);
    }

    private void assertSuppressed(OfferStore.Observation observation) {
        check(!store.reserveNotification(observation.offerId(), observation.revisionId()), "Suppressed offer authorized a send");
        check(store.notificationCandidates(null).stream().noneMatch(candidate -> candidate.revisionId() == observation.revisionId()),
                "Suppressed offer appeared in the pending selector");
        check(store.notificationCandidates(MatchingBand.DIGEST).stream()
                .noneMatch(candidate -> candidate.revisionId() == observation.revisionId()),
                "Suppressed offer appeared in the digest selector");
    }

    private OfferStore.Claim onlyClaim() {
        var claims = store.claimPending();
        check(claims.size() == 1, "Expected one available claim for the fixture");
        return claims.getFirst();
    }

    private void manualImports() throws Exception {
        String body = "Build a synthetic Java scheduler and document tests for all recurring jobs.";
        var linked = manualFixture("https://jobs.test/manual-stage?job=5#details", body);
        var created = parallel(() -> imports.create(linked), () -> imports.create(linked));
        var first = created.getFirst();
        check(created.stream().map(ManualOfferImports.Result::importId).distinct().count() == 1
                && created.stream().filter(result -> !result.duplicate()).count() == 1, "Concurrent URL import duplicated");
        var canonical = imports.create(linked.withSourceUrl("HTTPS://JOBS.TEST/manual-stage?job=5#details"));
        check(canonical.duplicate() && canonical.offerId().equals(first.offerId()), "Canonical URL did not resolve");
        var distinct = imports.create(linked.withSourceUrl("https://jobs.test/manual-stage?job=6#details"));
        check(!distinct.offerId().equals(first.offerId()), "Canonicalization removed a meaningful query");
        expectManual("OFFER_IDENTITY_OR_REVISION_CONFLICT", () -> imports.create(manualFixture(linked.sourceUrl(), body + " Rewritten.")));
        expectManual("OFFER_IDENTITY_OR_REVISION_CONFLICT", () -> imports.create(linked.withSourceUrl("https://AMBIGUOUS.test/job")));

        var text = manualFixture(null, body);
        var textResult = imports.create(text);
        check(imports.create(manualFixture(null, "  " + body + "  ")).offerId().equals(textResult.offerId()),
                "Normalized URL-less repeat lost identity");
        var otherText = imports.create(manualFixture(null, body + " Different vacancy."));
        check(!otherText.offerId().equals(textResult.offerId()), "Different text-only offers were merged");
        check(store.decideById(textResult.offerId(), OfferStore.Decision.APPLIED), "UUID decision did not use the lifecycle");
        var revision = imports.revise(textResult.offerId(), textResult.offerRevision(), manualFixture(null, body + " Corrected details."));
        check(revision.observation() == UPDATED && revision.offerId().equals(textResult.offerId())
                && !revision.offerRevision().equals(textResult.offerRevision())
                && store.findRevision(textResult.offerId(), textResult.offerRevision()).orElseThrow().rawDescription().equals(body),
                "Explicit amendment replaced an immutable revision");
        check(imports.create(text).offerId().equals(textResult.offerId()), "Previous text fingerprint was lost");
        check(imports.revise(textResult.offerId(), textResult.offerRevision(), manualFixture(null, body + " Corrected details.")).duplicate(),
                "Repeated amendment created another revision");
        expectManual("OFFER_IDENTITY_OR_REVISION_CONFLICT",
                () -> imports.revise(textResult.offerId(), revision.offerRevision(), manualFixture(null, body + " Different vacancy.")));
        check(count("SELECT count(*) FROM offer_lifecycle WHERE offer_id=? AND user_decision='APPLIED' AND actionable_url IS NULL",
                textResult.offerId()) == 1, "Manual amendment cleared the decision or fabricated a URL");

        var rich = offer("manual-existing", "feed", "manual-existing", "Detailed description from a provider with stable external ID");
        var provider = store.observe(rich);
        var duplicate = imports.create(manualFixture(rich.sourceUrl(), body));
        check(duplicate.duplicate() && duplicate.offerId().equals(provider.offerId()) && duplicate.offerRevision() == provider.revisionId(),
                "Manual copy displaced an existing provider revision");
        check(count("SELECT count(*) FROM offer_lifecycle WHERE offer_id=? AND notifications_allowed", provider.offerId()) == 1,
                "Import changed provider notification eligibility");
        check(store.findRevision(provider.offerId(), provider.revisionId()).orElseThrow().rawDescription().equals(rich.rawDescription()),
                "Manual copy removed richer provider content");
        check(store.decideById(provider.offerId(), OfferStore.Decision.REJECTED), "Provider fixture decision failed");
        check(imports.create(manualFixture(rich.sourceUrl(), body)).duplicate(), "Manual copy of decided offer created work");
        check(count("SELECT count(*) FROM offer_lifecycle WHERE offer_id=? AND user_decision='REJECTED' AND NOT notifications_allowed",
                provider.offerId()) == 1, "Manual copy reset an existing decision");
        var observed = store.observe(offer("manual-stage?job=5#details", "provider", "manual-authoritative", "Authoritative provider revision"));
        check(observed.state() == UPDATED && observed.offerId().equals(first.offerId())
                && store.findRevision(first.offerId(), first.offerRevision()).orElseThrow().provenance() == JobOfferRecord.Provenance.MANUAL,
                "Provider did not preserve the manual history and identity");

        String draftUrl = "https://jobs.test/manual-draft";
        var draftRequest = manualFixture(draftUrl, null);
        var drafts = parallel(() -> imports.create(draftRequest), () -> imports.create(draftRequest));
        var draft = drafts.getFirst();
        check(draft.state() == ManualOfferImports.State.DRAFT && drafts.getLast().importId().equals(draft.importId())
                && store.findRevision(draft.importId(), 1).isEmpty(), "Concurrent URL drafts duplicated");
        var corrections = imports.complete(draft.importId(), 1, manualFixture(draftUrl + "?fixed=1", "Pending details"));
        check(corrections.state() == ManualOfferImports.State.DRAFT && corrections.draftVersion() == 2,
                "Incomplete correction failed to keep a draft");
        expectManual("DRAFT_VERSION_CONFLICT", () -> imports.complete(draft.importId(), 1, text));
        var completions = parallel(() -> imports.complete(draft.importId(), 2, text), () -> imports.complete(draft.importId(), 2, text));
        check(completions.stream().map(ManualOfferImports.Result::offerId).distinct().count() == 1
                && completions.stream().filter(result -> !result.duplicate()).count() == 1,
                "Concurrent completion created duplicate work");
        expectManual("IMPORT_CLOSED", () -> imports.complete(draft.importId(), 2, linked));
        expectManual("IMPORT_CLOSED", () -> imports.cancel(draft.importId()));
        var cancellable = imports.create(draftRequest);
        check(imports.cancel(cancellable.importId()).state() == ManualOfferImports.State.CANCELLED
                && imports.cancel(cancellable.importId()).duplicate(), "Cancellation was not retry-safe");
        expectManual("IMPORT_CLOSED", () -> imports.complete(cancellable.importId(), 1, text));

        try (var listener = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))) {
            listener.setSoTimeout(200);
            String watched = "http://127.0.0.1:" + listener.getLocalPort();
            var unusedDraft = imports.create(manualFixture(watched + "/draft", null));
            imports.create(manualFixture(watched + "/original", body + " <a href='" + watched + "/linked'>synthetic</a>"));
            try (var connection = listener.accept()) {
                throw new AssertionError("Manual import performed an HTTP connection");
            } catch (SocketTimeoutException expected) {
                check(imports.get(unusedDraft.importId()).draft() != null, "URL-only request lost its draft");
            }
        }

        for (int i = 0; i < OfferStore.BATCH_SIZE; i++) {
            imports.create(manualFixture("https://jobs.test/manual-batch/" + i, body));
        }
        long beforeQueue = lastNotification();
        var cycle = orchestrator(List.of());
        cycle.runIngestion();
        check(cycle.lastReport().processed() == OfferStore.BATCH_SIZE && queuedSince(beforeQueue).isEmpty(),
                "Manual batch bypassed the durable limit or sent a notification");
        cycle.runIngestion();
        check(cycle.lastReport().processed() > 0 && cycle.lastReport().processed() < OfferStore.BATCH_SIZE && queuedSince(beforeQueue).isEmpty(),
                "Manual remainder did not resume on the next cycle");
        check(count("""
                SELECT count(*) FROM offer_lifecycle l JOIN offer_content_revision r ON r.id=l.current_revision_id
                WHERE r.provenance=? AND (l.notifications_allowed OR l.notification_attempted_at IS NOT NULL
                  OR l.notification_state <> 'NOT_SENT' OR l.processing_state <> 'PROCESSED')
                """, "MANUAL") == 0, "Manual offers did not finish in the normal queue without notification eligibility");
        System.out.println("Manual PostgreSQL identities, concurrent imports and draft completion, provenance, decisions and batches verified.");
    }

    private ManualOfferRequest manualFixture(String url, String description) {
        return new ManualOfferRequest(url, "Synthetic board", null, null, description, null, null,
                null, null, null, null, null, null, null).normalize();
    }

    private static void expectManual(String code, Runnable action) {
        try {
            action.run();
            throw new AssertionError("Expected manual import rejection: " + code);
        } catch (ManualOfferException error) {
            check(code.equals(error.getCode()), "Unexpected manual import rejection: " + error.getCode());
        }
    }

    private void prepareNotificationBatch() {
        long beforeQueue = lastNotification();
        var batch = batchOffers();
        var cycle = orchestrator(batch);
        cycle.runIngestion();
        check(cycle.lastReport().created() == batch.size() && cycle.lastReport().processed() == OfferStore.BATCH_SIZE,
                "Expected all observations to persist but only one batch to process");
        check(count("SELECT count(*) FROM job_offers WHERE source_url LIKE ?", BATCH_URL + "%") == batch.size(),
                "Observations beyond the batch limit were not persisted");
        check(queuedSince(beforeQueue).size() == OfferStore.BATCH_SIZE, "Expected one first notification per processed offer");
        check(pendingFirstNotifications() == DEFERRED, "The deferred offers lost their initial eligibility");
        check(store.decide(deferredUrl(3), OfferStore.Decision.APPLIED) && store.decide(deferredUrl(4), OfferStore.Decision.REJECTED),
                "Could not set a decision before the first claim");
    }

    private void resumeNotificationBatch() {
        check(pendingFirstNotifications() == DEFERRED - 2, "Deferred eligibility did not survive restart or a decision");
        long beforeQueue = lastNotification();
        var cycle = orchestrator(List.of());
        cycle.runIngestion();
        check(cycle.lastReport().returnedOffers() == 0 && cycle.lastReport().processed() == DEFERRED,
                "Deferred offers did not process without provider observations after restart");
        check(queuedSince(beforeQueue).equals(List.of(deferredUrl(0))), "Only the undecided deferred instant offer should notify");
        check("APPLIED".equals(state(deferredUrl(3), "user_decision")) && "REJECTED".equals(state(deferredUrl(4), "user_decision")),
                "Delayed processing overwrote a user decision");
        var notifications = new OfferNotifications(store, new OfferContentBuilder(), true, true);
        notifications.digest();
        notifications.pending();
        var expected = List.of(deferredUrl(0), deferredUrl(1), deferredUrl(2));
        check(queuedSince(beforeQueue).equals(expected), "Digest and pending selectors did not queue the eligible deferred offers");

        var repeated = orchestrator(batchOffers());
        repeated.runIngestion();
        notifications.digest();
        notifications.pending();
        check(repeated.lastReport().duplicates() == batchOffers().size() && repeated.lastReport().processed() == 0
                && queuedSince(beforeQueue).equals(expected), "Repeated observations or selectors duplicated a notification");
        check(count("""
                SELECT count(*) FROM offer_lifecycle JOIN notification_item USING (offer_id)
                WHERE actionable_url LIKE ? AND notification_attempted_at IS NULL
                    AND notification_state = 'NOT_SENT' AND delivered_at IS NULL
                """, BATCH_URL + "%") == OfferStore.BATCH_SIZE + 3,
                "Expected one intent per eligible offer without marking delivery confirmed");
        System.out.println("03B notification batch passed after restart (37 observations, 32 + 5 processed, 35 intents).");
    }

    private long pendingFirstNotifications() {
        return count("""
                SELECT count(*) FROM offer_lifecycle WHERE actionable_url LIKE ? AND processing_state = 'PENDING'
                    AND attempts = 0 AND notifications_allowed AND notification_attempted_at IS NULL
                """, BATCH_URL + "%");
    }

    private List<JobOfferRecord> batchOffers() {
        return IntStream.range(0, OfferStore.BATCH_SIZE + DEFERRED).mapToObj(index -> {
            String description = switch (index - OfferStore.BATCH_SIZE) {
                case 1 -> "digest fixture";
                case 2 -> "tracking fixture";
                default -> "instant fixture";
            };
            return offer("batch/" + index, "batch", Integer.toString(index), description);
        }).toList();
    }

    private String deferredUrl(int index) {
        return BATCH_URL + (OfferStore.BATCH_SIZE + index);
    }

    private long lastNotification() {
        return jdbc.queryForObject("SELECT coalesce(max(id),0) FROM notification_outbox", Long.class);
    }

    private List<String> queuedSince(long id) {
        return jdbc.queryForList("""
                SELECT l.actionable_url FROM notification_item i JOIN offer_lifecycle l USING (offer_id)
                WHERE i.notification_id>? ORDER BY i.notification_id,i.position
                """, String.class, id);
    }

    private OfferIngestionOrchestrator orchestrator(List<JobOfferRecord> offers) {
        JobProvider provider = new JobProvider() {
            public String sourceName() { return "feed"; }
            public Scope scope() { return Scope.GLOBAL; }
            public List<JobOfferRecord> fetchOffers(SearchContext ignored, ProviderRunMetrics metrics) { return offers; }
        };
        return orchestratorWithProviders(offers.isEmpty() ? List.of() : List.of(provider));
    }

    private OfferIngestionOrchestrator orchestratorWithProviders(List<JobProvider> providers) {
        var parameters = new JobSearchParametersProvider(config, new com.workdone.backend.joboffer.analysis.MustHaveGroupConfig());
        var processor = new OfferProcessor(null, null, null, new OfferAnalysisFacade(java.util.Optional.empty()), null, null) {
            @Override public JobOfferRecord prepare(JobOfferRecord offer, float[] candidate, float[] vector) {
                return "filter this fixture".equals(offer.rawDescription()) ? null : offer.withMatchingScore(97.0);
            }
            @Override public JobOfferRecord grade(JobOfferRecord offer) { return offer.withPriorityScore(96.0); }
            @Override public MatchingBand band(JobOfferRecord offer) {
                return switch (offer.rawDescription()) {
                    case "digest fixture" -> MatchingBand.DIGEST;
                    case "tracking fixture" -> MatchingBand.TRACKING;
                    case null, default -> MatchingBand.INSTANT;
                };
            }
        };
        var ai = new AiExecutionPolicy(new OfferAiProperties(List.of(), "0", null, null, null, null), new StandardEnvironment());
        return new OfferIngestionOrchestrator(providers,
                new OfferEnricher(new OfferFingerprintFactory()), store, processor, candidate,
                new OfferNotifications(store, new OfferContentBuilder(), true, true), embeddings, parameters, config, ai, new ProviderErrorMetrics());
    }

    private JobOfferRecord offer(String path, String platform, String externalId, String description) {
        return JobOfferRecord.builder().sourceUrl("https://jobs.test/" + path).externalId(externalId).sourcePlatform(platform)
                .title("Same title").companyName("Same company").location("Remote").fingerprint("same-hint")
                .rawDescription(description).techStack(List.of("java", "postgres")).build();
    }

    private OfferStore.ProcessingResult result(double score) {
        return new OfferStore.ProcessingResult(score, score, MatchingBand.ARCHIVED, false);
    }

    private void expire(UUID id) {
        jdbc.update("UPDATE offer_lifecycle SET work_due_at = statement_timestamp() - INTERVAL '1 second' WHERE offer_id = ?", id);
    }

    private String state(String url, String column) {
        return jdbc.queryForObject("SELECT l." + column + "::text FROM offer_lifecycle l JOIN offer_url_alias a ON a.offer_id=l.offer_id WHERE a.source_url=?",
                String.class, url);
    }

    private long count(String sql, Object arg) { return jdbc.queryForObject(sql, Long.class, arg); }

    private static <T> List<T> parallel(Callable<T> first, Callable<T> second) throws Exception {
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var pending = executor.invokeAll(List.of(first, second));
            return List.of(pending.getFirst().get(), pending.getLast().get());
        }
    }

    private static void check(boolean passed, String message) {
        if (!passed) throw new AssertionError(message);
    }
}
