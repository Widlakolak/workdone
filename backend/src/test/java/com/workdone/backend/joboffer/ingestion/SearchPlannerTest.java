package com.workdone.backend.joboffer.ingestion;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.util.ProviderRunMetrics;
import com.workdone.backend.configuration.LegacySettings;
import com.workdone.backend.configuration.Preferences;
import com.workdone.backend.configuration.SearchProfile;
import com.workdone.backend.configuration.SettingsSnapshot;
import com.workdone.backend.joboffer.analysis.ScoreThresholds;
import com.workdone.backend.joboffer.analysis.TechStackExtractor;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static com.workdone.backend.common.util.ProviderRunMetrics.Counter.*;
import static com.workdone.backend.configuration.SearchProfile.Key.*;
import static org.assertj.core.api.Assertions.assertThat;

class SearchPlannerTest {
    @Test
    void groupsEquivalentOutgoingRequestsAndRetainsAllCriteria() {
        var criteria = List.of(context("DATA   Analyst", "Warsaw"), context("support engineer", "London"),
                context("data analyst", "Warsaw"));
        var remoteFeed = new FixtureProvider("feed", true);
        var regional = new FixtureProvider("regional", false);
        var metrics = new ProviderRunMetrics();

        var plan = SearchPlanner.plan(List.of(regional, remoteFeed), criteria, metrics);
        assertThat(plan).hasSize(3);
        assertThat(plan.getFirst().criteria()).containsExactlyElementsOf(criteria);
        assertThat(plan.get(1).query().getQueryString()).isEqualTo("data analyst");
        assertThat(plan.get(2).query().getQueryString()).isEqualTo("support engineer");
        assertThat(metrics.snapshot().get("feed").total().counts())
                .containsEntry(PLANNED_REQUESTS, 1L).containsEntry(DEDUPLICATED_REQUESTS, 2L);
        assertThat(metrics.snapshot().get("regional").total().counts())
                .containsEntry(PLANNED_REQUESTS, 2L).containsEntry(DEDUPLICATED_REQUESTS, 1L);
    }

    @Test
    void emptySelectionPlansNothingAndPerProviderBudgetIsBounded() {
        var criteria = IntStream.range(0, 7).mapToObj(index -> context("data analyst", "City " + index)).toList();
        var provider = new FixtureProvider("regional", false);
        var metrics = new ProviderRunMetrics();
        assertThat(SearchPlanner.plan(List.of(provider), List.of(), metrics)).isEmpty();
        assertThat(SearchPlanner.plan(List.of(provider), criteria, metrics)).hasSize(4);
        assertThat(metrics.snapshot().get("regional").total().counts()).containsEntry(REQUESTS_OMITTED, 3L);
    }

    @Test
    void derivesQueriesOnlyFromExplicitEnabledProfilesWithKeywords() {
        var settings = new SettingsSnapshot(1,
                new LegacySettings(ScoreThresholds.DEFAULTS, List.of("legacy Java"), List.of(), true, false, "mid"),
                Preferences.EMPTY, null);
        var markets = List.of(new SearchPlanner.Market("Warsaw", true), new SearchPlanner.Market("London", false));
        var selected = List.of(profile(JAVA_BACKEND, false, List.of("java")), profile(DATA_ANALYST, true, List.of("Data Analyst")),
                profile(TECHNICAL_SUPPORT, true, List.of()));
        var criteria = SearchPlanner.structured(settings, selected, markets);
        assertThat(criteria).extracting(SearchContext::getQueryString).containsExactly("data analyst", "data analyst");
        assertThat(criteria).extracting(SearchContext::location).containsExactly("Warsaw", "London");
        assertThat(SearchPlanner.structured(settings, List.of(), markets)).isEmpty();
        assertThat(new TechStackExtractor().extract("JavaScript, MySQL and React")).containsExactly("mysql", "react");
    }

    @Test
    void legacyRetainsItsExplicitJavaPolandFallback() {
        var config = org.mockito.Mockito.mock(com.workdone.backend.joboffer.analysis.DynamicConfigService.class);
        var groups = org.mockito.Mockito.mock(com.workdone.backend.joboffer.analysis.MustHaveGroupConfig.class);
        assertThat(new JobSearchParametersProvider(config, groups).getContexts())
                .containsExactly(new SearchContext(List.of("java"), "Poland", true, 100, null));
    }

    private static SearchProfile.Revision profile(SearchProfile.Key key, boolean enabled, List<String> keywords) {
        return new SearchProfile.Revision(key, UUID.randomUUID(), Instant.EPOCH, 1, Instant.EPOCH,
                new SearchProfile.Settings(1, "Fixture", enabled, Preferences.Priority.MAIN, List.of(key),
                        new Preferences.Criteria(keywords, null, null, null), Preferences.EMPTY));
    }

    private static SearchContext context(String keyword, String location) {
        return new SearchContext(List.of(keyword), location, true, 100, null);
    }

    private record FixtureProvider(String sourceName, boolean global) implements JobProvider {
        @Override public Scope scope() { return global ? Scope.GLOBAL : Scope.CONTEXTUAL; }
        @Override public List<JobOfferRecord> fetchOffers(SearchContext context, ProviderRunMetrics metrics) { return List.of(); }
    }
}
