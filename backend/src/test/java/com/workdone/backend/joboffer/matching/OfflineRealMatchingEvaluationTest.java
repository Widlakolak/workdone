package com.workdone.backend.joboffer.matching;

import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.model.Opportunity;
import com.workdone.backend.common.model.SourceMetadata;
import com.workdone.backend.configuration.ConfigurationStore;
import com.workdone.backend.configuration.LegacySettings;
import com.workdone.backend.configuration.Preferences;
import com.workdone.backend.configuration.SearchProfile;
import com.workdone.backend.configuration.SettingsSnapshot;
import com.workdone.backend.joboffer.analysis.ScoreThresholds;
import com.workdone.backend.profile.domain.CandidateFact;
import com.workdone.backend.profile.domain.CandidateReview;
import com.workdone.backend.profile.storage.CandidateStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

import static com.workdone.backend.joboffer.matching.OfflineMatchingCorpus.*;
import static com.workdone.backend.joboffer.matching.OfflineMatchingEvaluation.Fraction;
import static com.workdone.backend.joboffer.matching.OfflineMatchingScenario.AT;
import static com.workdone.backend.joboffer.matching.OfflineRealInputs.*;
import static com.workdone.backend.joboffer.matching.OfflineRealMatchingEvaluation.*;
import static org.assertj.core.api.Assertions.*;

class OfflineRealMatchingEvaluationTest {
    private static final String PRIVATE_FACT = "Private Test Organization";
    private static final String PRIVATE_BODY = "Private assessment test text";
    private static final Labels POSITIVE = new Labels(EligibilityLabel.ELIGIBLE, Usefulness.RELEVANT, Reason.CORE_MATCH);

    @TempDir Path temp;

    @Test
    void loadsExistingDomainTypesFromAnExternalApprovedContext() throws Exception {
        var checkout = Files.createDirectory(temp.resolve("repo"));
        var file = temp.resolve("context.json");
        var approved = contextFile(true, CandidateReview.Decision.ACCEPTED);
        var mapper = JSON.rebuild().addModule(new JavaTimeModule()).disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS).build();
        mapper.writeValue(file.toFile(), approved);
        var context = context(file, checkout).assessmentContext();
        assertThat(context.configurationRevision()).isEqualTo(8);
        assertThat(context.candidate().version()).isEqualTo(7);
        assertThat(context.evaluatedAt()).isEqualTo(AT);
        assertThat(context.configurationActivation()).isNull();
        assertThat(context.profiles()).hasSize(5);
        var inside = Files.copy(file, checkout.resolve("context.json"));
        assertThatIllegalArgumentException().isThrownBy(() -> context(inside, checkout));
        assertThatIllegalArgumentException().isThrownBy(() -> externalOutput(checkout.resolve("report.json"), checkout));
        mapper.writeValue(file.toFile(), contextFile(false, CandidateReview.Decision.ACCEPTED));
        assertThatIllegalArgumentException().isThrownBy(() -> context(file, checkout).assessmentContext());
        mapper.writeValue(file.toFile(), contextFile(true, CandidateReview.Decision.PROPOSED));
        assertThatIllegalArgumentException().isThrownBy(() -> context(file, checkout).assessmentContext());

        var inconsistent = new ContextFile(approved.schema(), true, approved.evaluatedAt(), Selection.ACTIVE_STRUCTURED,
                approved.activeConfiguration(), approved.configuration(), approved.profiles(), approved.candidate(), null);
        assertThatIllegalArgumentException().isThrownBy(inconsistent::assessmentContext);
        var correct = new ContextFile(approved.schema(), true, approved.evaluatedAt(), Selection.ACTIVE_STRUCTURED,
                new ActiveConfiguration(8, 4L, SettingsSnapshot.MatchingMode.STRUCTURED_V1),
                approved.configuration(), approved.profiles(), approved.candidate(), null);
        assertThat(correct.assessmentContext().configurationActivation()).isEqualTo(4L);
    }

    @Test
    void acceptsFrozenInputSchemasAndWritesTheExistingCalibrationReportShape() throws Exception {
        var checkout = Files.createDirectory(temp.resolve("repo"));
        var contextFile = temp.resolve("context.json");
        var observationsFile = temp.resolve("observations-approved.json");
        var mapper = JSON.rebuild().addModule(new JavaTimeModule()).disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS).build();
        mapper.writeValue(contextFile.toFile(), contextFile(true, CandidateReview.Decision.ACCEPTED));
        var entry = new Observation("obs-0001", Language.EN, Stratum.JAVA_BACKEND_FULL_STACK, Completeness.COMPLETE,
                POSITIVE, Acquisition.INDEPENDENT, null, null,
                offer("Software Developer – Spring Boot", "PL", null));
        mapper.writeValue(observationsFile.toFile(), approved(entry));
        var input = context(contextFile, checkout);
        var assessment = input.assessmentContext();
        var report = evaluate(input, assessment, observations(observationsFile, checkout, AT), Subset.CALIBRATION);
        var json = JSON.readTree(JSON.writeValueAsBytes(report));

        assertThat(json.path("presentation").path("budgets")).hasSize(4);
        assertThat(JSON.writeValueAsBytes(evaluate(input, assessment, observations(observationsFile, checkout, AT), Subset.CALIBRATION)))
                .isEqualTo(JSON.writeValueAsBytes(report));
        assertThat(json.path("schema").asText()).isEqualTo("real-opportunity-evaluation-v1");
        assertThat(json.path("algorithm").asText()).isEqualTo("structured-v10");
        assertThat(json.path("vocabulary").asText()).isEqualTo("pl-en-v8");
        assertThat(json.path("subset").asText()).isEqualTo("CALIBRATION");
        assertThat(json.path("samples").asInt()).isEqualTo(1);
        assertThat(json.path("rows").get(0).path("primaryProfile").asText()).isEqualTo("JAVA_BACKEND");
        assertThat(json.path("rows").get(0).path("recognizedRoles").get(0).asText()).isEqualTo("BACKEND_DEVELOPER");
        assertThat(json.path("rows").get(0).path("textLimits").isArray()).isTrue();
        assertThat(json.path("rows").get(0).path("textLimits").isEmpty()).isTrue();
        assertThat(json.toString()).doesNotContain(PRIVATE_FACT, PRIVATE_BODY);
    }

    @Test
    void requiresAnonymizationAndValidManualLabelsAndRejectsDuplicateInputs() throws Exception {
        var entry = observation(1, "Backend Developer", Acquisition.STORED, null, null, POSITIVE);
        assertThatIllegalArgumentException().isThrownBy(() -> validate(new Observations(
                "real-matching-observations-v1", false, true, List.of(entry)), AT));
        assertThatIllegalArgumentException().isThrownBy(() -> validate(new Observations(
                "real-matching-observations-v1", true, false, List.of(entry)), AT));
        assertThatIllegalArgumentException().isThrownBy(() -> validate(approved(entry, entry), AT));
        assertThatIllegalArgumentException().isThrownBy(() -> validate(approved(entry,
                observation(2, " backend developer ", Acquisition.STORED, null, null, POSITIVE)), AT));
        assertThatIllegalArgumentException().isThrownBy(() -> validate(approved(
                observation(1, "Backend Developer", Acquisition.INDEPENDENT, List.of("qry-0001"), null, POSITIVE)), AT));
        assertThatIllegalArgumentException().isThrownBy(() -> validate(approved(
                observation(1, "Backend Developer", Acquisition.STORED, List.of(), null, POSITIVE)), AT));

        var invalid = temp.resolve("observation.json");
        Files.writeString(invalid, """
                {"schema":"real-matching-observations-v1","approvedAnonymized":true,"approvedLabels":true,
                "entries":[{"labels":{"eligibility":"ELIGIBLE","usefulness":"UNKNOWN","reason":"OTHER"}}]}
                """);
        assertThatThrownBy(() -> observations(invalid, Files.createDirectory(temp.resolve("git")), AT))
                .isInstanceOf(com.fasterxml.jackson.core.JsonProcessingException.class);
    }

    @Test
    void assessesAllEntriesAndSeparatesHistoricalEvidenceFromRanking() throws Exception {
        var input = contextFile(true, CandidateReview.Decision.ACCEPTED);
        var unknown = observation(1, "Backend Developer", Acquisition.STORED, null, null, POSITIVE);
        var known = observation(2, "Java Backend Developer", Acquisition.STORED, List.of("qry-0001"), null,
                new Labels(EligibilityLabel.INELIGIBLE, Usefulness.RELEVANT, Reason.GEO_OUTSIDE));
        var independent = observation(3, "Integration Specialist", Acquisition.INDEPENDENT, null, null, POSITIVE);
        var irrelevant = observation(4, "Florist", Acquisition.INDEPENDENT, null, null,
                new Labels(EligibilityLabel.REVIEW, Usefulness.IRRELEVANT, Reason.ROLE_MISMATCH));
        var outside = new Observation("obs-0005", Language.EN, Stratum.JAVA_BACKEND_FULL_STACK, Completeness.COMPLETE,
                POSITIVE, Acquisition.STORED, null, null,
                offer("Backend Software Developer", "US", JobOfferRecord.Provenance.PROVIDER));
        var entries = validate(approved(independent, unknown, known, irrelevant, outside), AT);
        var result = evaluate(input, input.assessmentContext(), entries, Subset.ALL);
        assertThat(result.samples()).isEqualTo(5);
        assertThat(result.rows()).extracting(Row::retrievalEvidence).containsExactly(
                RetrievalEvidence.PROVIDER_OBSERVED_UNKNOWN_QUERY, RetrievalEvidence.PROVIDER_OBSERVED_KNOWN_QUERY,
                RetrievalEvidence.INDEPENDENT, RetrievalEvidence.INDEPENDENT, RetrievalEvidence.PROVIDER_OBSERVED_UNKNOWN_QUERY);
        assertThat(result.retrieval().providerRecall()).isEqualTo("UNMEASURED");
        assertThat(result.retrieval().evidenceShare().get(RetrievalEvidence.INDEPENDENT)).isEqualTo(Fraction.of(2, 5));
        assertThat(result.rows().get(2).applicableProfiles()).isNotEmpty();
        assertThat(result.assessmentMetrics().applicableProfileCoverage()).isEqualTo(Fraction.of(4, 5));
        assertThat(result.assessmentMetrics().incorrectHardExclusions()).isEqualTo(Fraction.of(1, 3));
        assertThat(result.assessmentMetrics().incorrectHardInclusions()).isEqualTo(Fraction.of(1, 1));
        assertThat(result.missedRelevant().getLast().missedIds()).contains("obs-0005");
        assertThat(result.manualReview()).isEqualTo(Fraction.of(1, 5));
        assertThat(result.categoryComparisons()).extracting(CategoryBudget::k).containsExactly(5, 10, null);
        for (var budget : result.categoryComparisons()) {
            assertThat(budget.comparison().global().presentation().ids())
                    .hasSameSizeAs(budget.comparison().categoryAware().presentation().ids());
        }
        var json = JSON.writeValueAsString(result);
        assertThat(json).doesNotContain(PRIVATE_FACT, PRIVATE_BODY, "Backend Software Developer", "qnap-secret")
                .contains("mandatoryRequirements", "profileRevisions", "obs-0003");
        assertThat(JSON.writeValueAsString(evaluate(input, input.assessmentContext(), entries.reversed(), Subset.ALL))).isEqualTo(json);
        assertThat(evaluate(input, input.assessmentContext(), List.of(irrelevant), Subset.ALL)
                .ranking().getLast().presentation().recall().value()).isNull();
    }

    @Test
    void splitsByStratumDeterministicallyAndKeepsNearDuplicatesTogether() {
        var observations = validate(approved(
                observation(1, "Backend Developer", Acquisition.INDEPENDENT, null, "group-0001", POSITIVE),
                observation(2, "Java Backend Engineer", Acquisition.INDEPENDENT, null, null, POSITIVE),
                observation(3, "Integration Specialist", Acquisition.INDEPENDENT, null, "group-0001", POSITIVE),
                observation(4, "Automation Engineer", Acquisition.INDEPENDENT, null, null, POSITIVE),
                observation(5, "Implementation Specialist", Acquisition.INDEPENDENT, null, null, POSITIVE)), AT);
        var assignment = split(observations);
        assertThat(assignment).isEqualTo(split(observations.reversed()));
        assertThat(assignment.get("obs-0001")).isEqualTo(assignment.get("obs-0003"));
        assertThat(assignment.get("obs-0001")).isNotEqualTo(assignment.get("obs-0002"));
        assertThat(assignment.get("obs-0004")).isNotEqualTo(assignment.get("obs-0005"));
        var context = contextFile(true, CandidateReview.Decision.ACCEPTED);
        var training = evaluate(context, context.assessmentContext(), observations, Subset.CALIBRATION);
        var holdout = evaluate(context, context.assessmentContext(), observations, Subset.HOLDOUT);
        assertThat(training.rows()).noneMatch(row -> assignment.get(row.id()) == Subset.HOLDOUT);
        assertThat(holdout.rows()).allMatch(row -> assignment.get(row.id()) == Subset.HOLDOUT);
        assertThat(training.samples() + holdout.samples()).isEqualTo(observations.size());
    }

    private static ContextFile contextFile(boolean approved, CandidateReview.Decision decision) {
        var synthetic = OfflineMatchingScenario.STRUCTURED;
        var profiles = Arrays.stream(SearchProfile.Key.values()).map(key -> synthetic.profiles().stream()
                .filter(p -> p.revision().key() == key).findFirst().map(p -> new SearchProfile.Revision(
                        key, p.revision().id(), AT, 2, AT, p.settings()))
                .orElseGet(() -> new SearchProfile.Revision(key, new UUID(0, key.ordinal() + 1), AT, 2, AT,
                        new SearchProfile.Settings(1, key.name(), false, Preferences.Priority.LOW, List.of(key), null, null)))).toList();
        var global = new SettingsSnapshot(1, new LegacySettings(ScoreThresholds.DEFAULTS, List.of(), List.of(),
                false, false, "junior"), Preferences.EMPTY, null, SettingsSnapshot.MatchingMode.STRUCTURED_V1);
        var revision = new ConfigurationStore.Revision(8, AT, new ConfigurationStore.Draft(global,
                profiles.stream().collect(Collectors.toMap(SearchProfile.Revision::key, SearchProfile.Revision::revision))));
        var fact = new CandidateFact.Employment(PRIVATE_FACT, "Backend Developer", CandidateFact.Collaboration.EMPLOYMENT,
                new CandidateFact.DateValue("2021-01-01", CandidateFact.Precision.DAY), null, true,
                List.of("API testing"), List.of("Java"));
        var entry = new CandidateReview.Entry(fact,
                List.of(new CandidateReview.Evidence(CandidateReview.Origin.DOCUMENT, new UUID(0, 100))), decision);
        var candidate = new CandidateStore.Version(7, 1, 1, AT, List.of(entry));
        return new ContextFile("real-matching-context-v1", approved, AT, Selection.SAVED_STRUCTURED,
                new ActiveConfiguration(6, 3, SettingsSnapshot.MatchingMode.LEGACY), revision, profiles, candidate, 2L);
    }

    private static Observations approved(Observation... entries) {
        return new Observations("real-matching-observations-v1", true, true, List.of(entries));
    }

    private static Observation observation(int id, String title, Acquisition acquisition, List<String> queries,
                                           String group, Labels labels) {
        var stratum = title.toLowerCase(java.util.Locale.ROOT).contains("backend")
                ? Stratum.JAVA_BACKEND_FULL_STACK : Stratum.AI_AUTOMATION_INTEGRATION;
        return new Observation("obs-%04d".formatted(id), Language.EN, stratum, Completeness.COMPLETE, labels,
                acquisition, queries, group, offer(title, "PL", acquisition == Acquisition.STORED
                        ? JobOfferRecord.Provenance.PROVIDER : null));
    }

    private static Offer offer(String title, String scope, JobOfferRecord.Provenance provenance) {
        var meta = new SourceMetadata(scope, null, "REMOTE", List.of("EMPLOYMENT"), "MID", null, null,
                null, null, new Opportunity(Opportunity.Type.EMPLOYMENT, Opportunity.Origin.OWNER_DECLARED, null));
        var body = title.equals("Florist") ? PRIVATE_BODY : PRIVATE_BODY + "\nRequirements: Java";
        return new Offer(title, body, "Poland", "12 000 PLN gross per month",
                null, List.of("Java"), AT, null, AT, provenance, meta);
    }
}
