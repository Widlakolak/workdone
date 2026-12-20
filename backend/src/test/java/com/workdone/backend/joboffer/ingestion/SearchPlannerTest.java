package com.workdone.backend.joboffer.ingestion;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.util.ProviderErrorType;
import com.workdone.backend.common.util.ProviderPollStore;
import com.workdone.backend.common.util.ProviderRunMetrics;
import com.workdone.backend.configuration.LegacySettings;
import com.workdone.backend.configuration.Preferences;
import com.workdone.backend.configuration.SearchProfile;
import com.workdone.backend.configuration.SettingsSnapshot;
import com.workdone.backend.joboffer.analysis.ScoreThresholds;
import com.workdone.backend.joboffer.analysis.TechStackExtractor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessResourceFailureException;

import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;

import static com.workdone.backend.common.util.ProviderRunMetrics.Counter.*;
import static com.workdone.backend.configuration.SearchProfile.Key.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class SearchPlannerTest {
    private static final FixtureProvider REGIONAL = new FixtureProvider("regional", false);

    @ParameterizedTest
    @ValueSource(ints = {1, 3, 4})
    void splitsActualAttemptsAcrossRestartsAndRotatesAllEightProfiles(int budget) {
        var criteria = IntStream.range(0, 8).mapToObj(i -> search(SearchProfile.Key.values()[i], i < 2, "q" + i)).toList();
        var history = new HashMap<String, ProviderPollStore.SearchAttempt>();
        var seen = new HashSet<SearchProfile.Key>();
        int attempts = 0;
        for (int cycle = 0; cycle < 12; cycle++) {
            var metrics = new ProviderRunMetrics();
            var plan = SearchPlanner.plan(List.of(REGIONAL), criteria, metrics, restarted(history));
            assertThat(plan).hasSize(4);
            assertThat(plan.stream().filter(r -> r.query().priority() == Preferences.Priority.MAIN)).hasSize(2);
            for (var request : plan.subList(0, budget)) {
                assertThat(request.query().priority()).isEqualTo(attempts++ % 2 == 0
                        ? Preferences.Priority.MAIN : Preferences.Priority.MEDIUM);
                seen.add(request.query().profile());
                request.attempted(request.criteria(), "", metrics.row("regional", null));
            }
        }
        assertThat(seen).hasSize(8);
    }

    @Test
    void balancesBeforeProviderCapAndKeepsMarketsFromLaterProfiles() {
        var settings = new SettingsSnapshot(1,
                new LegacySettings(ScoreThresholds.DEFAULTS, List.of(), List.of(), true, false, "mid"),
                Preferences.EMPTY, null);
        var markets = IntStream.range(0, 64).mapToObj(i -> new SearchPlanner.Market("City " + i, true)).toList();
        var criteria = SearchPlanner.structured(settings, List.of(profile(JAVA_BACKEND, true, List.of("java")),
                profile(QA_TESTING, true, List.of("qa"), Preferences.Priority.MEDIUM)), markets);
        var metrics = new ProviderRunMetrics();
        var plan = SearchPlanner.plan(List.of(REGIONAL), criteria, metrics);
        assertThat(plan).extracting(r -> r.query().profile()).containsExactly(JAVA_BACKEND, QA_TESTING, JAVA_BACKEND, QA_TESTING);
        assertThat(metrics.snapshot().get("regional").total().counts()).containsEntry(REQUESTS_OMITTED, 60L);
    }

    @Test
    void chargesSharedKeyOnceAndTransfersUnusedSlots() {
        var history = new HashMap<String, ProviderPollStore.SearchAttempt>();
        var metrics = new ProviderRunMetrics();
        var criteria = List.of(search(JAVA_BACKEND, true, "shared"), search(QA_TESTING, false, "shared"),
                search(DATA_ANALYST, false, "data"), search(TECHNICAL_SUPPORT, false, "support"),
                search(FULL_STACK, false, "web"));
        var plan = SearchPlanner.plan(List.of(REGIONAL), criteria, metrics, restarted(history));
        assertThat(plan).hasSize(4);
        var shared = plan.getFirst();
        assertThat(shared.criteria()).containsExactly(criteria.get(0), criteria.get(1));
        shared.attempted(shared.criteria(), "", metrics.row("regional", null));
        var total = metrics.snapshot().get("regional").total();
        assertThat(total.counts()).containsEntry(ATTEMPTED_SEARCHES, 1L).containsEntry(DEDUPLICATED_REQUESTS, 1L);
        assertThat(total.counts()).containsEntry(PLANNED_SEARCHES_MAIN, 1L).containsEntry(PLANNED_SEARCHES_OTHER, 3L)
                .containsEntry(ATTEMPTED_SEARCHES_MAIN, 1L).containsEntry(ATTEMPTED_SEARCHES_OTHER, 0L);
        assertThat(total.attemptedProfiles()).containsOnly(Map.entry(JAVA_BACKEND, 1L), Map.entry(QA_TESTING, 1L));
        var next = SearchPlanner.plan(List.of(REGIONAL), criteria, new ProviderRunMetrics(), restarted(history));
        assertThat(next.getFirst().query().priority()).isEqualTo(Preferences.Priority.MEDIUM);
        assertThat(SearchPlanner.plan(List.of(REGIONAL), criteria.subList(1, 5), new ProviderRunMetrics())).hasSize(4);
    }

    @Test
    void reservesSharedKeyForPoolWithOnlyTwoChoices() {
        var criteria = List.of(search(JAVA_BACKEND, true, "shared"), search(FULL_STACK, true, "web"),
                search(INTEGRATION_AUTOMATION, true, "integration"), search(QA_TESTING, false, "shared"),
                search(DATA_ANALYST, false, "data"));
        var metrics = new ProviderRunMetrics();
        var plan = SearchPlanner.plan(List.of(REGIONAL), criteria, metrics);
        assertThat(plan).extracting(r -> r.criteria().getFirst().profile())
                .containsExactly(FULL_STACK, QA_TESTING, INTEGRATION_AUTOMATION, DATA_ANALYST);
        assertThat(plan.get(1).criteria()).containsExactly(criteria.get(3), criteria.getFirst());
        plan.get(1).attempted(plan.get(1).criteria(), "", metrics.row("regional", null));
        assertThat(metrics.snapshot().get("regional").total().counts())
                .containsEntry(PLANNED_SEARCHES_MAIN, 2L).containsEntry(PLANNED_SEARCHES_OTHER, 2L)
                .containsEntry(ATTEMPTED_SEARCHES_MAIN, 0L).containsEntry(ATTEMPTED_SEARCHES_OTHER, 1L);
    }

    @Test
    void historyFailuresKeepThePlanAndReportErrorsWithoutCountingSkippedRequests() {
        var criteria = List.of(search(JAVA_BACKEND, true, "java"), search(QA_TESTING, false, "qa"));
        var metrics = new ProviderRunMetrics();
        var store = mock(ProviderPollStore.class);
        var failure = new DataAccessResourceFailureException("fixture");
        when(store.searchAttempts("regional")).thenThrow(failure).thenReturn(Map.of());
        doThrow(failure).when(store).recordSearchAttempts(eq("regional"), anyMap());
        var fallback = SearchPlanner.plan(List.of(REGIONAL), criteria, metrics, store);
        assertThat(fallback).extracting(SearchPlanner.Request::query).containsExactlyElementsOf(criteria);
        var plan = SearchPlanner.plan(List.of(REGIONAL), criteria, metrics, store);
        REGIONAL.fetchPlanned(plan.getFirst(), metrics);
        verify(store, never()).recordSearchAttempts(anyString(), anyMap());
        plan.getFirst().attempted(plan.getFirst().criteria(), "", metrics.row("regional", null));
        var total = metrics.snapshot().get("regional").total();
        assertThat(total.errors()).containsEntry(ProviderErrorType.OTHER, 2L);
        assertThat(total.counts()).containsEntry(ATTEMPTED_SEARCHES, 1L);
    }

    private static ProviderPollStore restarted(Map<String, ProviderPollStore.SearchAttempt> history) {
        var store = mock(ProviderPollStore.class);
        when(store.searchAttempts("regional")).thenReturn(Map.copyOf(history));
        doAnswer(call -> {
            Map<String, String> attempts = call.getArgument(1);
            var time = history.values().stream().map(ProviderPollStore.SearchAttempt::attemptedAt)
                    .max(Instant::compareTo).orElse(Instant.EPOCH).plusSeconds(1);
            attempts.forEach((key, signature) -> history.put(key, new ProviderPollStore.SearchAttempt(signature, time)));
            return null;
        }).when(store).recordSearchAttempts(eq("regional"), anyMap());
        return store;
    }

    private static SearchContext search(SearchProfile.Key key, boolean main, String keyword) {
        return new SearchContext(List.of(keyword), "PL", true, 100, null, SearchContext.Target.EMPLOYMENT,
                key, main ? Preferences.Priority.MAIN : Preferences.Priority.MEDIUM, 0);
    }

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
        return profile(key, enabled, keywords, Preferences.Priority.MAIN);
    }

    private static SearchProfile.Revision profile(SearchProfile.Key key, boolean enabled, List<String> keywords,
                                                  Preferences.Priority priority) {
        return new SearchProfile.Revision(key, UUID.randomUUID(), Instant.EPOCH, 1, Instant.EPOCH,
                new SearchProfile.Settings(1, "Fixture", enabled, priority, List.of(key),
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
