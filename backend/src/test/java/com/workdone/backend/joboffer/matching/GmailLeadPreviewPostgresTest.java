package com.workdone.backend.joboffer.matching;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.workdone.backend.configuration.ConfigurationJson;
import com.workdone.backend.configuration.ConfigurationStore;
import com.workdone.backend.configuration.JdbcConfigurationStore;
import com.workdone.backend.configuration.LegacySettings;
import com.workdone.backend.configuration.Preferences;
import com.workdone.backend.configuration.SearchProfile;
import com.workdone.backend.configuration.SettingsSnapshot;
import com.workdone.backend.joboffer.analysis.ScoreThresholds;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.workdone.backend.configuration.SearchProfile.Key.JAVA_BACKEND;
import static com.workdone.backend.joboffer.matching.LeadProfilePreview.Group.*;
import static org.assertj.core.api.Assertions.assertThat;

@Tag("gmail-postgres")
class GmailLeadPreviewPostgresTest {
    @Test
    void filtersAndPagesV25LeadsWithActiveOrPrivateProfiles(@TempDir Path directory) throws IOException {
        String database = "gmail_preview_" + UUID.randomUUID().toString().replace("-", "");
        var admin = new JdbcTemplate(source("postgres"));
        admin.execute("CREATE DATABASE " + database);
        try {
            var source = source(database);
            Flyway.configure().dataSource(source).target("25").load().migrate();
            var jdbc = new JdbcTemplate(source);
            jdbc.update("""
                    INSERT INTO email_alert_lead (provider_namespace, external_id, canonical_url, title, company, location)
                    VALUES ('linkedin', '2', 'https://example.test/2', 'Java Backend Developer', 'Other Corp', NULL),
                           ('indeed', '3', 'https://example.test/3', 'Java Backend Developer', 'Example_Inc', 'Warsaw'),
                           ('indeed', '1', 'https://example.test/1', 'Java Backend Developer', 'Example_Inc', 'Warsaw'),
                           ('indeed', '2', 'https://example.test/sales', 'Sales Manager', NULL, NULL)
                    """);

            assertThat(GmailLeadPreview.contentSummary(source)).containsExactlyInAnyOrderEntriesOf(Map.of(
                    GmailLeadPreview.ContentBlock.INDEED_ACCESS_UNCONFIRMED, 3L,
                    GmailLeadPreview.ContentBlock.LINKEDIN_AUTOMATION_RESTRICTED, 1L));

            var filtered = GmailLeadPreview.Filters.parse("--source", "indeed", "--title", "JAVA BACKEND",
                    "--company", "example_", "--location", "WARSAW", "--limit", "1");
            var page = GmailLeadPreview.read(source, filtered);
            assertThat(page.configurationRevision()).isNull();
            assertThat(page.enabledProfiles()).isEmpty();
            assertThat(page.nextOffset()).isEqualTo(1L);
            var first = page.groups().get(NEEDS_INFORMATION).getFirst().lead();
            assertThat(first.externalId()).isEqualTo("1");
            assertThat(first.company()).isEqualTo("Example_Inc");
            assertThat(first.location()).isEqualTo("Warsaw");
            assertThat(first.state()).isEqualTo("UNVERIFIED_INCOMPLETE");
            assertThat(GmailLeadPreview.read(source, filtered)).isEqualTo(page);

            var second = GmailLeadPreview.read(source, GmailLeadPreview.Filters.parse("--offset", "1",
                    "--source", "indeed", "--title", "java", "--limit", "1"));
            assertThat(second.groups().get(NEEDS_INFORMATION)).extracting(entry -> entry.lead().externalId())
                    .containsExactly("3");
            assertThat(second.nextOffset()).isNull();
            var noWildcard = GmailLeadPreview.read(source, GmailLeadPreview.Filters.parse("--company", "%"));
            assertThat(noWildcard.groups().values()).allSatisfy(entries -> assertThat(entries).isEmpty());

            var store = new JdbcConfigurationStore(jdbc, new ConfigurationJson());
            var transaction = new TransactionTemplate(new JdbcTransactionManager(source));
            var legacy = new LegacySettings(ScoreThresholds.DEFAULTS, List.of(), List.of(), true, false, "mid");
            transaction.executeWithoutResult(status -> store.bootstrap(() -> legacy));
            var active = store.active();
            var enabled = new SearchProfile.Settings(1, "Fixture Java", true, Preferences.Priority.MEDIUM,
                    List.of(JAVA_BACKEND), null, null);
            var java = transaction.execute(status -> store.createProfile(JAVA_BACKEND, new SearchProfile.NewRevision(1, enabled)));
            assertThat(GmailLeadPreview.read(source, filtered).enabledProfiles()).isEmpty();

            var revisions = new EnumMap<SearchProfile.Key, Integer>(active.revision().configuration().profiles());
            revisions.put(JAVA_BACKEND, java.revision());
            var globals = new Preferences.Criteria(null, null, null, List.of("Sales Manager"));
            var settings = new SettingsSnapshot(1, legacy, Preferences.EMPTY, globals);
            var activation = transaction.execute(status -> {
                var draft = store.create(new ConfigurationStore.Draft(settings, revisions));
                return store.activate(draft.revision(), active.activationVersion());
            });

            var selected = GmailLeadPreview.read(source, GmailLeadPreview.Filters.parse("--external-id", "2", "--url", "/2"));
            assertThat(selected.configurationRevision()).isEqualTo(activation.revision().revision());
            assertThat(selected.configurationSource()).isEqualTo("DATABASE");
            assertThat(selected.enabledProfiles()).containsExactly(JAVA_BACKEND);
            assertThat(selected.groups().get(PRELIMINARY_INTEREST)).singleElement().satisfies(entry -> {
                assertThat(entry.lead().source()).isEqualTo("linkedin");
                assertThat(entry.lead().location()).isNull();
                assertThat(entry.matchingProfiles()).containsExactly(JAVA_BACKEND);
            });
            var file = directory.resolve("profiles.json");
            String json = """
                    {"profiles":{
                      "DATA_ANALYST":{"schemaVersion":1,"displayName":"Data","enabled":true,
                                      "priority":"LOW","roles":["DATA_ANALYST"]},
                      "OTHER_INCOME":{"schemaVersion":1,"displayName":"Other","enabled":false,
                                      "priority":"LOW","roles":["OTHER_INCOME"]}
                    }}
                    """;
            Files.writeString(file, json);
            var privatePage = GmailLeadPreview.read(source, GmailLeadPreview.Filters.parse("--profiles-file", file.toString()));
            assertThat(privatePage.configurationSource()).isEqualTo("FILE");
            assertThat(privatePage.configurationRevision()).isNull();
            assertThat(privatePage.enabledProfiles()).containsExactly(SearchProfile.Key.DATA_ANALYST);
            assertThat(privatePage.groups().get(OTHER)).hasSize(4).extracting(GmailLeadPreview.Entry::reason)
                    .containsOnly(LeadProfilePreview.Reason.DIFFERENT_ROLE);
            Files.writeString(file, json.replace("true", "false"));
            var disabled = GmailLeadPreview.read(source, GmailLeadPreview.Filters.parse("--profiles-file", file.toString()));
            assertThat(disabled.groups().get(NEEDS_INFORMATION)).hasSize(4);
            var broad = GmailLeadPreview.read(source, GmailLeadPreview.Filters.parse());
            assertThat(broad.groups().get(OTHER)).extracting(GmailLeadPreview.Entry::reason)
                    .containsExactly(LeadProfilePreview.Reason.TITLE_EXCLUDED);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM email_alert_lead WHERE state = 'UNVERIFIED_INCOMPLETE'",
                    Integer.class)).isEqualTo(4);
            assertThat(store.active()).isEqualTo(activation);

            String polish = "ąćęłńóśźż ĄĆĘŁŃÓŚŹŻ Łódź, łódzkie";
            jdbc.update("UPDATE email_alert_lead SET location=? WHERE provider_namespace='linkedin'", polish);
            var preview = GmailLeadPreview.read(source, GmailLeadPreview.Filters.parse("--source", "linkedin"));
            var mapper = new ObjectMapper();
            var outputFile = directory.resolve("preview.json");
            Files.writeString(outputFile, mapper.writerWithDefaultPrettyPrinter().writeValueAsString(preview),
                    StandardCharsets.UTF_8);
            var outputJson = mapper.readTree(Files.readString(outputFile, StandardCharsets.UTF_8));
            assertThat(outputJson.findValue("location").textValue()).isEqualTo(polish);
            assertThat(outputJson.findValue("contentBlock").textValue()).isEqualTo("LINKEDIN_AUTOMATION_RESTRICTED");
        } finally {
            admin.execute("DROP DATABASE " + database);
        }
    }

    private static DriverManagerDataSource source(String database) {
        int port = Integer.parseInt(System.getenv().getOrDefault("GMAIL_PREVIEW_TEST_PORT", "55439"));
        return new DriverManagerDataSource("jdbc:postgresql://127.0.0.1:" + port + "/" + database, "postgres", "fixture");
    }
}
