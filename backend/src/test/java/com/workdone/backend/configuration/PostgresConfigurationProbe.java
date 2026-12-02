package com.workdone.backend.configuration;

import com.workdone.backend.common.config.WorkDoneProperties;
import com.workdone.backend.joboffer.analysis.DynamicConfigService;
import com.workdone.backend.joboffer.analysis.MustHaveGroupConfig;
import com.workdone.backend.joboffer.ingestion.JobSearchParametersProvider;
import com.workdone.backend.profile.service.CandidateProfileService;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

import javax.sql.DataSource;
import java.util.EnumMap;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import static com.workdone.backend.configuration.SearchProfile.Key.*;

public final class PostgresConfigurationProbe {
    private final ConfigurationStore store;
    private final JdbcTemplate jdbc;

    private PostgresConfigurationProbe(ConfigurationStore store, JdbcTemplate jdbc) {
        this.store = store;
        this.jdbc = jdbc;
    }

    public static void main(String[] args) throws Exception {
        var env = System.getenv();
        var source = new DriverManagerDataSource("jdbc:postgresql://" + env.get("DB_HOST") + ":"
                + env.get("DB_PORT") + "/" + env.get("DB_NAME"), env.get("DB_USERNAME"), env.get("DB_PASSWORD"));
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(DataSource.class, () -> source);
            context.registerBean(JdbcTemplate.class, () -> new JdbcTemplate(source));
            context.registerBean(JdbcTransactionManager.class, () -> new JdbcTransactionManager(source));
            context.register(Transactions.class, JdbcConfigurationStore.class, ConfigurationJson.class);
            context.refresh();
            var probe = new PostgresConfigurationProbe(context.getBean(ConfigurationStore.class), context.getBean(JdbcTemplate.class));
            probe.bootstrapAndProfiles();
            probe.concurrentUpdates();
            probe.failedWritesRollBack();
            probe.pinnedIngestionSnapshot();
        }
        System.out.println("03C1 PostgreSQL configuration probe passed (bootstrap, profiles, activation, concurrent updates, rollback, snapshot).");
    }

    @EnableTransactionManagement
    static class Transactions {}

    private void bootstrapAndProfiles() {
        var initial = store.active();
        var config = new DynamicConfigService(new WorkDoneProperties(null, null, null, null, null, null), store);
        var candidate = new CandidateProfileService(null, null);
        var search = new JobSearchParametersProvider(candidate, config, new MustHaveGroupConfig(candidate));
        var legacyContexts = search.getContexts();
        long countBefore = count("configuration_revision");
        store.bootstrap(() -> { throw new AssertionError("Existing configuration was replaced by defaults"); });
        check(store.active().equals(initial) && count("configuration_revision") == countBefore, "Repeated bootstrap wrote a revision");
        var profiles = store.profiles();
        check(profiles.size() == 9 && count("search_profile") == 9 && count("search_profile_revision") == 9,
                "Expected exactly nine profile templates");
        check(profiles.stream().allMatch(p -> !p.settings().enabled() && p.revision() == 1), "Template was enabled or duplicated");
        var other = store.profile(OTHER_INCOME, 1);
        check(!other.settings().criteria().required().isEmpty() && !other.settings().criteria().exclusions().isEmpty(),
                "Other opportunities template lacks positive criteria or exclusions");

        var javaBefore = store.profile(JAVA_BACKEND, 1);
        var changed = new SearchProfile.Settings(1, "Synthetic backend profile", true, Preferences.Priority.HIGH,
                List.of(JAVA_BACKEND), new Preferences.Criteria(List.of(), null, null, null), Preferences.EMPTY);
        var java = store.createProfile(JAVA_BACKEND, new SearchProfile.NewRevision(1, changed));
        var qa = store.createProfile(QA_TESTING, new SearchProfile.NewRevision(1, new SearchProfile.Settings(1,
                "Synthetic QA profile", true, Preferences.Priority.LOW, List.of(QA_TESTING), null, null)));
        check(java.id().equals(javaBefore.id()) && java.profileCreatedAt().equals(javaBefore.profileCreatedAt())
                && !store.profile(JAVA_BACKEND, 1).settings().enabled() && !javaBefore.settings().displayName().equals(java.settings().displayName()),
                "Profile identity or history was rewritten");
        expect(ConfigurationException.class, () -> store.createProfile(JAVA_BACKEND, new SearchProfile.NewRevision(1, changed)));

        var previous = initial.revision().configuration();
        var refs = new EnumMap<SearchProfile.Key, Integer>(previous.profiles());
        var global = new Preferences(new Preferences.Location(List.of(Preferences.WorkMode.REMOTE), List.of("DE"), null,
                List.of(Preferences.Region.EEA), null, 2, null, null, null, null, null), null, null, null);
        var settings = new SettingsSnapshot(1, previous.settings().legacy(), global,
                new Preferences.Criteria(List.of("synthetic"), List.of("documented"), null, null));
        refs.put(JAVA_BACKEND, java.revision());
        refs.put(QA_TESTING, qa.revision());
        var draft = store.create(new ConfigurationStore.Draft(settings, refs));
        check(store.active().equals(initial) && store.revision(initial.revision().revision()).configuration().profiles().get(JAVA_BACKEND) == 1,
                "A draft modified the active revision or historical references");
        var effective = java.effective(settings);
        check(effective.criteria().keywords().isEmpty() && effective.criteria().required().equals(List.of("documented"))
                && effective.preferences().location().countriesAllowed().equals(List.of("DE")), "Profile inheritance lost an override");
        var activated = store.activate(draft.revision(), initial.activationVersion());
        var inheritedLocation = store.profile(JAVA_BACKEND, java.revision()).effective(activated.revision().configuration().settings())
                .preferences().location();
        check(store.active().revision().configuration().profiles().get(JAVA_BACKEND) == 2
                && store.active().revision().configuration().profiles().get(QA_TESTING) == 2, "Profile selection was partial");
        check(Integer.valueOf(2).equals(inheritedLocation.maxOfficeDays()), "The global office-day limit was not retained");
        check(search.getContexts().equals(legacyContexts), "Activated profiles changed legacy provider search contexts");
        var restored = store.activate(initial.revision().revision(), activated.activationVersion());
        check(restored.revision().equals(initial.revision()) && restored.activationVersion() > activated.activationVersion(),
                "Configuration rollback overwrote history or reused the token");
        expect(ConfigurationException.class, () -> store.activate(draft.revision(), initial.activationVersion()));
        check(store.history(2, Integer.MAX_VALUE).size() == 2, "History is not bounded");
        check(store.history(2, draft.revision()).stream().noneMatch(r -> r.revision() >= draft.revision()), "History cursor was ignored");

        refs.put(JAVA_BACKEND, 9999);
        expect(ConfigurationException.class, () -> store.create(new ConfigurationStore.Draft(settings, refs)));
        check(store.active().equals(restored), "Invalid profile reference changed the active revision");
        expect(DataAccessException.class, () -> jdbc.update("UPDATE configuration_revision SET settings='{}'::jsonb WHERE revision=?", draft.revision()));
        expect(DataAccessException.class, () -> jdbc.update("UPDATE search_profile_revision SET settings='{}'::jsonb WHERE search_profile_id=?", java.id()));
        expect(DataAccessException.class, () -> jdbc.update("""
                INSERT INTO configuration_search_profile VALUES (?, ?, ?)
                """, draft.revision(), java.id(), 1));
    }

    private void concurrentUpdates() throws Exception {
        var initial = store.active();
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var writes = workers.invokeAll(List.<Callable<ConfigurationStore.Active>>of(
                    () -> store.updateLegacy(value -> value.patch("remote", "false"), null),
                    () -> store.updateLegacy(value -> value.patch("seniority", "mid"), null)));
            for (var write : writes) write.get();
            var result = store.active();
            var legacy = result.revision().configuration().settings().legacy();
            check(result.activationVersion() == initial.activationVersion() + 2 && !legacy.allowRemoteSearch()
                    && legacy.preferredSeniority().equals("mid"), "Concurrent legacy changes overwrote one another");
            var stale = workers.invokeAll(List.<Callable<Boolean>>of(
                    () -> activateOnce(initial.revision().revision(), result.activationVersion()),
                    () -> activateOnce(initial.revision().revision(), result.activationVersion())));
            check(stale.get(0).get() != stale.get(1).get(), "Stale optimistic updates both succeeded");
        }
    }

    private boolean activateOnce(int revision, long expected) {
        try {
            store.activate(revision, expected);
            return true;
        } catch (ConfigurationException e) {
            if (e.reason() != ConfigurationException.Reason.CONFLICT) throw e;
            return false;
        }
    }

    private void failedWritesRollBack() {
        var previous = store.active();
        long revisions = count("configuration_revision");
        long associations = count("configuration_search_profile");
        expect(ConfigurationException.class, () -> store.updateLegacy(value -> value.patch("remote", "invalid"), null));
        jdbc.execute("""
                CREATE FUNCTION fixture_block_activation() RETURNS TRIGGER LANGUAGE plpgsql AS $$
                BEGIN RAISE EXCEPTION 'fixture activation failure' USING ERRCODE = '23514'; END;
                $$
                """);
        jdbc.execute("""
                CREATE TRIGGER fixture_fail_activation BEFORE UPDATE ON active_configuration
                FOR EACH ROW EXECUTE FUNCTION fixture_block_activation()
                """);
        try {
            expect(DataAccessException.class, () -> store.updateLegacy(value -> value.patch("semantic", "73"), null));
            check(store.active().equals(previous) && count("configuration_revision") == revisions
                    && count("configuration_search_profile") == associations, "Failed activation did not roll back the entire revision");
        } finally {
            jdbc.execute("DROP TRIGGER fixture_fail_activation ON active_configuration");
            jdbc.execute("DROP FUNCTION fixture_block_activation()");
        }
    }

    private void pinnedIngestionSnapshot() throws Exception {
        var config = new DynamicConfigService(new WorkDoneProperties(null, null, null, null, null, null), store);
        var active = config.active();
        var previous = config.snapshot();
        try (var pinned = config.pinLegacySettings(); var worker = Executors.newVirtualThreadPerTaskExecutor()) {
            worker.submit(() -> config.updateConfig("semantic", "74")).get();
            check(config.snapshot().equals(previous) && config.getThresholds().semantic() == previous.thresholds().semantic(),
                    "Running ingestion observed a newer snapshot");
            check(worker.submit(() -> config.getThresholds().semantic()).get() == 74, "Committed settings were not visible to a new run");
        }
        check(config.getThresholds().semantic() == 74, "Pinned settings were retained after ingestion closed");
        store.activate(active.revision().revision(), store.active().activationVersion());
    }

    private long count(String table) { return jdbc.queryForObject("SELECT count(*) FROM " + table, Long.class); }

    private static void expect(Class<? extends RuntimeException> type, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException e) {
            if (!type.isInstance(e)) throw e;
            return;
        }
        throw new AssertionError("Expected " + type.getSimpleName());
    }

    private static void check(boolean passed, String message) {
        if (!passed) throw new AssertionError(message);
    }
}
