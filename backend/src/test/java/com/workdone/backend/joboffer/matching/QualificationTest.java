package com.workdone.backend.joboffer.matching;

import com.workdone.backend.joboffer.eligibility.EligibilityEvaluator;
import com.workdone.backend.profile.domain.CandidateFact;
import com.workdone.backend.configuration.Preferences;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;

import static com.workdone.backend.joboffer.matching.AssessmentEngineTest.*;
import static com.workdone.backend.joboffer.matching.Qualification.State.UNKNOWN;
import static com.workdone.backend.profile.domain.CandidateFact.*;
import static org.assertj.core.api.Assertions.*;

class QualificationTest {
    private static final LocalDate AT = LocalDate.of(2026, 12, 1);
    private static final Project API = new Project("Example", "Built REST API", null, List.of("Java", "Spring Boot"), null);

    @Test
    void distinguishesMissingOptionalContradictedAndUnverifiedSkills() {
        var absent = evaluate("", API);
        var unknown = evaluate("Kotlin", API);
        assertThat(absent.skills().score()).isEqualTo(unknown.skills().score()).isEqualTo(50);
        assertThat(absent.skills().applicable()).isFalse();
        assertThat(unknown.skills().unknown()).isOne();
        assertThat(unknown.mandatoryUncertainty()).isTrue();
        assertThat(unknown.coverage()).isLessThan(absent.coverage());

        var negative = skill("Kotlin", Context.SELF_REPORTED, null, "brak doświadczenia");
        var optional = evaluate("Java\nNice to have: Kotlin", API, negative);
        assertThat(optional.skills().score()).isEqualTo(60);
        assertThat(optional.skills().contradicted()).isOne();
        assertThat(optional.mandatoryUncertainty()).isFalse();
        assertThat(optional.confirmedIncompatibility()).isFalse();
        var required = evaluate("Java and Kotlin", API, negative);
        assertThat(required.confirmedIncompatibility()).isTrue();
        assertThat(required.skills().score()).isLessThan(optional.skills().score());
        assertThat(required.coverage()).isCloseTo(100, within(.001));
    }

    @Test
    void negativeEvidenceCannotExcludeOnNegatedOrPreferredLists() {
        var negative = skill("Kotlin", Context.SELF_REPORTED, null, "brak doświadczenia");
        for (String text : List.of("Nie wymagamy Java, Kotlin ani SQL.", "Kotlin, Java and SQL are nice to have.")) {
            var result = evaluate(text, negative);
            assertThat(result.confirmedIncompatibility()).isFalse();
            assertThat(result.mandatoryUncertainty()).isFalse();
        }
    }

    @Test
    void requiresPracticeForMandatoryTechnologyAndUsesTheStrongestAdequateFact() {
        var basic = skill("Java", Context.SELF_REPORTED, null, "basic");
        for (var claim : List.of(basic, new Course("Java", null, null, null),
                new Education("School", "Java", null, null, Completion.COMPLETED))) {
            var result = evaluate("Java", claim);
            assertThat(result.skills().unknown()).isOne();
            assertThat(result.mandatoryUncertainty()).isTrue();
            assertThat(result.confirmedIncompatibility()).isFalse();
        }
        var commercial = skill("Java", Context.COMMERCIAL, 12, null);
        var result = evaluate("Java", basic, API, commercial);
        assertThat(result.skills().score()).isEqualTo(100);
        assertThat(result.findings().getFirst().candidateEntries()).containsExactly(3);
        assertThat(evaluate("Java", commercial, API, basic).matching()).isEqualTo(result.matching());
        assertThat(evaluate("Java", API).skills().supported()).isOne();
    }

    @ParameterizedTest
    @ValueSource(strings = {"Advanced Java", "Zaawansowana znajomość Java", "Production experience with Java",
            "Professional experience with Java", "Doświadczenie komercyjne z Java"})
    void requiresExplicitContextAndDoesNotGuessProficiency(String requirement) {
        assertThat(evaluate(requirement, API).mandatoryUncertainty()).isTrue();
        assertThat(evaluate(requirement, skill("Java", Context.COMMERCIAL, 30, "advanced production")).mandatoryUncertainty()).isFalse();
    }

    @Test
    void keepsQualifiersOnRepeatedMentionsWithoutCombiningIncompatibleContexts() {
        var project = skill("Java", Context.PERSONAL_PROJECT, 20, "advanced");
        var employment = skill("Java", Context.COMMERCIAL, 12, null);
        var result = evaluate("Advanced Java\nCommercial experience with Java", project, employment);
        assertThat(result.skills().unknown()).isOne();
        assertThat(result.mandatoryUncertainty()).isTrue();
        assertThat(evaluate("Java\nNice to have: Advanced Java", employment).skills().supported()).isOne();
        assertThat(evaluate("Java 21", skill("Java", Context.COMMERCIAL, 36, null)).skills().unknown()).isOne();
        assertThat(evaluate("Java 21", skill("Java 17", Context.COMMERCIAL, 36, null)).skills().unknown()).isOne();
    }

    @Test
    void picksOneAlternativeAndKeepsBothSidesOfAConflict() {
        var denial = skill("Java", Context.SELF_REPORTED, null, "none");
        var kotlin = skill("Kotlin", Context.COMMERCIAL, 24, null);
        var conflict = evaluate("Java", denial, API);
        assertThat(conflict.findings().getFirst()).isEqualTo(new Qualification.Finding("line-2-skill-JAVA",
                "SKILL_EVIDENCE_CONFLICT", UNKNOWN, 50, List.of(1, 2), null, null));
        assertThat(conflict.confirmedIncompatibility()).isFalse();
        assertThat(evaluate("Kotlin or Java", denial).confirmedIncompatibility()).isFalse();
        var alternative = evaluate("Kotlin or Java", denial, API, kotlin);
        assertThat(alternative.skills().supported()).isOne();
        assertThat(alternative.findings().getFirst().candidateEntries()).containsExactly(3);
        assertThat(evaluate("Kotlin or Java", denial, skill("Kotlin", Context.SELF_REPORTED, null, "none"))
                .confirmedIncompatibility()).isTrue();
        assertThat(evaluate("Kotlin or Java\nKotlin is required.", kotlin).skills().supported()).isOne();
    }

    @Test
    void countsEachTechnologyUnlessTheEmployerAllowsAlternatives() {
        var java = skill("Java", Context.COMMERCIAL, 36, null);
        var spring = skill("Spring Boot", Context.COMMERCIAL, 6, null);
        var both = evaluate("2 years of commercial experience with Java and Spring Boot.", java, spring);
        assertThat(both.experience().score()).isEqualTo(25);
        assertThat(both.mandatoryUncertainty()).isTrue();
        assertThat(evaluate("2 years of commercial experience with Java and Spring Boot.", java).experience().unknown()).isOne();
        var either = evaluate("2 years of commercial experience with Java or Spring Boot.", java, spring);
        assertThat(either.experience().supported()).isOne();
        assertThat(either.mandatoryUncertainty()).isFalse();
    }

    @Test
    void distinguishesAnExceptionWithMeasurableScopeFromAnUnrelatedMinimum() {
        var entry = skill("Java", Context.PERSONAL_PROJECT, 24, null);
        var allowed = evaluate("Bachelor's degree or 2 years of practical experience with Java.", entry);
        assertThat(allowed.findings().getFirst().reason()).isEqualTo("DEGREE_EQUIVALENT_EXPERIENCE_MET");
        assertThat(allowed.mandatoryUncertainty()).isFalse();
        assertThat(evaluate("Bachelor's degree or 2 years of commercial experience with Java.", entry)
                .mandatoryUncertainty()).isTrue();
        var degree = new Education("Example", "Software", null, null, Completion.COMPLETED, Degree.MASTER);
        assertThat(evaluate("Bachelor's degree or 2 years of commercial experience with Java.", degree)
                .mandatoryUncertainty()).isFalse();
        var developer = candidate().entries().getFirst().fact();
        var unclear = evaluate("Bachelor's degree or equivalent professional experience.\n3 years of professional experience.", developer);
        assertThat(unclear.mandatoryUncertainty()).isTrue();
        assertThat(unclear.findings()).extracting(Qualification.Finding::reason)
                .contains("DEGREE_EQUIVALENCE_UNVERIFIED", "EXPERIENCE_MET");
        assertThat(evaluate("1-3 years of experience or equivalent practical experience.", API).experience().unknown()).isOne();
    }

    @Test
    void keepsPartialLanguageEvidenceAndContradictoryLevelsDistinct() {
        var b2 = new Language("English", Proficiency.B2);
        var c1 = new Language("Angielski", Proficiency.C1);
        assertThat(evaluate("English B2", c1).skills().supported()).isOne();
        assertThat(evaluate("English C1", b2).confirmedIncompatibility()).isTrue();
        var conflict = evaluate("English C1", b2, c1);
        assertThat(conflict.skills().unknown()).isOne();
        assertThat(conflict.findings().getFirst().candidateEntries()).containsExactly(1, 2);
    }

    @Test
    void apiTestingDoesNotConfirmBackendAndAlreadyUsedEvidenceGivesNoBonus() {
        var tests = new Project("Tests", "Built API tests", null, List.of("Java"), null);
        var result = evaluate("Java\nAPI testing", tests);
        assertThat(result.role().unknown()).isOne();
        assertThat(result.role().contradicted()).isZero();
        assertThat(result.transferable().applicable()).isFalse();
        assertThat(result.findings()).extracting(Qualification.Finding::reason).contains("TRANSFER_ALREADY_USED");
        assertThat(result.mandatoryUncertainty()).isFalse();
        assertThat(evaluate("Java\nAPI testing", API).mandatoryUncertainty()).isTrue();
    }

    @Test
    void versionDenialsHaveTheScopeOfTheApprovedFact() {
        var no17 = skill("Java 17", Context.SELF_REPORTED, null, "none");
        var java21 = skill("Java 21", Context.COMMERCIAL, 24, null);
        assertThat(evaluate("Java", no17, java21).skills().supported()).isOne();
        assertThat(evaluate("Java 17", no17, java21).confirmedIncompatibility()).isTrue();
        assertThat(evaluate("Java 21", java21, skill("Java", Context.SELF_REPORTED, null, "none"))
                .findings().getFirst().reason()).isEqualTo("SKILL_EVIDENCE_CONFLICT");
        assertThat(evaluate("Advanced Java\nJava 21", java21).mandatoryUncertainty()).isTrue();
        assertThat(evaluate("Advanced Java", skill("Java", Context.COMMERCIAL, 24, "not advanced"))
                .mandatoryUncertainty()).isTrue();
    }

    @Test
    void doesNotDropTheDurationWhenTechnologyPrecedesExperience() {
        var commercial = evaluate("2 years of commercial Java experience", API);
        assertThat(commercial.experience().unknown()).isOne();
        assertThat(commercial.skills().unknown()).isOne();
        assertThat(commercial.mandatoryUncertainty()).isTrue();
        var production = evaluate("2 years of production experience with Java", skill("Java", Context.COMMERCIAL, 6, "production"));
        assertThat(production.mandatoryUncertainty()).isTrue();
    }

    @Test
    void restrictsSoftwareTenureToDevelopmentRolesAndPreservesPrecision() {
        var support = new Employment("Example", "Technical Support Engineer", Collaboration.EMPLOYMENT,
                date("2010-01-01"), date("2023-12-31"), false, null, List.of("Java"));
        var requirement = "7 years of professional software development experience.";
        assertThat(evaluate(requirement, support).experience().unknown()).isOne();
        var developer = new Employment("Other", "Software Engineer", Collaboration.EMPLOYMENT,
                new DateValue("2016", Precision.YEAR), new DateValue("2022", Precision.YEAR), false, null, null);
        var assessment = evaluate(requirement, support, developer);
        assertThat(assessment.experience().unknown()).isOne();
        assertThat(assessment.findings()).anySatisfy(finding -> {
            assertThat(finding.reason()).isEqualTo("EXPERIENCE_PRECISION_REVIEW");
            assertThat(finding.maximumMonths()).isEqualTo(84);
            assertThat(finding.minimumMonths()).isLessThan(84);
            assertThat(finding.candidateEntries()).containsExactly(2);
        });
    }

    @Test
    void doesNotUseAnUndatedTestingProjectForCommercialTestingOrAJobForTaskDuration() {
        var tests = new Project("Example", "API testing", null, List.of("Java"), null);
        var employer = candidate().entries().getFirst().fact();
        var requirement = "Commercial experience in API testing";
        assertThat(evaluate(requirement, tests).mandatoryUncertainty()).isTrue();
        assertThat(evaluate(requirement, tests, employer).mandatoryUncertainty()).isFalse();
        assertThat(evaluate("2 years of commercial experience in API testing", employer).mandatoryUncertainty()).isTrue();
    }

    @Test
    void restrictsExplicitProjectDurationsToThePersonalProjectContext() {
        var requirement = "12 months of experience with SQL on a personal project.";
        assertThat(evaluate(requirement, skill("SQL", Context.COMMERCIAL, 24, null)).experience().unknown()).isOne();
        assertThat(evaluate(requirement, skill("SQL", Context.PERSONAL_PROJECT, 12, null)).experience().supported()).isOne();
    }

    @Test
    void aVerifiedLowerDegreeIsInsufficientButDoesNotExcludeTheCandidate() {
        var bachelor = new Education("School", "Math", null, null, Completion.COMPLETED, Degree.BACHELOR);
        var assessment = evaluate("Master's degree.", bachelor);
        assertThat(assessment.skills().contradicted()).isOne();
        assertThat(assessment.mandatoryUncertainty()).isTrue();
        assertThat(assessment.confirmedIncompatibility()).isFalse();
        assertThat(evaluate("Master's degree.").skills().unknown()).isOne();
        assertThat(evaluate("Bachelor's degree.", bachelor).skills().supported()).isOne();
    }

    private static Skill skill(String name, Context kind, Integer months, String proficiency) {
        return new Skill(name, null, SkillCategory.LANGUAGE, kind, months, proficiency);
    }

    private static Qualification.Result evaluate(String requirements, CandidateFact... facts) {
        var offer = job("Backend Developer", "Requirements:\n" + requirements);
        var settings = backend(true, List.of()).settings();
        var eligibility = EligibilityEvaluator.evaluate(offer, settings, new EligibilityEvaluator.Context(AT, null, 7));
        var evidence = new ApprovedEvidence(Arrays.stream(facts).map(fact -> accepted(fact, true)).toList());
        var extracted = OfferRequirements.extract(offer);
        return Qualification.evaluate(extracted, evidence, eligibility, settings.preferences().experience(), extracted.roles(), AT);
    }

    @Test
    void comparesOnlyExplicitLanguageLevelsAndChoosesOneBranch() {
        var english = new Language("English", Proficiency.A2);
        for (String text : List.of("Fluent English", "Płynny angielski", "Biegły angielski",
                "Communicative English", "English level X9", "English B2/C1")) {
            var result = evaluate(text, english);
            assertThat(result.skills().unknown()).as(text).isOne();
            assertThat(result.confirmedIncompatibility()).isFalse();
        }
        var either = evaluate("English B2 or German B2", english, new Language("język niemiecki", Proficiency.B2));
        assertThat(either.skills().supported()).isOne();
        assertThat(either.mandatoryUncertainty()).isFalse();
        assertThat(evaluate("Native Polish", new Language("Polish", Proficiency.C2)).skills().unknown()).isOne();
        assertThat(evaluate("Polish C2", new Language("Polish", Proficiency.NATIVE)).skills().unknown()).isOne();
    }

    @Test
    void requiresEvidenceForTheField() {
        var math = new Education("School", "Math", null, null, Completion.COMPLETED, Degree.MASTER);
        var cs = new Education("School", "Informatyka", null, null, Completion.COMPLETED, Degree.BACHELOR);
        assertThat(evaluate("Computer Science degree", math).skills().unknown()).isOne();
        assertThat(evaluate("Computer Science degree", cs).skills().supported()).isOne();
        assertThat(evaluate("Higher education in a related field", cs).skills().unknown()).isOne();
    }

    @Test
    void distinguishesConflictsMissingCompletionAndExplicitSubstitution() {
        var completed = new Education("School", "Informatyka", null, null, Completion.COMPLETED, Degree.BACHELOR);
        var ongoing = new Education("School", "Informatyka", null, null, Completion.ONGOING, Degree.BACHELOR);
        var conflict = evaluate("Degree required", ongoing, completed);
        assertThat(conflict.skills().unknown()).isOne();
        assertThat(conflict.confirmedIncompatibility()).isFalse();
        assertThat(conflict.findings()).anySatisfy(f -> {
            assertThat(f.reason()).isEqualTo("DEGREE_UNVERIFIED");
            assertThat(f.candidateEntries()).containsExactly(1, 2);
        });
        assertThat(evaluate("Degree required", ongoing).findings()).extracting(Qualification.Finding::reason).contains("DEGREE_ONGOING");
        assertThat(evaluate("Degree preferred", new Course("Bootcamp", null, null, null)).skills().unknown()).isOne();
        var developer = new Employment("Company", "Software Engineer", Collaboration.CONTRACT,
                date("2020-01-01"), date("2022-12-31"), false, null, List.of("Java"));
        assertThat(evaluate("Degree or 3 years of software development experience", developer).skills().supported()).isOne();
        assertThat(evaluate("Degree or equivalent experience", developer).skills().unknown()).isOne();
        var disabled = new Preferences.Experience(null, null, null, null, null, null, Preferences.DegreeSubstitution.EXCLUDE, null);
        var degree = OfferRequirements.extract(job("Backend Developer",
                "Requirements: Degree or 3 years of software development experience")).degrees().getFirst();
        assertThat(Qualification.degree(degree, new ApprovedEvidence(List.of(accepted(developer, true))), List.of(), disabled, AT)
                .reason()).isEqualTo("DEGREE_SUBSTITUTION_DISABLED");
        assertThat(evaluate("3 years of experience with Java", developer).experience().unknown()).isOne();
        assertThat(evaluate("Tytuł inżyniera", completed).skills().unknown()).isOne();
        var engineer = new Education("School", "Inżynier: Informatyka", null, null, Completion.COMPLETED, Degree.BACHELOR);
        assertThat(evaluate("Bachelor of Engineering", engineer).skills().supported()).isOne();
    }

    @Test
    void preservesUnverifiedRolesAndEvidenceForLanguageAlternatives() {
        var java = skill("Java", Context.COMMERCIAL, 60, null);
        var scoped = evaluate("3 years of experience with Java as a frontend developer", java);
        assertThat(scoped.experience().unknown()).isOne();
        var english = new Language("English", Proficiency.A1);
        var option = "English B2 or German B2";
        assertThat(evaluate(option, english).confirmedIncompatibility()).isFalse();
        var both = evaluate(option, english, new Language("German", Proficiency.A2));
        assertThat(both.confirmedIncompatibility()).isTrue();
        assertThat(both.findings().getFirst().candidateEntries()).containsExactly(1, 2);
    }
}
