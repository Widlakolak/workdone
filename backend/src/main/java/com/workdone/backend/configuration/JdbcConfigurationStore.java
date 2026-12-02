package com.workdone.backend.configuration;

import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.EnumMap;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

import static com.workdone.backend.configuration.ConfigurationException.Reason.*;

@Repository
@Profile("!test")
@DependsOnDatabaseInitialization
public class JdbcConfigurationStore implements ConfigurationStore {
    private static final int CONFIGURATION_LOCK = 574403010;
    private static final String CONFIG_FIELDS = """
            c.revision, c.created_at, jsonb_build_object('settings', c.settings, 'profiles', coalesce((
                SELECT jsonb_object_agg(p.profile_key, ref.search_profile_revision)
                FROM configuration_search_profile ref JOIN search_profile p ON p.id=ref.search_profile_id
                WHERE ref.configuration_revision=c.revision
            ), '{}'::jsonb))::text AS configuration
            """;
    private static final String PROFILE_FIELDS = """
            p.profile_key, p.id, p.created_at AS profile_created_at, r.revision, r.created_at, r.settings::text AS settings
            """;
    private final JdbcTemplate jdbc;
    private final ConfigurationJson json;

    public JdbcConfigurationStore(JdbcTemplate jdbc, ConfigurationJson json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    @Transactional
    public void bootstrap(Supplier<LegacySettings> defaults) {
        lock();
        Active existing = findActive();
        if (existing != null) {
            validateReferences(existing.revision().configuration());
            return;
        }
        if (Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM configuration_revision)", Boolean.class))) {
            throw new IllegalStateException("Missing activation pointer for persisted configuration");
        }
        var profiles = new EnumMap<SearchProfile.Key, Integer>(SearchProfile.Key.class);
        for (var profile : profiles()) profiles.put(profile.key(), profile.revision());
        var initial = createLocked(new Draft(new SettingsSnapshot(1, defaults.get(), Preferences.EMPTY, null), profiles));
        jdbc.update("INSERT INTO active_configuration (revision) VALUES (?)", initial.revision());
    }

    @Override
    public Active active() {
        Active active = findActive();
        if (active == null) throw new IllegalStateException("No active configuration");
        return active;
    }

    private Active findActive() {
        return jdbc.query("SELECT a.activation_version, " + CONFIG_FIELDS + """
                FROM active_configuration a JOIN configuration_revision c ON c.revision=a.revision
                WHERE a.singleton
                """, (rs, row) -> new Active(rs.getLong("activation_version"), configuration(rs)))
                .stream().findFirst().orElse(null);
    }

    @Override
    @Transactional
    public Active updateLegacy(UnaryOperator<LegacySettings> patch, Long expectedActivationVersion) {
        lock();
        Active previous = active();
        if (expectedActivationVersion != null && previous.activationVersion() != expectedActivationVersion) throw conflict();
        Draft old = previous.revision().configuration();
        LegacySettings replacement;
        try {
            replacement = patch.apply(old.settings().legacy());
        } catch (IllegalArgumentException e) {
            throw new ConfigurationException(INVALID, e.getMessage());
        }
        var updated = old.settings().withLegacy(replacement);
        return activateLocked(createLocked(new Draft(updated, old.profiles())), previous.activationVersion());
    }

    @Override
    @Transactional
    public Revision create(Draft draft) {
        lock();
        return createLocked(draft);
    }

    private Revision createLocked(Draft draft) {
        var references = validateReferences(draft);
        int next = jdbc.queryForObject("SELECT coalesce(max(revision), 0) + 1 FROM configuration_revision", Integer.class);
        for (var ref : references) {
            jdbc.update("""
                    INSERT INTO configuration_search_profile (configuration_revision, search_profile_id, search_profile_revision)
                    VALUES (?, ?, ?)
                    """, next, ref.id(), ref.revision());
        }
        return jdbc.queryForObject("""
                INSERT INTO configuration_revision (revision, settings) VALUES (?, ?::jsonb) RETURNING created_at
                """, (rs, row) -> new Revision(next, instant(rs, "created_at"), draft), next, json.write(draft.settings()));
    }

    private List<SearchProfile.Revision> validateReferences(Draft draft) {
        return draft.profiles().entrySet().stream().map(entry -> {
            var ref = profile(entry.getKey(), entry.getValue());
            ref.effective(draft.settings());
            return ref;
        }).toList();
    }

    @Override
    @Transactional
    public Active activate(int revision, long expectedActivationVersion) {
        lock();
        Revision target = revision(revision);
        validateReferences(target.configuration());
        return activateLocked(target, expectedActivationVersion);
    }

    private Active activateLocked(Revision target, long expected) {
        int changed = jdbc.update("""
                UPDATE active_configuration SET revision=?, activation_version=activation_version+1
                WHERE singleton AND activation_version=?
                """, target.revision(), expected);
        if (changed != 1) throw conflict();
        return new Active(expected + 1, target);
    }

    @Override
    public Revision revision(int revision) {
        return jdbc.query("SELECT " + CONFIG_FIELDS + " FROM configuration_revision c WHERE c.revision=?",
                (rs, row) -> configuration(rs), revision).stream().findFirst().orElseThrow(JdbcConfigurationStore::missing);
    }

    @Override
    public List<RevisionSummary> history(int limit, int before) {
        if (limit < 1 || limit > 50 || before < 1) throw new ConfigurationException(INVALID);
        return List.copyOf(jdbc.query("""
                SELECT revision, created_at FROM configuration_revision WHERE revision < ? ORDER BY revision DESC LIMIT ?
                """, (rs, row) -> new RevisionSummary(rs.getInt("revision"), instant(rs, "created_at")), before, limit));
    }

    @Override
    public List<SearchProfile.Revision> profiles() {
        return List.copyOf(jdbc.query("SELECT DISTINCT ON (p.profile_key) " + PROFILE_FIELDS + """
                FROM search_profile p JOIN search_profile_revision r ON r.search_profile_id=p.id
                ORDER BY p.profile_key, r.revision DESC
                """, (rs, row) -> profile(rs)));
    }

    @Override
    public SearchProfile.Revision profile(SearchProfile.Key key, int revision) {
        return jdbc.query("SELECT " + PROFILE_FIELDS + """
                FROM search_profile p JOIN search_profile_revision r ON r.search_profile_id=p.id
                WHERE p.profile_key=? AND r.revision=?
                """, (rs, row) -> profile(rs), key.name(), revision).stream().findFirst().orElseThrow(JdbcConfigurationStore::missing);
    }

    @Override
    @Transactional
    public SearchProfile.Revision createProfile(SearchProfile.Key key, SearchProfile.NewRevision draft) {
        lock();
        var latest = jdbc.query("SELECT " + PROFILE_FIELDS + """
                FROM search_profile p JOIN search_profile_revision r ON r.search_profile_id=p.id
                WHERE p.profile_key=? ORDER BY r.revision DESC LIMIT 1
                """, (rs, row) -> profile(rs), key.name()).stream().findFirst().orElseThrow(JdbcConfigurationStore::missing);
        if (latest.revision() != draft.expectedLatestRevision()) throw conflict();
        int next = latest.revision() + 1;
        return jdbc.queryForObject("""
                INSERT INTO search_profile_revision (search_profile_id, revision, settings) VALUES (?, ?, ?::jsonb) RETURNING created_at
                """, (rs, row) -> new SearchProfile.Revision(key, latest.id(), latest.profileCreatedAt(), next,
                    instant(rs, "created_at"), draft.settings()), latest.id(), next, json.write(draft.settings()));
    }

    private Revision configuration(ResultSet rs) throws SQLException {
        return new Revision(rs.getInt("revision"), instant(rs, "created_at"), json.stored(rs.getString("configuration"), Draft.class));
    }

    private SearchProfile.Revision profile(ResultSet rs) throws SQLException {
        return new SearchProfile.Revision(SearchProfile.Key.valueOf(rs.getString("profile_key")),
                rs.getObject("id", UUID.class), instant(rs, "profile_created_at"), rs.getInt("revision"),
                instant(rs, "created_at"), json.stored(rs.getString("settings"), SearchProfile.Settings.class));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, OffsetDateTime.class).toInstant();
    }

    private void lock() {
        jdbc.execute("SET LOCAL lock_timeout = '5s'");
        jdbc.query("SELECT pg_advisory_xact_lock(?)", ps -> ps.setInt(1, CONFIGURATION_LOCK), rs -> {});
    }

    private static ConfigurationException conflict() { return new ConfigurationException(CONFLICT); }
    private static ConfigurationException missing() { return new ConfigurationException(NOT_FOUND); }
}
