package com.workdone.backend.joboffer.matching;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.workdone.backend.configuration.ConfigurationJson;
import com.workdone.backend.configuration.JdbcConfigurationStore;
import com.workdone.backend.configuration.SearchProfile;
import com.workdone.backend.joboffer.ingestion.email.LocalGmailDatabase;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Explicit local entry point outside the application runtime. */
public final class GmailLeadPreview {
    private static final String USAGE = """
            gmailLeadPreview [--source SOURCE] [--title TEXT] [--company TEXT] [--location TEXT]
                             [--external-id ID] [--url TEXT] [--limit 1..100] [--offset N]
            """;

    private GmailLeadPreview() {}

    public static void main(String[] args) {
        if (args.length == 1 && "--help".equals(args[0])) {
            System.out.print(USAGE);
            return;
        }
        try {
            var filters = Filters.parse(args);
            var page = read(LocalGmailDatabase.fromEnvironment(), filters);
            System.out.println(new ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(page));
        } catch (IllegalArgumentException e) {
            fail("Invalid preview options or local database environment.\n" + USAGE);
        } catch (DataAccessException | TransactionException e) {
            fail("Could not read the local Gmail database. Check the connection, V25 schema and read permissions.");
        } catch (IllegalStateException | JsonProcessingException e) {
            fail("Could not load active profile data or format the preview.");
        }
    }

    static Page read(DataSource source, Filters filters) {
        var manager = new JdbcTransactionManager(source);
        manager.setEnforceReadOnly(true);
        var transaction = new TransactionTemplate(manager);
        transaction.setReadOnly(true);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        return transaction.execute(status -> readPage(new JdbcTemplate(source), filters));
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
        if (Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM active_configuration WHERE singleton)",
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
        return new Page(configurationRevision, List.copyOf(profiles.keySet()), filters.limit(), filters.offset(), nextOffset, groups);
    }

    private static void fail(String message) {
        System.err.println(message);
        System.exit(1);
    }

    record Lead(String source, String externalId, String url, String title, String company, String location, String state) {}
    record Entry(Lead lead, List<MatchingVocabulary.Role> roles, List<SearchProfile.Key> matchingProfiles,
                 LeadProfilePreview.Reason reason) {}
    record Page(Integer configurationRevision, List<SearchProfile.Key> enabledProfiles, int limit, long offset,
                Long nextOffset, Map<LeadProfilePreview.Group, List<Entry>> groups) {}

    record Filters(String source, String title, String company, String location, String externalId, String url,
                   int limit, long offset) {
        private static final Set<String> OPTIONS = Set.of("--source", "--title", "--company", "--location",
                "--external-id", "--url", "--limit", "--offset");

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
                    Long.parseLong(values.getOrDefault("--offset", "0")));
        }
    }
}
