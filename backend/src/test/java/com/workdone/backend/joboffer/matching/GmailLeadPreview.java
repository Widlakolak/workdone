package com.workdone.backend.joboffer.matching;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.workdone.backend.configuration.ConfigurationException;
import com.workdone.backend.configuration.ConfigurationJson;
import com.workdone.backend.configuration.LegacySettings;
import com.workdone.backend.configuration.Preferences;
import com.workdone.backend.configuration.SettingsSnapshot;
import com.workdone.backend.joboffer.analysis.ScoreThresholds;
import com.workdone.backend.configuration.JdbcConfigurationStore;
import com.workdone.backend.configuration.SearchProfile;
import com.workdone.backend.joboffer.ingestion.email.LocalGmailDatabase;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Explicit local entry point outside the application runtime. */
public final class GmailLeadPreview {
    private static final String USAGE = """
            gmailLeadPreview --content-summary
            gmailLeadPreview [--source SOURCE] [--title TEXT] [--company TEXT] [--location TEXT]
                             [--external-id ID] [--url TEXT] [--limit 1..100] [--offset N]
                             [--profiles-file FILE]
            """;

    private GmailLeadPreview() {}

    public static void main(String[] args) {
        if (args.length == 1 && "--help".equals(args[0])) {
            System.out.print(USAGE);
            return;
        }
        try {
            var page = args.length == 1 && "--content-summary".equals(args[0])
                    ? contentSummary(LocalGmailDatabase.fromEnvironment())
                    : preview(Filters.parse(args));
            System.out.println(new ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(page));
        } catch (IllegalArgumentException e) {
            fail("Invalid preview options, external profiles file or local database environment.\n" + USAGE);
        } catch (DataAccessException | TransactionException e) {
            fail("Could not read the local Gmail database. Check the connection, V25 schema and read permissions.");
        } catch (IllegalStateException | JsonProcessingException e) {
            fail("Could not load active profile data or format the preview.");
        }
    }

    private static Page preview(Filters filters) {
        return read(LocalGmailDatabase.fromEnvironment(), filters);
    }

    static Page read(DataSource source, Filters filters) {
        return readOnly(source, status -> readPage(new JdbcTemplate(source), filters));
    }

    private static <T> T readOnly(DataSource source, TransactionCallback<T> action) {
        var manager = new JdbcTransactionManager(source);
        manager.setEnforceReadOnly(true);
        var transaction = new TransactionTemplate(manager);
        transaction.setReadOnly(true);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        return transaction.execute(action);
    }

    private static Page readPage(JdbcTemplate jdbc, Filters filters) {
        var leads = jdbc.query("""
                SELECT provider_namespace, external_id, canonical_url, title, company, location, state
                FROM email_alert_lead
                WHERE state = 'UNVERIFIED_INCOMPLETE'
                    AND (? = '' OR provider_namespace = ?)
                    AND strpos(lower(title), lower(?)) > 0
                    AND strpos(lower(coalesce(company, '')), lower(?)) > 0
                    AND strpos(lower(coalesce(location, '')), lower(?)) > 0
                    AND (? = '' OR external_id = ?)
                    AND strpos(lower(canonical_url), lower(?)) > 0
                ORDER BY provider_namespace COLLATE "C", external_id COLLATE "C"
                LIMIT ? OFFSET ?
                """, (rs, row) -> new Lead(rs.getString(1), rs.getString(2), rs.getString(3),
                rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7)),
                filters.source(), filters.source(), filters.title(), filters.company(), filters.location(),
                filters.externalId(), filters.externalId(), filters.url(), filters.limit() + 1, filters.offset());

        var profiles = new EnumMap<SearchProfile.Key, SearchProfile.Settings>(SearchProfile.Key.class);
        Integer configurationRevision = null;
        if (filters.fileProfiles() != null) {
            profiles.putAll(filters.fileProfiles());
        } else if (Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM active_configuration WHERE singleton)",
                Boolean.class))) {
            var store = new JdbcConfigurationStore(jdbc, new ConfigurationJson());
            var active = store.active().revision();
            configurationRevision = active.revision();
            var selection = active.configuration();
            selection.profiles().forEach((key, revision) -> {
                var profile = store.profile(key, revision);
                if (profile.settings().enabled()) profiles.put(key, profile.effective(selection.settings()));
            });
        }

        var groups = new EnumMap<LeadProfilePreview.Group, List<Entry>>(LeadProfilePreview.Group.class);
        for (var group : LeadProfilePreview.Group.values()) groups.put(group, new ArrayList<>());
        leads.stream().limit(filters.limit()).forEach(lead -> {
            var result = LeadProfilePreview.review(lead.title(), profiles);
            groups.get(result.group()).add(new Entry(lead, result.roles(), result.profiles(), result.reason()));
        });
        Long nextOffset = leads.size() > filters.limit() ? filters.offset() + (long) filters.limit() : null;
        return new Page(filters.fileProfiles() == null ? "DATABASE" : "FILE", configurationRevision,
                List.copyOf(profiles.keySet()), filters.limit(), filters.offset(), nextOffset, groups);
    }

    private record ProfilesFile(Map<SearchProfile.Key, SearchProfile.Settings> profiles) {
        static Map<SearchProfile.Key, SearchProfile.Settings> load(String filename) {
            try {
                var path = Path.of(filename).toRealPath();
                // Gradle runs the preview and tests from backend/.
                if (path.startsWith(Path.of("..").toRealPath()) || !Files.isRegularFile(path)) {
                    throw new IllegalArgumentException();
                }
                var file = new ConfigurationJson().request(Files.readAllBytes(path), ProfilesFile.class);
                if (file.profiles == null || file.profiles.isEmpty()) throw new IllegalArgumentException();

                // effective() validates OTHER_INCOME. Legacy fields are required by the snapshot but unused here.
                var legacy = new LegacySettings(ScoreThresholds.DEFAULTS, List.of(), List.of(), false, false, "mid");
                var empty = new SettingsSnapshot(1, legacy, Preferences.EMPTY, null);
                var enabled = new EnumMap<SearchProfile.Key, SearchProfile.Settings>(SearchProfile.Key.class);
                file.profiles.forEach((key, settings) -> {
                    if (settings == null) throw new IllegalArgumentException();
                    if (settings.enabled()) {
                        var profile = new SearchProfile.Revision(key, null, null, 1, null, settings);
                        enabled.put(key, profile.effective(empty));
                    }
                });
                return Map.copyOf(enabled);
            } catch (IOException | ConfigurationException e) {
                throw new IllegalArgumentException();
            }
        }
    }

    private static void fail(String message) {
        System.err.println(message);
        System.exit(1);
    }

    // Local access assessment only. Never infer an ATS posting from a title or a portal ID.
    enum ContentBlock {
        INDEED_ACCESS_UNCONFIRMED, LINKEDIN_AUTOMATION_RESTRICTED,
        NOFLUFFJOBS_SYSTEMATIC_EXTRACTION_RESTRICTED, JUSTJOINIT_PERMISSION_UNCONFIRMED,
        UNSUPPORTED_SOURCE;

        static ContentBlock forSource(String source) {
            return switch (source) {
                case "indeed" -> INDEED_ACCESS_UNCONFIRMED;
                case "linkedin" -> LINKEDIN_AUTOMATION_RESTRICTED;
                case "nofluffjobs" -> NOFLUFFJOBS_SYSTEMATIC_EXTRACTION_RESTRICTED;
                case "justjoinit" -> JUSTJOINIT_PERMISSION_UNCONFIRMED;
                default -> UNSUPPORTED_SOURCE;
            };
        }
    }

    static Map<ContentBlock, Long> contentSummary(DataSource source) {
        return readOnly(source, status -> {
            var counts = new EnumMap<ContentBlock, Long>(ContentBlock.class);
            new JdbcTemplate(source).query("""
                    SELECT provider_namespace, count(*) FROM email_alert_lead
                    WHERE state = 'UNVERIFIED_INCOMPLETE'
                    GROUP BY provider_namespace
                    """, rs -> {
                counts.merge(ContentBlock.forSource(rs.getString(1)), rs.getLong(2), Long::sum);
            });
            return counts;
        });
    }

    record Lead(String source, String externalId, String url, String title, String company, String location, String state) {
        @JsonProperty
        ContentBlock contentBlock() {
            return ContentBlock.forSource(source);
        }
    }
    record Entry(Lead lead, List<MatchingVocabulary.Role> roles, List<SearchProfile.Key> matchingProfiles,
                 LeadProfilePreview.Reason reason) {}
    record Page(String configurationSource, Integer configurationRevision, List<SearchProfile.Key> enabledProfiles, int limit, long offset,
                Long nextOffset, Map<LeadProfilePreview.Group, List<Entry>> groups) {}

    record Filters(String source, String title, String company, String location, String externalId, String url,
                   int limit, long offset, Map<SearchProfile.Key, SearchProfile.Settings> fileProfiles) {
        private static final Set<String> OPTIONS = Set.of("--source", "--title", "--company", "--location",
                "--external-id", "--url", "--limit", "--offset", "--profiles-file");

        Filters {
            if (limit < 1 || limit > 100 || offset < 0 || offset > Long.MAX_VALUE - limit) {
                throw new IllegalArgumentException();
            }
        }

        static Filters parse(String... args) {
            var values = new HashMap<String, String>();
            for (int i = 0; i < args.length; i += 2) {
                if (!OPTIONS.contains(args[i]) || i + 1 == args.length) throw new IllegalArgumentException();
                var value = args[i + 1].strip();
                if (value.isEmpty() || value.startsWith("--") || value.length() > 512
                        || values.putIfAbsent(args[i], value) != null) throw new IllegalArgumentException();
            }
            return new Filters(values.getOrDefault("--source", ""), values.getOrDefault("--title", ""),
                    values.getOrDefault("--company", ""), values.getOrDefault("--location", ""),
                    values.getOrDefault("--external-id", ""), values.getOrDefault("--url", ""),
                    Integer.parseInt(values.getOrDefault("--limit", "25")),
                    Long.parseLong(values.getOrDefault("--offset", "0")),
                    values.containsKey("--profiles-file") ? ProfilesFile.load(values.get("--profiles-file")) : null);
        }
    }
}
