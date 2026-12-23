package com.workdone.backend.joboffer.matching;

import com.workdone.backend.configuration.Preferences;
import com.workdone.backend.configuration.SearchProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static com.workdone.backend.configuration.SearchProfile.Key.*;
import static com.workdone.backend.joboffer.matching.LeadProfilePreview.Group.*;
import static com.workdone.backend.joboffer.matching.LeadProfilePreview.Reason.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class GmailLeadPreviewTest {
    @ParameterizedTest
    @CsvSource({
            "Java Developer (m/w/d), JAVA_BACKEND",
            "Java Software Engineer, JAVA_BACKEND",
            "Java Software Developer, JAVA_BACKEND",
            "Java + SpringBoot Developer, JAVA_BACKEND",
            "Java Full Stack Developer, FULL_STACK",
            "Java Fullstack Developer with React, FULL_STACK",
            "Backend Developer (Next.js + AI-driven), ''",
            "AI Automation Specialist, INTEGRATION_AUTOMATION",
            "Freelance Java Developer, JAVA_BACKEND FREELANCE_DEVELOPER",
            "JavaScript Developer, ''",
            "B2B Contract Software Engineer, ''",
            "Project-based Software Developer, FREELANCE_DEVELOPER",
            "Java Developer (no freelance), JAVA_BACKEND"
    })
    void selectsProfilesFromGmailTitle(String title, String expected) {
        var profiles = Map.of(
                JAVA_BACKEND, new SearchProfile.Settings(1, "Java", true, Preferences.Priority.MAIN,
                        List.of(JAVA_BACKEND), null, null),
                FULL_STACK, profile(FULL_STACK, true, null),
                INTEGRATION_AUTOMATION, profile(INTEGRATION_AUTOMATION, true, null),
                FREELANCE_DEVELOPER, profile(FREELANCE_DEVELOPER, true, null));

        assertThat(LeadProfilePreview.interested(title, profiles)).extracting(Enum::name)
                .isEqualTo(expected.isEmpty() ? List.of() : List.of(expected.split(" ")));
    }

    @Test
    void contentBlockDependsOnlyOnTheSourceAndFailsClosed() {
        var reasons = Map.of("indeed", "INDEED_ACCESS_UNCONFIRMED",
                "linkedin", "LINKEDIN_AUTOMATION_RESTRICTED",
                "nofluffjobs", "NOFLUFFJOBS_SYSTEMATIC_EXTRACTION_RESTRICTED",
                "justjoinit", "JUSTJOINIT_PERMISSION_UNCONFIRMED",
                "indeed.example", "UNSUPPORTED_SOURCE");
        reasons.forEach((source, expected) -> {
            var lead = new GmailLeadPreview.Lead(source, "123", "http://127.0.0.1/", "Title", null, null,
                    "UNVERIFIED_INCOMPLETE");
            assertThat(lead.contentBlock().name()).isEqualTo(expected);
        });
    }

    @Test
    void rejectsInvalidPrivateFilesWithoutFallingBack(@TempDir Path directory) throws IOException {
        var path = directory.resolve("profiles.json");
        for (var invalid : List.of(directory, path, Path.of("../AGENTS.md"))) {
            assertThatIllegalArgumentException().isThrownBy(() ->
                    GmailLeadPreview.Filters.parse("--profiles-file", invalid.toString()));
        }
        String entry = """
                "JAVA_BACKEND":{"schemaVersion":1,"displayName":"Java","priority":"HIGH",
                "enabled":true,"roles":["JAVA_BACKEND"],"preferences":{"location":{"maxOfficeDays":2}}}
                """;
        for (var invalid : List.of("", entry + "," + entry, entry.replace("HIGH", "INVALID"),
                entry.replaceFirst("JAVA_BACKEND", "UNKNOWN"), entry.replace("JAVA_BACKEND", "OTHER_INCOME"),
                entry.replace(":2", ":6"), entry.replace("true", "\"true\""), "\"JAVA_BACKEND\":null",
                entry.replace("preferences", "typo"), entry + ",")) {
            Files.writeString(path, "{\"profiles\":{" + invalid + "}}");
            assertThatIllegalArgumentException().isThrownBy(() ->
                    GmailLeadPreview.Filters.parse("--profiles-file", path.toString()));
        }
        Files.writeString(path, "{\"profiles\":{" + entry + "}}");
        var profiles = GmailLeadPreview.Filters.parse("--profiles-file", path.toString()).fileProfiles();
        assertThat(profiles.get(JAVA_BACKEND).preferences().location().maxOfficeDays()).isEqualTo(2);
        assertThat(LeadProfilePreview.reviewGmail("Java Backend Developer", profiles).group()).isEqualTo(PRELIMINARY_INTEREST);
    }

    @Test
    void showsRolesWithoutInventingCriteriaWhenProfilesAreAbsentOrDisabled() {
        var noProfiles = LeadProfilePreview.reviewGmail("Java Backend Developer", Map.of());
        var disabled = LeadProfilePreview.reviewGmail("Java Backend Developer", Map.of(JAVA_BACKEND,
                profile(JAVA_BACKEND, false, null)));

        assertThat(disabled).isEqualTo(noProfiles);
        assertThat(noProfiles.group()).isEqualTo(NEEDS_INFORMATION);
        assertThat(noProfiles.reason()).isEqualTo(NO_ENABLED_PROFILE);
        assertThat(noProfiles.roles()).containsExactly(MatchingVocabulary.Role.BACKEND_DEVELOPER);
        assertThat(noProfiles.profiles()).isEmpty();
    }

    @Test
    void distinguishesPositiveTitleEvidenceDifferentRolesAndTitlesThatNeedContext() {
        var profiles = Map.of(JAVA_BACKEND, profile(JAVA_BACKEND, true, null));
        var positive = LeadProfilePreview.reviewGmail("Java Backend Developer", profiles);
        assertThat(positive.group()).isEqualTo(PRELIMINARY_INTEREST);
        assertThat(positive.profiles()).containsExactly(JAVA_BACKEND);
        assertThat(LeadProfilePreview.reviewGmail("Data Analyst", profiles).group()).isEqualTo(OTHER);
        assertThat(LeadProfilePreview.reviewGmail("Software Developer", profiles).group()).isEqualTo(NEEDS_INFORMATION);
        assertThat(LeadProfilePreview.reviewGmail("Test Engineer", profiles).group()).isEqualTo(NEEDS_INFORMATION);
        assertThat(LeadProfilePreview.reviewGmail("Node.js Backend Developer", profiles).group()).isEqualTo(OTHER);
    }

    @Test
    void usesExplicitTitleCriteriaAndKeepsMissingRequiredEvidenceOpen() {
        var profile = profile(OTHER_INCOME, true, new Preferences.Criteria(null,
                List.of("tłumaczenie", "techniczne"), null, List.of("bezpłatne")));
        var profiles = Map.of(OTHER_INCOME, profile);

        assertThat(LeadProfilePreview.reviewGmail("Tłumaczenie techniczne", profiles).group()).isEqualTo(PRELIMINARY_INTEREST);
        assertThat(LeadProfilePreview.reviewGmail("Tłumaczenie", profiles).group()).isEqualTo(NEEDS_INFORMATION);
        var excluded = LeadProfilePreview.reviewGmail("Bezpłatne tłumaczenie techniczne", profiles);
        assertThat(excluded.group()).isEqualTo(OTHER);
        assertThat(excluded.reason()).isEqualTo(TITLE_EXCLUDED);
        assertThat(LeadProfilePreview.reviewGmail("Tłumaczenie bezpłatnego dokumentu", profiles).group())
                .isEqualTo(NEEDS_INFORMATION);
    }

    @Test
    void validatesBoundedOptionsAndAcceptsLiteralFilterText() {
        var defaults = GmailLeadPreview.Filters.parse();
        assertThat(defaults.fileProfiles()).isNull();
        assertThat(defaults.limit()).isEqualTo(25);
        assertThat(defaults.offset()).isZero();
        var filters = GmailLeadPreview.Filters.parse("--title", " Java Developer ", "--company", "Example_%",
                "--limit", "100", "--offset", "25");
        assertThat(filters.title()).isEqualTo("Java Developer");
        assertThat(filters.company()).isEqualTo("Example_%");
        assertThat(filters.limit()).isEqualTo(100);
        assertThat(filters.offset()).isEqualTo(25);

        for (String[] invalid : List.of(new String[]{"--limit", "101"}, new String[]{"--limit", "0"},
                new String[]{"--offset", "-1"}, new String[]{"--title"}, new String[]{"--unknown", "value"},
                new String[]{"--source", "indeed", "--source", "linkedin"})) {
            assertThatIllegalArgumentException().isThrownBy(() -> GmailLeadPreview.Filters.parse(invalid));
        }
    }

    private static SearchProfile.Settings profile(SearchProfile.Key key, boolean enabled, Preferences.Criteria criteria) {
        return new SearchProfile.Settings(1, "Fixture", enabled, Preferences.Priority.MEDIUM, List.of(key), criteria, null);
    }
}
