package com.workdone.backend.joboffer.matching;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.model.Opportunity;
import com.workdone.backend.common.model.SourceMetadata;
import com.workdone.backend.configuration.Preferences;
import com.workdone.backend.configuration.SearchProfile;
import com.workdone.backend.joboffer.analysis.MatchingBand;
import com.workdone.backend.joboffer.matching.semantic.Embedding;
import com.workdone.backend.joboffer.matching.semantic.SemanticDiagnostic;
import com.workdone.backend.joboffer.eligibility.Eligibility;
import com.workdone.backend.joboffer.eligibility.ExchangeRates;
import com.workdone.backend.joboffer.eligibility.RequirementEvidence;
import com.workdone.backend.profile.domain.CandidateFact;
import com.workdone.backend.profile.domain.CandidateReview;
import com.workdone.backend.profile.storage.CandidateStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.workdone.backend.configuration.Preferences.*;
import static com.workdone.backend.joboffer.eligibility.RequirementEvidence.ExperienceKind.*;
import static com.workdone.backend.joboffer.matching.MatchingVocabulary.Role.*;
import static com.workdone.backend.profile.domain.CandidateFact.*;
import static org.assertj.core.api.Assertions.*;

class AssessmentEngineTest {
    static final Instant NOW = Instant.parse("2026-12-01T10:00:00Z");
    static final UUID DOC = UUID.fromString("c2d99ca9-f4a7-42cb-af09-c82c5860a18a");
    private final AssessmentEngine engine = new AssessmentEngine();

    @ParameterizedTest
    @CsvSource({"Developer,Programista,SOFTWARE_DEVELOPER",
            "Software Engineer,Inżynier oprogramowania,SOFTWARE_DEVELOPER",
            "Software Developer in Test (automated),SDET,QA_AUTOMATION",
            "Backend Developer,Programista back-end,BACKEND_DEVELOPER",
            "Integration Specialist,Specjalista ds. integracji,INTEGRATION_SPECIALIST",
            "Data Analyst,ANALITYK DANYCH,DATA_ANALYST", "QA Tester,Tester oprogramowania,QA_TESTER",
            "Technical Support,Wsparcie techniczne,TECHNICAL_SUPPORT",
            "Implementation Specialist,Specjalista ds. wdrożeń,IMPLEMENTATION_SPECIALIST"})
    void recognizesEquivalentPolishAndEnglishRoles(String first, String second, MatchingVocabulary.Role id) {
        assertThat(MatchingVocabulary.roles(first)).containsExactly(id);
        assertThat(MatchingVocabulary.roles(second)).containsExactly(id);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Engineering Manager", "Data Scientist", "Data Engineer", "Industrial Automation Engineer",
            "Business Analyst", "Customer Service Specialist", "Property Developer", "developerExperience"})
    void keepsAdjacentRoleGroupsDistinct(String title) {
        assertThat(MatchingVocabulary.roles(title)).isEmpty();
    }

    @Test
    void matchesWholeTechnologiesWithVersionedAndRelatedEvidence() {
        assertThat(MatchingVocabulary.roles("Senior Back‑end Developer")).containsExactly(BACKEND_DEVELOPER);
        assertThat(MatchingVocabulary.roles("SDET / Tester automatyzujący")).containsExactly(QA_AUTOMATION);
        assertThat(MatchingVocabulary.skills("JAVA 17, JavaScript, my_java_internal, psql, Docker Compose, Spring Data JPA"))
                .containsExactly("JAVA_17", "JAVASCRIPT", "POSTGRESQL", "DOCKER_COMPOSE", "SPRING_DATA_JPA");
        for (String[] pair : List.of(new String[]{"JAVA", "JAVASCRIPT"}, new String[]{"POSTGRESQL", "SQL"},
                new String[]{"SPRING_BOOT", "SPRING_FRAMEWORK"}, new String[]{"GITHUB_ACTIONS", "GIT"},
                new String[]{"KUBERNETES", "DOCKER"}, new String[]{"JAVA_21", "JAVA_17"}, new String[]{"GRAPHQL", "REST_API"}))
            assertThat(MatchingVocabulary.exactSkill(pair[0], pair[1])).as(pair[0]).isFalse();
        assertThat(MatchingVocabulary.relatedSkill("POSTGRESQL", "SQL")).isTrue();
        assertThat(MatchingVocabulary.exactSkill("JAVA", "JAVA_17")).isTrue();
    }

    @Test
    void extractsBoundedRequirementsAndKeepsNegationAndMarketingOut() {
        var offer = job("Java Backend Developer", """
                About us:
                Our whole infrastructure uses Kafka, PostgreSQL and Docker.
                Wymagania konieczne:
                Java lub Kotlin, plus Spring Boot
                Co najmniej 3 lata doświadczenia komercyjnego z Java.
                Angielski B2.
                Bachelor's degree or equivalent experience.
                JavaScript not required.
                Mile widziane:
                Redis.
                2 years of professional experience with Python.
                Zakres obowiązków:
                Testy integracyjne oraz dokumentacja API.
                Benefits:
                The company offers Salesforce training.
                """);
        var result = OfferRequirements.extract(offer);
        assertThat(result.skills()).extracting(OfferRequirements.Skill::alternatives)
                .contains(List.of("JAVA", "KOTLIN"), List.of("SPRING_BOOT"), List.of("REDIS"), List.of("PYTHON"))
                .doesNotContain(List.of("KAFKA"), List.of("POSTGRESQL"), List.of("JAVASCRIPT"), List.of("SALESFORCE"));
        assertThat(result.experience()).anySatisfy(exp -> {
            assertThat(exp.skills()).containsExactly("JAVA");
            assertThat(exp.requirement()).isEqualTo(new RequirementEvidence.ExperienceRequirement(36, null,
                    RequirementEvidence.Strength.REQUIRED, COMMERCIAL));
        }).anySatisfy(exp -> assertThat(exp.requirement().strength()).isEqualTo(RequirementEvidence.Strength.PREFERRED));
        assertThat(result.languages()).singleElement().satisfies(lang -> assertThat(lang.minimum()).isEqualTo(Proficiency.B2));
        assertThat(result.degrees()).singleElement().satisfies(degree -> {
            assertThat(degree.minimumLevel()).isEqualTo(1);
            assertThat(degree.requirement().equivalentExperienceAccepted()).isTrue();
        });
        assertThat(result.transfers()).contains("API_TESTING");
    }

    @Test
    void countsOnlyApprovedLinkedExperienceAndMergesOverlaps() {
        var evidence = new ApprovedEvidence(List.of(
                accepted(new Employment("Synthetic A", "Backend Developer", Collaboration.EMPLOYMENT,
                        date("2020-01-01"), date("2021-12-31"), false, null, List.of("Java")), true),
                accepted(new Employment("Synthetic B", "Backend Developer", Collaboration.EMPLOYMENT,
                        date("2021-01-01"), date("2022-12-31"), false, null, List.of("Java")), true),
                accepted(new Employment("Synthetic C", "Data Analyst", Collaboration.CONTRACT,
                        date("2010-01-01"), date("2019-12-31"), false, null, List.of("SQL")), true),
                accepted(new Skill("Java", null, SkillCategory.LANGUAGE, Context.PERSONAL_PROJECT, 120, null), false),
                new CandidateReview.Entry(new Skill("Spring Boot", null, SkillCategory.FRAMEWORK, Context.COMMERCIAL, 120, null),
                        List.of(new CandidateReview.Evidence(CandidateReview.Origin.DOCUMENT, DOC)), CandidateReview.Decision.PROPOSED),
                new CandidateReview.Entry(new Language("English", Proficiency.C2),
                        List.of(new CandidateReview.Evidence(CandidateReview.Origin.DOCUMENT, DOC)), CandidateReview.Decision.REJECTED)
        ));
        assertThat(evidence.duration(List.of("JAVA"), List.of(BACKEND_DEVELOPER), COMMERCIAL, LocalDate.of(2026, 12, 1)))
                .isEqualTo(new ApprovedEvidence.Duration(null, 36, List.of(1, 2)));
        assertThat(evidence.duration(List.of(), List.of(BACKEND_DEVELOPER), PROFESSIONAL, LocalDate.of(2026, 12, 1)).minimum()).isEqualTo(36);
        assertThat(evidence.duration(List.of("SPRING_BOOT"), List.of(BACKEND_DEVELOPER), COMMERCIAL, LocalDate.of(2026, 12, 1)).minimum()).isNull();
        assertThat(evidence.languages()).isEmpty();
    }

    @Test
    void reportsPartialDateBoundariesAndNeverUsesMissingDates() {
        var employment = new Employment("Synthetic", "Backend Developer", Collaboration.EMPLOYMENT,
                new DateValue("2020", Precision.YEAR), new DateValue("2022", Precision.YEAR), false, null, List.of("Java"));
        var evidence = new ApprovedEvidence(List.of(accepted(employment, true), accepted(new Employment("Synthetic",
                "Backend Developer", Collaboration.EMPLOYMENT, null, null, false, null, List.of("Java")), true)));
        var duration = evidence.duration(List.of(), List.of(BACKEND_DEVELOPER), COMMERCIAL, LocalDate.of(2026, 12, 1));
        assertThat(duration.minimum()).isLessThan(30);
        assertThat(duration.maximum()).isEqualTo(36);
        assertThat(duration.entries()).containsExactly(1);
    }

    @Test
    void uncertainVersionBlocksInstantEvenWithSupportedSpringBoot() {
        var offer = job("Senior Java Backend Developer", "Requirements: Java 17+ and Spring Boot.");
        var result = engine.evaluate(offer, context(List.of(backend(true, List.of())), withJavaDuration())).primary();
        assertThat(result.qualification().skills().supported()).isOne();
        assertThat(result.qualification().mandatoryUncertainty()).isTrue();
        assertThat(result.qualification().confirmedIncompatibility()).isFalse();
        assertThat(result.eligibility()).isEqualTo(Eligibility.Outcome.REVIEW_REQUIRED);
        assertThat(result.restrictions().instant()).isFalse();
    }

    @Test
    void calculatesScoresWithFixedWeightsAndMissingSalaryNeutrality() {
        var result = engine.evaluate(job("Senior Java Backend Developer", """
                Requirements:
                Java and Spring Boot.
                3 years of commercial experience with Java.
                """), context(List.of(backend(true, List.of())), withJavaDuration()));
        var assessment = result.primary();
        assertThat(assessment.qualification().skills().score()).isEqualTo(100);
        assertThat(assessment.qualification().experience().score()).isEqualTo(100);
        assertThat(assessment.qualification().role().score()).isEqualTo(100);
        assertThat(assessment.qualification().seniority().score()).isEqualTo(100);
        assertThat(assessment.qualification().transferable().score()).isEqualTo(50);
        assertThat(assessment.qualification().coverage()).isCloseTo(100, within(.001));
        assertThat(assessment.matchingScore()).isEqualTo(95);
        assertThat(assessment.priority().salary()).isEqualTo(50);
        assertThat(assessment.priorityScore()).isEqualTo(90);
        assertThat(assessment.band()).isEqualTo(MatchingBand.INSTANT);
        assertThat(assessment.restrictions().instant()).isTrue();
    }

    @Test
    void routePermissionsDoNotPromotePendingOrOverrideManualSuppression() {
        var offer = job("Senior Java Backend Developer", "Requirements:\nJava and Spring Boot.\n3 years of commercial experience with Java.");
        for (int mask = 0; mask < 8; mask++) {
            var routes = new java.util.ArrayList<Route>();
            for (var route : Route.values()) if ((mask & (1 << route.ordinal())) != 0) routes.add(route);
            var profile = profile(SearchProfile.Key.JAVA_BACKEND, true, Priority.MAIN, List.of(), null,
                    new Operations(null, null, null, routes));
            var context = context(List.of(profile), withJavaDuration());
            var a = engine.evaluate(offer, context).primary();
            boolean instant = routes.contains(Route.INSTANT);
            assertThat(a.priorityScore()).isEqualTo(90);
            assertThat(a.band()).isEqualTo(instant ? MatchingBand.INSTANT : MatchingBand.DIGEST);
            assertThat(a.restrictions().instant()).isEqualTo(instant);
            assertThat(a.restrictions().pending()).isEqualTo(instant && routes.contains(Route.PENDING));
            assertThat(a.restrictions().digest()).isEqualTo(routes.contains(Route.DIGEST));
            var manualOffer = offer.withProvenance(JobOfferRecord.Provenance.MANUAL)
                    .withSourceMetadata(new SourceMetadata("Poland", null, "REMOTE", List.of("BUSINESS_TO_BUSINESS"),
                            null, null, null, null, null, new Opportunity(Opportunity.Type.EMPLOYMENT,
                            Opportunity.Origin.OWNER_DECLARED, null)));
            var manual = engine.evaluate(manualOffer, context).primary();
            assertThat(manual.priorityScore()).isEqualTo(a.priorityScore());
            assertThat(manual.band()).isEqualTo(MatchingBand.DIGEST);
            assertThat(manual.restrictions().any()).isFalse();
        }
    }

    @Test
    void completeCoverageCannotResolveAnUnparsedMandatoryCondition() {
        var offer = job("Senior Java Backend Developer",
                "Requirements:\nJava and Spring Boot and active security clearance.\n3 years of commercial experience with Java.");
        var a = engine.evaluate(offer, context(List.of(backend(true, List.of())), withJavaDuration())).primary();
        assertThat(a.priorityScore()).isGreaterThanOrEqualTo(85);
        assertThat(a.qualification().coverage()).isEqualTo(100);
        assertThat(a.qualification().mandatoryUncertainty()).isTrue();
        assertThat(a.eligibility()).isEqualTo(Eligibility.Outcome.REVIEW_REQUIRED);
        assertThat(a.band()).isEqualTo(MatchingBand.DIGEST);
        assertThat(a.restrictions().pending()).isFalse();
        assertThat(a.restrictions().instant()).isFalse();
    }

    @Test
    void aiIntegrationRequiresSpecificTechnologyEvidence() {
        var profile = profile(SearchProfile.Key.INTEGRATION_AUTOMATION, true, Priority.HIGH, List.of(), null, null);
        var a = engine.evaluate(job("AI Integration Engineer", "Requirements:\nPython."),
                context(List.of(profile), candidate())).primary();
        assertThat(a.qualification().skills().unknown()).isPositive();
        assertThat(a.eligibility()).isEqualTo(Eligibility.Outcome.REVIEW_REQUIRED);
        assertThat(a.restrictions().instant()).isFalse();
        assertThat(a.restrictions().pending()).isFalse();
    }

    @Test
    void separatesAlternativeCoverageAndDifferentSkillContexts() {
        var base = candidate();
        var offer = job("Backend Developer", """
                Requirements:
                Kotlin or Java.
                PostgreSQL.
                Nice to have:
                Python.
                """);
        var facts = new java.util.ArrayList<>(base.entries());
        facts.add(accepted(new Skill("SQL", null, SkillCategory.DATABASE, Context.SELF_REPORTED, null, null), false));
        facts.add(accepted(new Course("Python training", null, null, null), true));
        var assessment = engine.evaluate(offer, context(List.of(backend(true, List.of())), version(facts))).primary();
        assertThat(assessment.qualification().skills().score()).isEqualTo(72);
        assertThat(assessment.qualification().skills().supported()).isEqualTo(2);
        assertThat(assessment.qualification().skills().unknown()).isEqualTo(1);
        assertThat(assessment.qualification().mandatoryUncertainty()).isTrue();
        assertThat(assessment.eligibility()).isEqualTo(Eligibility.Outcome.REVIEW_REQUIRED);
        assertThat(assessment.restrictions().instant()).isFalse();
    }

    @Test
    void doesNotInferLanguageFromCourseOrDegreeFromAttendance() {
        var offer = job("Backend Developer", """
                Requirements:
                English C1.
                Bachelor's degree.
                """);
        var facts = List.of(accepted(new Course("Business English", null, null, null), true),
                accepted(new Education("Synthetic university", "Computer science", null, null, Completion.INCOMPLETE, Degree.BACHELOR), true));
        var assessment = engine.evaluate(offer, context(List.of(backend(true, List.of())), version(facts))).primary();
        assertThat(assessment.qualification().findings()).extracting(Qualification.Finding::reason)
                .contains("LANGUAGE_LEVEL_UNKNOWN", "DEGREE_INCOMPLETE");
        assertThat(assessment.restrictions().instant()).isFalse();
    }

    @Test
    void acceptsExplicitDegreeEquivalenceOnlyWithDocumentedComparableDuration() {
        var offer = job("Backend Developer", """
                Requirements:
                Bachelor's degree or 3 years of professional experience.
                """);
        var approved = engine.evaluate(offer, context(List.of(backend(true, List.of())), candidate())).primary();
        assertThat(approved.qualification().findings()).extracting(Qualification.Finding::reason)
                .contains("DEGREE_EQUIVALENT_EXPERIENCE_MET");
        var missing = engine.evaluate(offer, context(List.of(backend(true, List.of())), version(List.of()))).primary();
        assertThat(missing.qualification().findings()).extracting(Qualification.Finding::reason)
                .contains("DEGREE_EQUIVALENCE_UNVERIFIED");
        assertThat(missing.eligibility()).isEqualTo(Eligibility.Outcome.REVIEW_REQUIRED);
    }

    @Test
    void recordsToleratedShortfallAndKeepsContradictorySkillStatementsForReview() {
        var offer = job("Backend Developer", """
                Requirements:
                Java.
                Java is not required.
                3 years of commercial experience with Java.
                """);
        var facts = version(List.of(accepted(new Skill("Java", null, SkillCategory.LANGUAGE, Context.COMMERCIAL, 24, null), true)));
        var assessment = engine.evaluate(offer, context(List.of(backend(true, List.of())), facts)).primary();
        assertThat(assessment.qualification().experience().score()).isCloseTo(200.0 / 3, within(.001));
        assertThat(assessment.qualification().findings()).extracting(Qualification.Finding::reason)
                .contains("EXPERIENCE_SHORTFALL_TOLERATED");
        assertThat(assessment.qualification().mandatoryUncertainty()).isTrue();
        assertThat(assessment.restrictions().instant()).isFalse();
    }

    @Test
    void retainsUnsupportedMandatoryRequirementEvenWhenOtherEvidenceIsStrong() {
        var offer = job("Senior Java Backend Developer", """
                Requirements:
                Java and Spring Boot and active security clearance.
                3 years of commercial experience with Java.
                """);
        var assessment = engine.evaluate(offer, context(List.of(backend(true, List.of())), candidate())).primary();
        assertThat(assessment.qualification().mandatoryUncertainty()).isTrue();
        assertThat(assessment.eligibility()).isEqualTo(Eligibility.Outcome.REVIEW_REQUIRED);
        assertThat(assessment.restrictions().instant()).isFalse();
    }

    @Test
    void highSemanticSimilarityCannotResolveMandatoryUncertainty() {
        var offer = job("Senior Java Backend Developer", "Requirements:\nJava and Spring Boot and active security clearance.");
        var deterministic = engine.evaluate(offer, context(List.of(backend(true, List.of())), candidate()));
        var enriched = engine.enrich(offer, deterministic, (record, batch) ->
                new SemanticDiagnostic(
                        SemanticDiagnostic.Status.AVAILABLE,
                        null, Embedding.Purpose.QUERY,
                        batch.candidateVersion(), 1, NOW, .99, null, null, 2, false));
        assertThat(enriched.semanticAvailable()).isTrue();
        assertThat(enriched.primary()).isEqualTo(deterministic.primary());
        assertThat(enriched.primary().qualification().mandatoryUncertainty()).isTrue();
        assertThat(enriched.primary().eligibility()).isEqualTo(Eligibility.Outcome.REVIEW_REQUIRED);
        assertThat(enriched.primary().restrictions().instant()).isFalse();
    }

    @Test
    void conflictingSeniorityBlocksInstantDespiteBroaderDescription() {
        var offer = job("Junior/Mid Developer", "Role: Backend Developer\nSeniority: Junior/Mid/Senior")
                .withSourceMetadata(SourceMetadata.reported("Poland", "REMOTE", List.of("B2B"), "Senior", null));
        var batch = engine.evaluate(offer, context(List.of(backend(true, List.of())), candidate()));
        assertThat(batch.requirements().seniorityConflict()).isTrue();
        assertThat(batch.primary().eligibility()).isEqualTo(Eligibility.Outcome.REVIEW_REQUIRED);
        assertThat(batch.primary().restrictions().instant()).isFalse();
    }

    @Test
    void isolatesProfileExclusionAndSelectsStablePrimary() {
        var integration = profile(SearchProfile.Key.INTEGRATION_AUTOMATION, true, Priority.HIGH, List.of(),
                List.of("integration"), null);
        var offer = job("Java Backend Developer / Integration Engineer", "Requirements:\nJava.");
        var first = engine.evaluate(offer, context(List.of(backend(true, List.of("integration engineer")), integration), candidate()));
        var reordered = engine.evaluate(offer, context(List.of(integration, backend(true, List.of("integration engineer"))), candidate()));
        assertThat(first.assessments()).hasSize(2);
        assertThat(first.assessments().getFirst().eligibility()).isEqualTo(Eligibility.Outcome.EXCLUDED);
        assertThat(first.assessments().getFirst().matchingScore()).isNull();
        assertThat(first.primaryProfile()).isEqualTo(SearchProfile.Key.INTEGRATION_AUTOMATION).isEqualTo(reordered.primaryProfile());
        var disabled = engine.evaluate(offer, context(List.of(backend(false, List.of())), candidate()));
        assertThat(disabled.status()).isEqualTo(AssessmentBatch.Status.NO_APPLICABLE_PROFILE);
        assertThat(disabled.assessments()).isEmpty();
    }

    @Test
    void doesNotPromoteUnknownEmergencyOrLowPriorityRecommendations() {
        assertThat(AssessmentEngine.band(85, 75, 70, true, false)).isEqualTo(MatchingBand.INSTANT);
        assertThat(AssessmentEngine.band(Math.nextDown(85d), 75, 70, true, false)).isEqualTo(MatchingBand.DIGEST);
        assertThat(AssessmentEngine.band(85, Math.nextDown(75d), 70, true, false)).isEqualTo(MatchingBand.DIGEST);
        assertThat(AssessmentEngine.band(85, 75, Math.nextDown(70d), true, false)).isEqualTo(MatchingBand.DIGEST);
        assertThat(AssessmentEngine.band(95, 95, 95, false, false)).isEqualTo(MatchingBand.DIGEST);
        assertThat(AssessmentEngine.band(95, 95, 95, true, true)).isEqualTo(MatchingBand.DIGEST);
        assertThat(AssessmentEngine.band(65, 50, 50, true, false)).isEqualTo(MatchingBand.DIGEST);
        assertThat(AssessmentEngine.band(Math.nextDown(65d), 50, 50, true, false)).isEqualTo(MatchingBand.TRACKING);
        assertThat(AssessmentEngine.band(45, 50, 50, true, false)).isEqualTo(MatchingBand.TRACKING);
        assertThat(AssessmentEngine.band(Math.nextDown(45d), 50, 50, true, false)).isEqualTo(MatchingBand.ARCHIVED);
        assertThat(AssessmentEngine.freshness(null, NOW)).isEqualTo(50);
        assertThat(AssessmentEngine.freshness(NOW.minus(Duration.ofHours(24)), NOW)).isEqualTo(100);
        assertThat(AssessmentEngine.freshness(NOW.minus(Duration.ofHours(25)), NOW)).isEqualTo(85);
        assertThat(AssessmentEngine.freshness(NOW.plusSeconds(1), NOW)).isEqualTo(50);
    }

    @Test
    void neutralComponentsStayFiniteWithoutApplicableEvidence() {
        var offer = job("Synthetic opportunity", "Benefits:\nWe use Redis.");
        var other = profile(SearchProfile.Key.OTHER_INCOME, true, Priority.LOW, List.of("excluded"),
                List.of("synthetic opportunity"), null);
        var noEvidence = engine.evaluate(offer, context(List.of(other), candidate())).primary();
        assertThat(noEvidence.matchingScore()).isEqualTo(50);
        assertThat(noEvidence.qualification().coverage()).isZero();
        assertThat(noEvidence.priorityScore()).isFinite();
        assertThat(noEvidence.restrictions().instant()).isFalse();
        assertThat(engine.evaluate(job("Random work", ""), context(List.of(other), candidate())).assessments()).isEmpty();
    }

    @Test
    void keepsEmploymentAndFreelanceSeparateFromB2B() {
        var freelance = profile(SearchProfile.Key.FREELANCE_DEVELOPER, true, Priority.HIGH, List.of(),
                List.of("java"), null);
        var employment = job("Java Backend Developer", "Requirements:\nJava.");
        assertThat(engine.evaluate(employment, context(List.of(backend(true, List.of()), freelance), candidate())).primaryProfile())
                .isEqualTo(SearchProfile.Key.JAVA_BACKEND);
        var project = employment.withSourceMetadata(new SourceMetadata("Poland", null, "REMOTE", List.of("B2B"),
                null, null, null, null, null, new Opportunity(Opportunity.Type.FREELANCE_PROJECT, Opportunity.Origin.OWNER_DECLARED, null)));
        assertThat(engine.evaluate(project, context(List.of(backend(true, List.of()), freelance), candidate())).primaryProfile())
                .isEqualTo(SearchProfile.Key.FREELANCE_DEVELOPER);
    }

    @Test
    void assessesScopeBeforeQualificationAndPreservesUnknownScope() {
        var context = context(List.of(backend(true, List.of())), withJavaDuration());
        var offer = job("Senior Java Backend Developer", "Requirements:\nJava.").withSourceMetadata(null);
        var excluded = engine.evaluate(offer.withRawDescription("Candidates must be based in Ireland.\nRequirements:\nJava."), context).primary();
        assertThat(excluded.eligibility()).isEqualTo(Eligibility.Outcome.EXCLUDED);
        assertThat(excluded.findings()).extracting(AssessmentBatch.Rule::reason)
                .contains(Eligibility.Reason.SCOPE_EXCLUDED, Eligibility.Reason.MODE_UNKNOWN);
        assertThat(excluded.qualification()).isNull();
        var unknown = engine.evaluate(offer.withRawDescription("Fully remote.\nRequirements:\nJava."), context).primary();
        assertThat(unknown.eligibility()).isEqualTo(Eligibility.Outcome.REVIEW_REQUIRED);
        assertThat(unknown.findings()).extracting(AssessmentBatch.Rule::reason).contains(Eligibility.Reason.SCOPE_UNKNOWN);
        var allowed = engine.evaluate(offer.withRawDescription("""
                Remote within the EEA.
                Requirements:
                Java and Spring Boot.
                3 years of commercial experience with Java.
                """), context).primary();
        assertThat(allowed.eligibility()).isEqualTo(Eligibility.Outcome.ELIGIBLE);
        assertThat(allowed.restrictions().instant()).isTrue();
    }

    @Test
    void designatedCountriesAndRecruitingPreferencesHaveDifferentEligibilityEffects() {
        var context = context(List.of(backend(true, List.of())), candidate());
        var offer = job("Senior Java Backend Developer", "Requirements:\nJava.")
                .withSourceMetadata(null).withLocation("UK, Ireland, Spain and Germany");
        var preferred = offer.withRawDescription("""
                This is a remote opportunity and we would be interested in applications from the UK, Ireland, Spain and Germany.
                Requirements:
                Java.
                """);
        var review = engine.evaluate(preferred, context).primary();
        assertThat(review.eligibility()).isEqualTo(Eligibility.Outcome.REVIEW_REQUIRED);
        assertThat(review.findings()).extracting(AssessmentBatch.Rule::reason).contains(Eligibility.Reason.SCOPE_UNKNOWN);
        assertThat(review.restrictions().instant()).isFalse();
        var designated = offer.withRawDescription("""
                Our remote-first culture lets you work remotely from one of our designated countries.
                Requirements:
                Java.
                """);
        var excluded = engine.evaluate(designated, context).primary();
        assertThat(excluded.eligibility()).isEqualTo(Eligibility.Outcome.EXCLUDED);
        assertThat(excluded.findings()).extracting(AssessmentBatch.Rule::reason).contains(Eligibility.Reason.SCOPE_EXCLUDED);
        assertThat(excluded.qualification()).isNull();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "employer | Indeed estimate: 10-15k PLN gross per month UoP | SALARY_MINIMUM_MET | ELIGIBLE | true",
            "none     | Indeed estimate: 10-15k PLN gross per month UoP | SALARY_INCOMPARABLE | REVIEW_REQUIRED | false",
            "provider | Estimated salary: 5-7k PLN gross per month UoP | SALARY_MINIMUM_MET | ELIGIBLE | true",
            "provider | Salary: 10-15k PLN gross per month UoP | SALARY_MINIMUM_MET | ELIGIBLE | true"
    })
    void salaryEvidenceControlsInstantRouting(String source, String description, Eligibility.Reason reason,
                                              Eligibility.Outcome outcome, boolean instant) {
        var base = backend(true, List.of());
        var settings = base.settings();
        var minimum = new Money(new BigDecimal("10000"), "PLN", Period.MONTHLY, Basis.GROSS, Contract.EMPLOYMENT);
        var preferences = new Preferences(settings.preferences().location(), new Remuneration(minimum, null, false, null),
                settings.preferences().experience(), settings.preferences().operations());
        var profile = new AssessmentEngine.Profile(base.revision(), new SearchProfile.Settings(settings.schemaVersion(),
                settings.displayName(), settings.enabled(), settings.priority(), settings.roles(), settings.criteria(), preferences));
        var metadata = new SourceMetadata("Poland", null, "REMOTE", List.of("UoP"), "Senior", null, null,
                null, null, new Opportunity(Opportunity.Type.EMPLOYMENT, Opportunity.Origin.EMPLOYER_BOARD_CLASSIFIED, null));
        if (source.equals("employer")) {
            var pay = new SourceMetadata.Pay(minimum.amount(), new BigDecimal("15000"), "PLN", "month", "UoP");
            var salary = new SourceMetadata.Compensation(SourceMetadata.CompensationKind.SALARY, "Salary", "month", pay);
            metadata = metadata.withEmployerPosting(new SourceMetadata.EmployerPosting("board", "ats", null, null,
                    null, null, null, null, null, List.of(salary), "10000-15000 PLN brutto miesięcznie UoP"));
        }
        var offer = job("Senior Java Backend Developer", description + "\nRequirements:\nJava and Spring Boot.")
                .withSourceMetadata(metadata);
        if (source.equals("provider")) {
            offer = offer.withRawSalary(Map.of("salaryMin", "10000", "salaryMax", "15000", "salaryCurrency", "PLN",
                    "salaryBasis", "gross", "salaryPeriod", "month", "salaryContract", "UoP"));
        }
        var result = engine.evaluate(offer, context(List.of(profile), withJavaDuration())).primary();
        var salary = result.findings().stream().filter(f -> f.dimension() == Eligibility.Dimension.SALARY)
                .findFirst().orElseThrow();
        assertThat(salary.reason()).isEqualTo(reason);
        assertThat(salary.outcome()).isEqualTo(outcome);
        assertThat(result.eligibility()).isEqualTo(outcome);
        assertThat(result.band() == MatchingBand.INSTANT).isEqualTo(instant);
        assertThat(result.restrictions().instant()).isEqualTo(instant);
    }

    @Test
    void selectsProvenWorkAndSalaryAlternativesWithPinnedExchangeRates() {
        var base = backend(true, List.of());
        var employment = new Money(new BigDecimal("8000"), "PLN", Period.MONTHLY, Basis.GROSS, Contract.EMPLOYMENT);
        var invoice = new Money(new BigDecimal("10000"), "PLN", Period.MONTHLY, Basis.INVOICE, Contract.BUSINESS_TO_BUSINESS);
        var remuneration = new Remuneration(null, null, null, null, List.of(
                new SalaryRule(employment, null, null, false, null, null, null, false),
                new SalaryRule(invoice, null, Vat.EXCLUDED, false, null, null, null, false)));
        var settings = base.settings();
        var profile = new AssessmentEngine.Profile(base.revision(), new SearchProfile.Settings(settings.schemaVersion(),
                settings.displayName(), settings.enabled(), settings.priority(), settings.roles(), settings.criteria(),
                new Preferences(settings.preferences().location(), remuneration, settings.preferences().experience(), settings.preferences().operations())));
        var offer = job("Senior Java Backend Developer", """
                Remote or hybrid
                For the hybrid option: 3 days per week onsite.
                Office location: Berlin
                Requirements:
                Java and Spring Boot.
                """).withSalaryRange("10 000 - 13 000 PLN Net per month - B2B; 2 000 - 2 500 EUR Gross per month - Permanent");
        var rates = new ExchangeRates("synthetic snapshot", LocalDate.of(2026, 11, 24), "PLN", Map.of("EUR", new BigDecimal("4.25")));
        var context = new AssessmentEngine.Context(1, 1L, candidate(), 1L, NOW, List.of(profile), rates);
        var result = engine.evaluate(offer, context);
        assertThat(engine.evaluate(offer, context)).isEqualTo(result);
        assertThat(result.primary().eligibility()).isEqualTo(Eligibility.Outcome.ELIGIBLE);
        assertThat(result.primary().rates()).containsExactly(new AssessmentBatch.ExchangeProvenance(rates.source(), rates.effectiveDate()));
        assertThat(result.primary().priority().location()).isEqualTo(100);
        var crossing = engine.evaluate(offer.withSalaryRange("7-8k PLN brutto miesięcznie UoP"), context).primary();
        assertThat(crossing.eligibility()).isEqualTo(Eligibility.Outcome.REVIEW_REQUIRED);
        assertThat(crossing.band()).isNotEqualTo(MatchingBand.INSTANT);
        var below = engine.evaluate(offer.withSalaryRange("do 7999 PLN brutto miesięcznie UoP"), context).primary();
        assertThat(below.eligibility()).isEqualTo(Eligibility.Outcome.EXCLUDED);
        assertThat(below.restrictions().instant()).isFalse();
        var exact = engine.evaluate(offer.withSalaryRange("8-10k PLN brutto miesięcznie UoP"), context).primary();
        assertThat(exact.eligibility()).isEqualTo(Eligibility.Outcome.ELIGIBLE);
        assertThat(exact.band()).isEqualTo(MatchingBand.INSTANT);
        var stale = new AssessmentEngine.Context(1, 1L, candidate(), 1L, NOW.plus(Duration.ofDays(1)), List.of(profile), rates);
        assertThat(engine.evaluate(offer, stale).primary().eligibility()).isEqualTo(Eligibility.Outcome.REVIEW_REQUIRED);
        assertThat(engine.evaluate(offer, stale).primary().findings()).extracting(AssessmentBatch.Rule::reason)
                .contains(Eligibility.Reason.SALARY_RATE_STALE);
        var offline = engine.evaluate(offer, context(List.of(profile), candidate())).primary();
        assertThat(offline.findings()).extracting(AssessmentBatch.Rule::reason).contains(Eligibility.Reason.SALARY_RATE_UNAVAILABLE);
    }

    @Test
    void scoresTheConfirmedHybridOptionWhenRemoteScopeExcludesHome() {
        var base = backend(true, List.of());
        var settings = base.settings();
        var location = new Location(List.of(WorkMode.REMOTE, WorkMode.HYBRID), List.of("PL"), null, null,
                List.of(new City("Warsaw", "PL", List.of(WorkMode.HYBRID), 1, false)), null, null,
                null, null, null, null, "PL", null);
        var profile = new AssessmentEngine.Profile(base.revision(), new SearchProfile.Settings(settings.schemaVersion(),
                settings.displayName(), settings.enabled(), settings.priority(), settings.roles(), settings.criteria(),
                new Preferences(location, null, settings.preferences().experience(), settings.preferences().operations())));
        var offer = job("Senior Java Backend Developer", """
                Remote or hybrid.
                Remote from Ireland.
                Hybrid option:
                Office location:
                Warsaw
                1 day per week onsite.
                Requirements:
                Java and Spring Boot.
                """).withSourceMetadata(null);
        var result = engine.evaluate(offer, context(List.of(profile), candidate())).primary();
        assertThat(result.eligibility()).isEqualTo(Eligibility.Outcome.ELIGIBLE);
        assertThat(result.priority().location()).isEqualTo(85);
    }

    @ParameterizedTest
    @CsvSource(value = {"OPEN,false,false,2026-12-01T10:00:01Z,ELIGIBLE",
            "OPEN,false,false,2026-12-01T10:00:00Z,EXCLUDED", "UNAVAILABLE,false,false,,EXCLUDED",
            "UNKNOWN,false,false,,REVIEW_REQUIRED", ",false,false,,REVIEW_REQUIRED", "OPEN,,false,,REVIEW_REQUIRED",
            "OPEN,true,false,,REVIEW_REQUIRED", "OPEN,false,true,,REVIEW_REQUIRED", "OPEN,false,false,invalid,REVIEW_REQUIRED"})
    void checksMarketplaceAccessAtEvaluationTime(Opportunity.Availability availability, Boolean plusOnly, Boolean personal,
                                                 String deadline, Eligibility.Outcome outcome) {
        var project = new Opportunity.Project(null, null, null, "2026-11-30T00:00:00Z", deadline, null,
                availability, null, null, null, plusOnly, personal, true);
        var opportunity = new Opportunity(Opportunity.Type.FREELANCE_PROJECT, Opportunity.Origin.MARKETPLACE_CLASSIFIED, project);
        var offer = job("Senior Java Backend Developer", "Requirements:\nJava and Spring Boot.")
                .withSourceMetadata(new SourceMetadata("Poland", null, "REMOTE", List.of("freelance"),
                        null, null, null, null, null, opportunity));
        var freelance = profile(SearchProfile.Key.FREELANCE_DEVELOPER, true, Priority.MAIN, List.of(), List.of("java"), null);
        var context = context(List.of(freelance), candidate());
        var batch = engine.evaluate(offer, context);
        var assessment = batch.primary();
        assertThat(assessment.eligibility()).isEqualTo(outcome);
        assertThat(OfflinePresentation.visible(assessment)).isEqualTo(outcome == Eligibility.Outcome.ELIGIBLE);
        if (outcome == Eligibility.Outcome.ELIGIBLE) {
            assertThat(assessment.restrictions().digest()).isTrue();
        } else {
            assertThat(assessment.restrictions().instant()).isFalse();
            assertThat(assessment.restrictions().digest()).isFalse();
        }
        var missingProject = new Opportunity(opportunity.type(), opportunity.origin(), null);
        var missing = offer.withSourceMetadata(new SourceMetadata("Poland", null, "REMOTE", null,
                null, null, null, null, null, missingProject));
        assertThat(engine.evaluate(missing, context).primary().restrictions().digest()).isFalse();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "JAVA_BACKEND | Junior Java Developer | Java and Spring Boot | Built REST API | Java,Spring Boot,PostgreSQL",
            "FULL_STACK | Full Stack Developer | Java and React | Implemented Java backend and React frontend | Java,React",
            "QA_TESTING | QA Automation Engineer | Playwright | Automated API tests | Playwright",
            "INTEGRATION_AUTOMATION | AI Automation Engineer | Python | Integrated external APIs and automated data processing | Python",
            "INTEGRATION_AUTOMATION | AI Integration Engineer | Python | Implemented semantic search with embeddings and language models | Python",
            "FREELANCE_DEVELOPER | Freelance Integration Developer | REST API | Integrated external APIs and automated workflows | REST API"
    })
    void recognizesPracticalDeliveryWithoutInferringEmployment(SearchProfile.Key key, String title, String requirement,
                                                               String task, String technologies) {
        var offer = job(title, "Requirements:\n" + requirement);
        if (key == SearchProfile.Key.FREELANCE_DEVELOPER) {
            var freelance = new Opportunity(Opportunity.Type.FREELANCE_PROJECT, Opportunity.Origin.OWNER_DECLARED, null);
            offer = offer.withSourceMetadata(new SourceMetadata("Poland", null, "REMOTE", List.of("FREELANCE"),
                    null, null, null, null, null, freelance));
        }
        var profiles = List.of(profile(key, true, Priority.MAIN, List.of(), null, null));
        var project = new Project("Example", null, List.of(task), List.of(technologies.split(",")), null);
        var context = context(profiles, version(List.of(accepted(project, false))));
        var batch = engine.evaluate(offer, context);
        assertThat(batch).isEqualTo(engine.evaluate(offer, context));
        assertThat(batch.primaryProfile()).isEqualTo(key);
        var match = batch.primary();
        assertThat(match.qualification().findings()).anySatisfy(finding -> {
            assertThat(finding.reason()).isEqualTo("ROLE_PROJECT");
            assertThat(finding.candidateEntries()).containsExactly(1);
        });
        assertThat(match.qualification().experience().applicable()).isFalse();
        assertThat(match.qualification().mandatoryUncertainty()).isFalse();
        assertThat(match.qualification().skills().score()).isEqualTo(90);
        var unrelated = version(List.of(accepted(new Employment("Other", "Data Analyst", Collaboration.CONTRACT,
                null, null, null, null, List.of("SQL")), true)));
        var control = engine.evaluate(offer, context(profiles, unrelated)).primary();
        assertThat(control.qualification().role().unknown()).isOne();
        assertThat(control.qualification().mandatoryUncertainty()).isTrue();
        assertThat(match.matchingScore()).isGreaterThan(control.matchingScore());
    }

    @Test
    void distinguishesSupportFromTransferableTestingAndDoesNotTransferTenure() {
        var employment = new Employment("Example", "Technical Support Engineer", Collaboration.EMPLOYMENT,
                date("2022-01-01"), date("2024-12-31"), false, List.of("API testing", "Diagnosed errors"), List.of("SQL"));
        var context = context(List.of(profile(SearchProfile.Key.TECHNICAL_SUPPORT, true, Priority.HIGH, List.of(), null, null),
                profile(SearchProfile.Key.QA_TESTING, true, Priority.HIGH, List.of(), null, null)),
                version(List.of(accepted(employment, true))));
        var support = engine.evaluate(job("Technical Support Engineer", "Requirements:\nSQL\n3 years of professional experience."), context).primary();
        assertThat(support.qualification().role().score()).isEqualTo(100);
        assertThat(support.qualification().experience().score()).isEqualTo(100);
        var offer = job("Manual QA Tester", "Requirements:\nSQL\nAPI testing");
        var qa = engine.evaluate(offer, context).primary();
        assertThat(qa.qualification().findings()).extracting(Qualification.Finding::reason).contains("ROLE_TRANSFERABLE");
        assertThat(qa.qualification().mandatoryUncertainty()).isFalse();
        assertThat(qa.matchingScore()).isBetween(60.0, support.matchingScore() - 1);
        var seniorQa = engine.evaluate(offer.withRawDescription(offer.rawDescription() + "\n3 years of professional experience."), context).primary();
        assertThat(seniorQa.qualification().experience().unknown()).isOne();
        assertThat(seniorQa.eligibility()).isEqualTo(Eligibility.Outcome.REVIEW_REQUIRED);
    }

    @Test
    void seniorCommercialRequirementNeedsSpecificMonthsEvenWhenTheShortfallIsTolerated() {
        var offer = job("Senior Java Backend Developer", "Requirements:\n7 years of commercial experience with Java.");
        var profiles = List.of(backend(true, List.of()));
        var project = new Project("Example", "Implemented REST API", null, List.of("Java"), null);
        var personal = engine.evaluate(offer, context(profiles, version(List.of(accepted(project, false))))).primary();
        assertThat(personal.qualification().experience().unknown()).isOne();
        assertThat(personal.qualification().mandatoryUncertainty()).isTrue();
        var job = accepted(new Employment("Example", "Java Backend Developer", Collaboration.EMPLOYMENT,
                null, null, null, null, List.of("Java")), true);
        var shortfall = version(List.of(job, accepted(new Skill("Java", null, SkillCategory.LANGUAGE, Context.COMMERCIAL, 72, null), true)));
        var tolerated = engine.evaluate(offer, context(profiles, shortfall)).primary();
        assertThat(tolerated.qualification().findings()).extracting(Qualification.Finding::reason).contains("EXPERIENCE_SHORTFALL_TOLERATED");
        assertThat(tolerated.qualification().mandatoryUncertainty()).isTrue();
        assertThat(tolerated.eligibility()).isEqualTo(Eligibility.Outcome.REVIEW_REQUIRED);
        assertThat(tolerated.restrictions().instant()).isFalse();
        var sufficient = version(List.of(job, accepted(new Skill("Java", null, SkillCategory.LANGUAGE, Context.COMMERCIAL, 84, null), true)));
        var eligible = engine.evaluate(offer, context(profiles, sufficient)).primary();
        assertThat(eligible.eligibility()).isEqualTo(Eligibility.Outcome.ELIGIBLE);
        assertThat(eligible.matchingScore()).isGreaterThan(tolerated.matchingScore());
        assertThat(tolerated.matchingScore()).isGreaterThan(personal.matchingScore());
    }

    @Test
    void preservesIndependentReviewAndSkipsScoringWhenGeographyExcludesAnOtherwiseStrongMatch() {
        var context = context(List.of(backend(true, List.of())), withJavaDuration());
        var body = "Requirements:\nJava and Spring Boot\n3 years of commercial experience with Java.";
        var offer = job("Senior Java Backend Developer", body);
        var eligible = engine.evaluate(offer, context).primary();
        var narrowed = engine.evaluate(offer.withRawDescription("Candidate location: Europe\n" + body), context).primary();
        assertThat(narrowed.band()).isEqualTo(MatchingBand.INSTANT);
        var conflict = engine.evaluate(offer.withRawDescription("This role is fully remote.\n"
                + "Mandatory 2 days in office per week.\n" + body), context).primary();
        assertThat(conflict.eligibility()).isEqualTo(Eligibility.Outcome.REVIEW_REQUIRED);
        assertThat(conflict.restrictions().instant()).isFalse();
        assertThat(conflict.band()).isNotEqualTo(MatchingBand.INSTANT);
        var review = engine.evaluate(offer.withSourceMetadata(null).withRawDescription("Fully remote.\n" + body), context).primary();
        assertThat(review.matchingScore()).isEqualTo(eligible.matchingScore()).isEqualTo(95);
        assertThat(review.eligibility()).isEqualTo(Eligibility.Outcome.REVIEW_REQUIRED);
        assertThat(review.qualification().mandatoryUncertainty()).isFalse();
        assertThat(review.restrictions().instant()).isFalse();
        assertThat(review.restrictions().pending()).isFalse();
        var excluded = engine.evaluate(offer.withSourceMetadata(null).withRawDescription("Candidates must be based in Ireland.\n" + body), context).primary();
        assertThat(excluded.eligibility()).isEqualTo(Eligibility.Outcome.EXCLUDED);
        assertThat(excluded.matchingScore()).isNull();
        assertThat(excluded.restrictions().any()).isFalse();
    }

    static JobOfferRecord job(String title, String body) {
        return JobOfferRecord.builder().title(title).sourceUrl("https://jobs.test/synthetic-role").sourcePlatform("SYNTHETIC")
                .publishedAt(NOW).rawDescription(body).provenance(JobOfferRecord.Provenance.PROVIDER)
                .sourceMetadata(new SourceMetadata("Poland", null, "REMOTE", List.of("B2B"), null, null, null,
                        null, null, new Opportunity(Opportunity.Type.EMPLOYMENT, Opportunity.Origin.EMPLOYER_BOARD_CLASSIFIED, null)))
                .build();
    }

    static AssessmentEngine.Profile backend(boolean enabled, List<String> exclusions) {
        return profile(SearchProfile.Key.JAVA_BACKEND, enabled, Priority.MAIN, exclusions, null, null);
    }

    static AssessmentEngine.Profile profile(SearchProfile.Key key, boolean enabled, Priority priority, List<String> exclusions,
                                             List<String> relevant, Preferences.Operations operations) {
        var location = new Location(List.of(WorkMode.REMOTE), List.of("PL"), List.of("PL"), null, null, null, null,
                null, null, null, null, "PL", null);
        var prefs = new Preferences(location, null, new Experience(null, List.of(Seniority.SENIOR), null, null, null, 12, null, null), operations);
        var settings = new SearchProfile.Settings(1, key.name(), enabled, priority, List.of(key),
                new Criteria(List.of("term-" + key.name()), relevant, null, exclusions), prefs);
        return new AssessmentEngine.Profile(new SearchProfile.Revision(key, UUID.nameUUIDFromBytes(key.name().getBytes()),
                NOW, 1, NOW, settings), settings);
    }

    static CandidateStore.Version candidate() {
        return version(List.of(accepted(new Employment("Synthetic org", "Java Backend Developer",
                Collaboration.EMPLOYMENT, date("2019-01-01"), date("2024-12-31"), false, List.of("API testing"),
                List.of("Java", "Spring Boot")), true)));
    }

    private static CandidateStore.Version withJavaDuration() {
        return version(List.of(candidate().entries().getFirst(),
                accepted(new Skill("Java", null, SkillCategory.LANGUAGE, Context.COMMERCIAL, 48, null), true)));
    }

    static CandidateStore.Version version(List<CandidateReview.Entry> entries) {
        return new CandidateStore.Version(1, 1, 1, NOW, entries);
    }

    static CandidateReview.Entry accepted(CandidateFact fact, boolean document) {
        return new CandidateReview.Entry(fact, List.of(new CandidateReview.Evidence(
                document ? CandidateReview.Origin.DOCUMENT : CandidateReview.Origin.OWNER, document ? DOC : null)),
                CandidateReview.Decision.ACCEPTED);
    }

    static DateValue date(String value) { return new DateValue(value, Precision.DAY); }

    static AssessmentEngine.Context context(List<AssessmentEngine.Profile> profiles, CandidateStore.Version candidate) {
        return new AssessmentEngine.Context(1, 1L, candidate, 1L, NOW, profiles, null);
    }

    @Test
    void descriptiveLanguageRequiresReviewEvenWithStrongTechnicalEvidence() {
        var entries = new java.util.ArrayList<>(withJavaDuration().entries());
        entries.add(accepted(new Language("English", Proficiency.B2), true));
        var result = engine.evaluate(job("Senior Java Backend Developer",
                "Requirements: Java, Spring Boot, Fluent English."), context(List.of(backend(true, List.of())), version(entries))).primary();
        assertThat(result.eligibility()).isEqualTo(Eligibility.Outcome.REVIEW_REQUIRED);
        assertThat(result.qualification().confirmedIncompatibility()).isFalse();
        assertThat(result.restrictions().instant()).isFalse();
        assertThat(result.qualification().findings()).anySatisfy(f -> {
            assertThat(f.reason()).isEqualTo("LANGUAGE_DESCRIPTIVE");
            assertThat(f.candidateEntries()).containsExactly(3);
        });
    }
}
