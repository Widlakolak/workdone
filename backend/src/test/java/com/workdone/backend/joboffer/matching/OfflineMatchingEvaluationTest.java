package com.workdone.backend.joboffer.matching;

import com.workdone.backend.joboffer.eligibility.Eligibility;
import com.workdone.backend.joboffer.eligibility.RequirementEvidence;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;

import static com.workdone.backend.joboffer.matching.OfflineMatchingCorpus.*;
import static com.workdone.backend.joboffer.matching.OfflineMatchingEvaluation.*;
import static org.assertj.core.api.Assertions.*;

class OfflineMatchingEvaluationTest {
    @Test
    void matchesBothQualificationCalibrationReports() throws Exception {
        var run = assess(fixture());
        var quality = report(run, null);
        var diagnostics = OfflineOpportunityDiagnostics.report(run, quality);
        assertThat(reportHash(quality)).isEqualTo("645134f0886895ec759ee91f7f74abbad6db20f8eef141edd53f8038a50e8bd8");
        assertThat(reportHash(diagnostics)).isEqualTo("f2743dbd96d3b0af2a67cbf56f62cfd28ca22a6a48a422289534a1c7aadb42f4");
    }

    private static String reportHash(Object report) throws Exception {
        var json = JSON.writerWithDefaultPrettyPrinter().writeValueAsString(report).replace("\r\n", "\n");
        var sha256 = MessageDigest.getInstance("SHA-256");
        return HexFormat.of().formatHex(sha256.digest(json.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void distinguishesHardConstraintsFromUncertainty() throws Exception {
        var mode = evaluate(fixture()).structured();
        for (var pair : List.of(List.of("geo-us", "SCOPE_EXCLUDED"), List.of("hybrid-over", "OFFICE_DAYS_EXCEEDED"),
                List.of("contract", "CONTRACT_EXCLUDED"), List.of("pay-low", "SALARY_BELOW_MINIMUM"),
                List.of("language-level", "LANGUAGE_LEVEL_INCOMPATIBLE"))) {
            var row = row(mode, pair.getFirst());
            assertThat(row.engineEligibility()).as(row.id()).isEqualTo(Eligibility.Outcome.EXCLUDED);
            assertThat(row.reasonCodes()).contains(pair.getLast());
            assertThat(row.recommendationComputed()).isFalse();
            assertThat(row.reportable()).isFalse();
        }
        for (var pair : List.of(List.of("partial", "MODE_UNKNOWN"), List.of("scope-conflict", "SCOPE_CONFLICT"),
                List.of("pay-crosses", "SALARY_RANGE_CROSSES_MINIMUM"), List.of("pay-fx", "SALARY_RATE_UNAVAILABLE"),
                List.of("mandatory-unknown", "SKILL_UNKNOWN"))) {
            var row = row(mode, pair.getFirst());
            assertThat(row.engineEligibility()).as(row.id()).isEqualTo(Eligibility.Outcome.REVIEW_REQUIRED);
            assertThat(row.reasonCodes()).contains(pair.getLast());
            assertThat(row.recommendationComputed()).isTrue();
        }
        assertThat(mode.overall().wrongHardExclusions().numerator()).isZero();
        assertThat(mode.overall().wrongHardExclusions().denominator()).isPositive();
    }

    @Test
    void honorsAlternativesAndSeparatesCommercialAndProjectEvidence() throws Exception {
        var entry = fixture().stream().filter(e -> e.id().equals("syn-java-en")).findFirst().orElseThrow();
        var result = new AssessmentEngine().evaluate(entry.offer(), OfflineMatchingScenario.STRUCTURED);
        assertThat(result.requirements().skills())
                .anySatisfy(skill -> {
                    assertThat(skill.alternatives()).containsExactlyInAnyOrder("KOTLIN", "JAVA");
                    assertThat(skill.strength()).isEqualTo(RequirementEvidence.Strength.REQUIRED);
                }).anySatisfy(skill -> {
                    assertThat(skill.alternatives()).containsExactly("REDIS");
                    assertThat(skill.strength()).isEqualTo(RequirementEvidence.Strength.PREFERRED);
                });
        assertThat(result.primary().qualification().mandatoryUncertainty()).isTrue();
        assertThat(result.primary().qualification().findings()).anySatisfy(finding -> {
            assertThat(finding.reason()).isEqualTo("TECHNOLOGY_DURATION_UNVERIFIED");
            assertThat(finding.minimumMonths()).isNull();
            assertThat(finding.maximumMonths()).isEqualTo(48);
        });

        var mode = evaluate(fixture()).structured();
        assertThat(row(mode, "qa-project").reasonCodes()).contains("SKILL_PRACTICAL", "EXPERIENCE_MET");
        assertThat(row(mode, "qa-commercial").reasonCodes()).contains("EXPERIENCE_UNKNOWN", "COMMERCIAL_CONTEXT_MISSING");
        assertThat(row(mode, "integration-pl").reportable()).isTrue();
    }

    @Test
    void attributesLossesAndKeepsTopKStable() throws Exception {
        var fixture = fixture();
        var report = report(fixture, null);
        assertThat(JSON.writeValueAsBytes(report(fixture.reversed(), null))).isEqualTo(JSON.writeValueAsBytes(report));
        var mode = report.synthetic().structured();
        var javaEn = row(mode, "java-en");
        var javaPl = row(mode, "java-pl");
        var engine = new AssessmentEngine();
        assertThat(fixture.stream().filter(e -> List.of(javaEn.id(), javaPl.id()).contains(e.id()))
                .map(e -> engine.evaluate(e.offer(), OfflineMatchingScenario.STRUCTURED).primary().priorityScore())
                .distinct()).hasSize(1);
        assertThat(mode.topK()).containsSubsequence(javaEn.id(), javaPl.id());
        assertThat(row(mode, "ai-plan-limit").planning()).isEqualTo(Planning.REQUEST_OMITTED);
        assertThat(row(mode, "integration-en").planning()).isEqualTo(Planning.NO_QUERY_HIT);
        assertThat(row(mode, "project-pl").firstOmission()).isEqualTo(Omission.PROFILE_APPLICABILITY);
        assertThat(row(mode, "qa-project").firstOmission()).isEqualTo(Omission.ROUTING);
        assertThat(row(mode, "qa-project").recommendationComputed()).isTrue();
        assertThat(mode.rows()).anySatisfy(row -> {
            assertThat(row.firstOmission()).isEqualTo(Omission.REPORT_LIMIT);
            assertThat(row.reportable()).isTrue();
            assertThat(row.reportPosition()).isNull();
        });
        var legacy = report.synthetic().legacyEmployment();
        assertThat(row(legacy, "java-only").firstOmission()).isEqualTo(Omission.QUALIFICATION);
        var common = report.synthetic().commonPlannedEmployment();
        assertThat(common.ids()).contains(javaEn.id(), javaPl.id()).doesNotContain("syn-project-en", "syn-integration-pl");
        assertThat(common.legacy().wrongHardExclusions()).isNull();
        assertThat(report.local().status()).isEqualTo("NO_REAL_OFFER_MEASUREMENT");
    }

    @Test
    void handlesEmptyAndUnjudgedDenominators() {
        var empty = evaluate(List.of());
        assertThat(empty.structured().overall().precisionAtK()).isEqualTo(Fraction.of(0, 0));
        assertThat(empty.structured().overall().evidenceCoverage().meanPercent()).isNull();
        assertThat(empty.commonPlannedEmployment().status()).isEqualTo("NOT_COMPARABLE");
        assertThat(empty.commonPlannedEmployment().structured()).isNull();
        assertThat(new Labels(EligibilityLabel.REVIEW, Usefulness.RELEVANT, Reason.FX_UNAVAILABLE).judged()).isFalse();
    }

    @Test
    void requiresAnonymizationApprovalAndKeepsInputTextOutOfReport() throws Exception {
        var marker = "PRIVATE-NOT-IN-REPORT";
        var entry = new Entry("obs-0001", Language.EN, Kind.EMPLOYMENT, Role.JAVA, Completeness.PARTIAL,
                new Labels(EligibilityLabel.REVIEW, Usefulness.REVIEW, Reason.MISSING_DETAILS),
                "Backend Developer", marker, null, null, null, null, null, List.of(Query.JAVA));
        var rejected = JSON.writeValueAsBytes(new Corpus(SCHEMA, false, List.of(entry)));
        assertThatIllegalArgumentException().isThrownBy(() -> parse(rejected, true));
        var accepted = JSON.writeValueAsBytes(new Corpus(SCHEMA, true, List.of(entry)));
        var output = JSON.writeValueAsString(report(List.of(), parse(accepted, true)));
        assertThat(output).contains("obs-0001", "MEASURED").doesNotContain(marker, "Backend Developer");
        var duplicate = JSON.writeValueAsBytes(new Corpus(SCHEMA, true, List.of(entry, entry)));
        assertThatIllegalArgumentException().isThrownBy(() -> parse(duplicate, true));
    }

    private static Row row(Mode mode, String suffix) {
        return mode.rows().stream().filter(row -> row.id().equals("syn-" + suffix)).findFirst().orElseThrow();
    }
}
