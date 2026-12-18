package com.workdone.backend.joboffer.matching;

import com.workdone.backend.configuration.ConfigurationStore;
import com.workdone.backend.configuration.InMemoryConfigurationStore;
import com.workdone.backend.configuration.LegacySettings;
import com.workdone.backend.configuration.Preferences;
import com.workdone.backend.configuration.SearchProfile;
import com.workdone.backend.joboffer.analysis.ScoreThresholds;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import static com.workdone.backend.configuration.SearchProfile.Key.JAVA_BACKEND;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class JustJoinLeadPreviewTest {
    @Test
    void readsOnlyTheDeterministicHundredLeadSample() {
        var jdbc = mock(JdbcTemplate.class);
        var store = new InMemoryConfigurationStore();
        store.bootstrap(() -> new LegacySettings(ScoreThresholds.DEFAULTS, List.of(), List.of(), false, false, "mid"));
        var profiles = Map.of(JAVA_BACKEND, profile("Profil Java", true));
        var active = store.active();
        var pinned = store.createProfile(JAVA_BACKEND, new SearchProfile.NewRevision(1, profiles.get(JAVA_BACKEND)));
        var references = new EnumMap<SearchProfile.Key, Integer>(active.revision().configuration().profiles());
        references.put(JAVA_BACKEND, pinned.revision());
        var next = store.create(new ConfigurationStore.Draft(active.revision().configuration().settings(), references));
        store.activate(next.revision(), active.activationVersion());
        var sample = java.util.stream.IntStream.rangeClosed(1, 100)
                .mapToObj(index -> new JustJoinLeadPreview.Lead("jji-" + index,
                        "https://justjoin.it/job-offer/java-" + index, "Java Backend Developer " + index, null, null))
                .toList();
        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<JustJoinLeadPreview.Lead>>any(), eq(100)))
                .thenReturn(sample);

        var message = new JustJoinLeadPreview(jdbc, store).discordMessage();

        verify(jdbc).query(contains("ORDER BY external_id COLLATE \"C\""),
                org.mockito.ArgumentMatchers.<RowMapper<JustJoinLeadPreview.Lead>>any(), eq(100));
        assertThat(message.get("embeds")).asList().hasSize(5);
    }

    @Test
    void usesPinnedEnabledProfilesAndIgnoresUnactivatedRevisions() {
        var store = new InMemoryConfigurationStore();
        var legacy = new LegacySettings(ScoreThresholds.DEFAULTS, List.of(), List.of(), false, false, "mid");
        store.bootstrap(() -> legacy);
        var initial = store.active();

        var enabled = profile("Aktywna Java", true);
        var pinned = store.createProfile(JAVA_BACKEND, new SearchProfile.NewRevision(1, enabled));
        var refs = new EnumMap<SearchProfile.Key, Integer>(initial.revision().configuration().profiles());
        refs.put(JAVA_BACKEND, pinned.revision());
        var configuration = store.create(new ConfigurationStore.Draft(initial.revision().configuration().settings(), refs));
        store.activate(configuration.revision(), initial.activationVersion());
        store.createProfile(JAVA_BACKEND, new SearchProfile.NewRevision(pinned.revision(), profile("Nowsza wyłączona", false)));

        var selected = JustJoinLeadPreview.activeProfiles(store);

        assertThat(selected).containsOnlyKeys(JAVA_BACKEND);
        assertThat(selected.get(JAVA_BACKEND).displayName()).isEqualTo("Aktywna Java");
    }

    @Test
    void showsAtMostFiveTitleMatchesWithCompanyLocationCanonicalLinkAndUnverifiedFreshness() {
        var profiles = Map.of(JAVA_BACKEND, profile("Profil Java", true));
        var sample = java.util.stream.IntStream.rangeClosed(1, 7)
                .mapToObj(index -> new JustJoinLeadPreview.Lead("jji-" + index,
                        "https://justjoin.it/job-offer/java-" + index, "Java Backend Developer " + index,
                        index == 1 ? "Example" : null, index == 1 ? "Warsaw" : null))
                .toList();

        var message = JustJoinLeadPreview.discordMessage(sample, profiles);
        var embeds = (List<Map<String, Object>>) message.get("embeds");

        assertThat(embeds).hasSize(5);
        assertThat(embeds.getFirst()).containsEntry("title", "Java Backend Developer 1")
                .containsEntry("url", "https://justjoin.it/job-offer/java-1");
        assertThat(embeds.getFirst().get("description")).asString()
                .contains("Firma: Example", "Lokalizacja: Warsaw", "tytuł wskazuje profil Profil Java",
                        "bez pełnego opisu, aktualność niezweryfikowana");
        assertThat(embeds).extracting(entry -> entry.get("title"))
                .containsExactly("Java Backend Developer 1", "Java Backend Developer 2", "Java Backend Developer 3",
                        "Java Backend Developer 4", "Java Backend Developer 5");
        assertThat(message.get("allowed_mentions")).isEqualTo(Map.of("parse", List.of()));
    }

    @Test
    void returnsReadableEmptyResultWhenNoTitleMatches() {
        var message = JustJoinLeadPreview.discordMessage(List.of(
                new JustJoinLeadPreview.Lead("sales", "https://justjoin.it/job-offer/sales", "Sales Manager", null, null)),
                Map.of(JAVA_BACKEND, profile("Profil Java", true)));

        assertThat(message.get("content")).asString()
                .contains("W próbce nie znaleziono leadów", "kolejność rosnąca po `external_id`");
        assertThat(message.get("embeds")).isEqualTo(List.of());
    }

    private static SearchProfile.Settings profile(String name, boolean enabled) {
        return new SearchProfile.Settings(1, name, enabled, Preferences.Priority.MEDIUM,
                List.of(JAVA_BACKEND), null, null);
    }
}
