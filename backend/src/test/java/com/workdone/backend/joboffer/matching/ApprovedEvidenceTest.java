package com.workdone.backend.joboffer.matching;

import com.workdone.backend.profile.domain.CandidateReview;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.LocalDate;
import java.util.List;

import static com.workdone.backend.joboffer.eligibility.RequirementEvidence.ExperienceKind.*;
import static com.workdone.backend.joboffer.matching.ApprovedEvidence.RoleSource.TRANSFER;
import static com.workdone.backend.joboffer.matching.AssessmentEngineTest.*;
import static com.workdone.backend.joboffer.matching.MatchingVocabulary.Role.*;
import static com.workdone.backend.profile.domain.CandidateFact.*;
import static org.assertj.core.api.Assertions.*;

class ApprovedEvidenceTest {
    private static final LocalDate AT = LocalDate.of(2026, 12, 1);

    @Test
    void keepsOriginalEntryNumbersAndNeverUsesRejectedProjectsOrProposals() {
        var entry = accepted(new Project("Example", "REST API", List.of(), List.of("Java", "Spring Boot", "PostgreSQL"), null), false);
        var rejected = new Project("Other", "Automated API tests", List.of(), List.of("Playwright"), null);
        var approved = new ApprovedEvidence(List.of(
                new CandidateReview.Entry(rejected, entry.evidence(), CandidateReview.Decision.PROPOSED),
                new CandidateReview.Entry(rejected, entry.evidence(), CandidateReview.Decision.REJECTED), entry));
        assertThat(approved.roles()).contains(new ApprovedEvidence.RoleEvidence(BACKEND_DEVELOPER, ApprovedEvidence.RoleSource.PROJECT, 3))
                .allMatch(r -> r.entry() == 3 && r.source() == ApprovedEvidence.RoleSource.PROJECT);
        assertThat(approved.skills()).extracting(ApprovedEvidence.Skill::technology)
                .containsExactlyInAnyOrder("JAVA", "SPRING_BOOT", "POSTGRESQL");
        assertThat(approved.transfers()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"Docker and CI/CD", "Python", "Using an LLM", "Planned implementation of REST API",
            "Nie tworzyłem aplikacji", "Tested backend and frontend", "Configured a Docker image"})
    void doesNotInferAJobFromTheNameOrStack(String task) {
        var project = new Project("Backend Developer", task, List.of(),
                List.of("Java", "Spring Boot", "React", "Python", "Docker", "CI/CD", "LLM"), null);
        var evidence = new ApprovedEvidence(List.of(accepted(project, true)));
        assertThat(evidence.roles()).isEmpty();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "Technical Support | Testowanie API i diagnostyka błędów | QA_TESTER",
            "Technical Support | Obsługa integracji API | INTEGRATION_SPECIALIST",
            "Customization Specialist | Konfiguracja i wdrożenia systemów ERP | IMPLEMENTATION_SPECIALIST",
            "Consultant | Analiza danych i raportowanie w SQL | DATA_ANALYST",
            "Consultant | Automatyzacja przetwarzania danych | AUTOMATION_SPECIALIST",
            "Consultant | Implementacja usług backendowych | SOFTWARE_DEVELOPER"
    })
    void derivesTransfersFromWorkPerformed(String title, String task, MatchingVocabulary.Role role) {
        var evidence = new ApprovedEvidence(List.of(accepted(new Employment("Example", title, Collaboration.EMPLOYMENT,
                null, null, null, List.of(task), List.of()), true)));
        assertThat(evidence.roles()).contains(new ApprovedEvidence.RoleEvidence(role, TRANSFER, 1));
    }

    @Test
    void keepsIncompleteSignalsInDifferentFactsSeparate() {
        var job = new Employment("Example", "Technical Support", Collaboration.CONTRACT, null, null, null,
                List.of("SQL reporting", "API testing", "System configuration"), List.of("SQL"));
        var project = new Project("Example", "Data analysis", List.of("Deployment"), List.of("Python"), null);
        var evidence = new ApprovedEvidence(List.of(accepted(job, true), accepted(project, false),
                accepted(new Skill("API testing", List.of(), SkillCategory.METHOD, Context.SELF_REPORTED, null, "none"), false)));
        assertThat(evidence.roles()).extracting(ApprovedEvidence.RoleEvidence::role)
                .containsExactlyInAnyOrder(TECHNICAL_SUPPORT, QA_TESTER);
        assertThat(evidence.transfers()).allMatch(tag -> tag.entry() == 1);
    }

    @Test
    void differentiatesDocumentedEmploymentInternshipAndOwnerClaims() {
        var evidence = new ApprovedEvidence(List.of(
                accepted(new Employment("A", "Analyst", Collaboration.EMPLOYMENT, null, null, null, null, List.of("SQL")), true),
                accepted(new Employment("B", "Analyst", Collaboration.INTERNSHIP, null, null, null, null, List.of("SQL")), true),
                accepted(new Employment("C", "Analyst", Collaboration.CONTRACT, null, null, null, null, List.of("SQL")), false),
                accepted(new Skill("SQL", null, SkillCategory.DATABASE, Context.COMMERCIAL, null, null), false),
                accepted(new Project("D", null, null, List.of("SQL"), null), true),
                accepted(new Education("School", "SQL", null, null, Completion.INCOMPLETE), true),
                accepted(new Course("SQL", null, date("2015-01-01"), null), true),
                accepted(new Skill("SQL", null, SkillCategory.DATABASE, Context.UNKNOWN, null, null), false),
                accepted(new Skill("SQL", null, SkillCategory.DATABASE, Context.SELF_REPORTED, null, "brak"), false)));
        assertThat(evidence.skills()).extracting(s -> s.context().name()).containsExactly(
                "COMMERCIAL", "PROFESSIONAL", "PROFESSIONAL", "SELF_REPORTED", "PRACTICAL",
                "EDUCATIONAL", "COURSE", "UNKNOWN", "NEGATIVE");
    }

    @Test
    void neverInventsProjectMonthsFromCourseOrEmploymentDates() {
        var facts = new ApprovedEvidence(List.of(
                accepted(new Course("Java", null, date("2015-01-01"), null), true),
                accepted(new Project("P", "Built REST API", null, List.of("Java"), "https://example.test/repo"), true),
                accepted(new Skill("Java", null, SkillCategory.LANGUAGE, Context.SELF_REPORTED, 60, null), false)));
        for (var kind : List.of(COMMERCIAL, PROFESSIONAL, PROJECT, UNSPECIFIED)) {
            var duration = facts.duration(List.of("JAVA"), List.of(BACKEND_DEVELOPER), kind, AT);
            assertThat(duration.minimum()).isNull();
            assertThat(duration.maximum()).isNull();
        }
    }

    @Test
    void doesNotInferAnExactReleaseFromAnAmbiguousLabel() {
        var evidence = new ApprovedEvidence(List.of(
                accepted(new Skill("Java 8/11/17", null, SkillCategory.LANGUAGE, Context.COMMERCIAL, 30, null), true),
                accepted(new Skill("JDK 21+", null, SkillCategory.LANGUAGE, Context.COMMERCIAL, 12, null), true)));
        assertThat(evidence.evidenceFor("JAVA_8")).isEmpty();
        assertThat(evidence.evidenceFor("JAVA_21")).isEmpty();
    }

    @Test
    void usesTheWeakestRequiredTechnologyAndNeverAddsRepeatedMonths() {
        var evidence = new ApprovedEvidence(List.of(
                accepted(new Skill("Java 17", null, SkillCategory.LANGUAGE, Context.COMMERCIAL, 30, null), true),
                accepted(new Skill("Java", null, SkillCategory.LANGUAGE, Context.COMMERCIAL, 36, null), true),
                accepted(new Skill("Spring Boot", null, SkillCategory.FRAMEWORK, Context.COMMERCIAL, 9, null), true),
                accepted(new Skill("Spring Boot", null, SkillCategory.FRAMEWORK, Context.PERSONAL_PROJECT, 42, null), true)));
        assertThat(evidence.duration(List.of("JAVA", "SPRING_BOOT"), List.of(), COMMERCIAL, AT))
                .isEqualTo(new ApprovedEvidence.Duration(9, 9, List.of(2, 3)));
        assertThat(evidence.duration(List.of("JAVA", "REACT"), List.of(), PROFESSIONAL, AT).minimum()).isNull();
        assertThat(evidence.duration(List.of("JAVA_17"), List.of(), COMMERCIAL, AT).minimum()).isEqualTo(30);
        assertThat(evidence.duration(List.of("JAVA_21"), List.of(), COMMERCIAL, AT).minimum()).isNull();
        assertThat(evidence.duration(List.of("SPRING_BOOT"), List.of(),
                PROJECT, AT).minimum()).isEqualTo(42);
    }

    @Test
    void clipsTheUnionAtEvaluationTimeAndDoesNotInflateExplicitUsage() {
        var first = new Employment("A", "Backend Developer", Collaboration.EMPLOYMENT,
                new DateValue("2024-01", Precision.MONTH), date("2025-12-31"), false, null, List.of("Java"));
        var ongoing = new Employment("B", "Backend Developer", Collaboration.CONTRACT,
                date("2025-01-01"), null, true, null, List.of("Java"));
        var evidence = new ApprovedEvidence(List.of(accepted(first, true), accepted(ongoing, true),
                accepted(new Skill("Java", null, SkillCategory.LANGUAGE, Context.COMMERCIAL, 10, null), true)));
        assertThat(evidence.duration(List.of(), List.of(BACKEND_DEVELOPER), PROFESSIONAL, AT))
                .isEqualTo(new ApprovedEvidence.Duration(34, 35, List.of(1, 2)));
        assertThat(evidence.duration(List.of("JAVA"), List.of(), COMMERCIAL, AT))
                .isEqualTo(new ApprovedEvidence.Duration(10, 35, List.of(1, 2, 3)));
    }

    @Test
    void restrictsTechnologyExposureToMatchingWorkAndMergesSixSharedMonths() {
        var facts = new java.util.ArrayList<CandidateReview.Entry>();
        for (String[] row : List.of(new String[]{"Backend Developer", "2020-01-01", "2021-06-30"},
                new String[]{"Backend Developer", "2021-01-01", "2021-12-31"},
                new String[]{"Data Analyst", "2022-01-01", "2022-12-31"},
                new String[]{"Backend Developer", "2030-01-01", "2032-12-31"}))
            facts.add(accepted(new Employment("Example", row[0], Collaboration.EMPLOYMENT,
                    date(row[1]), date(row[2]), false, null, List.of("Java")), true));
        var evidence = new ApprovedEvidence(facts);
        assertThat(evidence.duration(List.of(), List.of(BACKEND_DEVELOPER), PROFESSIONAL, AT))
                .isEqualTo(new ApprovedEvidence.Duration(24, 24, List.of(1, 2)));
        assertThat(evidence.duration(List.of("JAVA"), List.of(BACKEND_DEVELOPER), PROFESSIONAL, AT))
                .isEqualTo(new ApprovedEvidence.Duration(null, 24, List.of(1, 2)));
    }
}
