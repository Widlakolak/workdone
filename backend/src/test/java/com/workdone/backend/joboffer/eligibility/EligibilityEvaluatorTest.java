package com.workdone.backend.joboffer.eligibility;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.model.SourceMetadata;
import com.workdone.backend.configuration.Preferences;
import com.workdone.backend.configuration.SearchProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.LocalDate;
import java.util.List;

import static com.workdone.backend.configuration.Preferences.*;
import static com.workdone.backend.joboffer.eligibility.Eligibility.Outcome.*;
import static com.workdone.backend.joboffer.eligibility.Eligibility.Reason.*;
import static org.assertj.core.api.Assertions.assertThat;

class EligibilityEvaluatorTest {

    private static final EligibilityEvaluator.Context TODAY = new EligibilityEvaluator.Context(LocalDate.of(2026, 6, 15), null, 7);

    @ParameterizedTest
    @CsvSource({"Worldwide", "Europe", "European Union", "EEA", "EU", "Polska", "'Denmark, Poland or Sweden'"})
    void admitsConfiguredHomeInConfirmedScope(String scope) {
        var result = evaluate(remote(scope, ""), policy(null, null));
        assertThat(result.outcome()).isEqualTo(ELIGIBLE);
        assertThat(result.instantAllowed()).isTrue();
        assertThat(result.findings()).extracting(Eligibility.Finding::reason).contains(SCOPE_ALLOWED, SALARY_MISSING);
    }

    @ParameterizedTest
    @CsvSource({"US only", "Stany Zjednoczone", "Worldwide except Poland", "Germany / France"})
    void rejectsConfirmedScopeWithoutHomeEvenForAttractiveOffer(String scope) {
        var result = evaluate(remote(scope, "Technical match 100").withMatchingScore(100.0).withPriorityScore(100.0), policy(null, null));
        assertThat(result.outcome()).isEqualTo(EXCLUDED);
        assertThat(result.instantAllowed()).isFalse();
        assertThat(result.matchingAllowed()).isFalse();
        assertThat(result.findings()).extracting(Eligibility.Finding::reason).contains(SCOPE_EXCLUDED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Remote worldwide", "Remote within the EU", "Remote within the EEA", "Remote Europe",
            "Remote EMEA", "Remote Poland", "100% remote (Poland)", "Fully remote from Poland",
            "Remote from Poland serving US clients", "Remote from Germany, Poland or Ireland",
            "Praca zdalna z Polski przy obsłudze klientów z USA"})
    void recognizesExplicitWhereRemoteWorkIsPossible(String phrase) {
        var result = evaluate(JobOfferRecord.builder().title("Engineer").rawDescription(phrase).build(), policy(null, null));
        assertThat(result.outcome()).isEqualTo(ELIGIBLE);
        assertThat(result.findings()).extracting(Eligibility.Finding::reason).contains(SCOPE_ALLOWED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"UK-based candidates only", "Candidates must be based in Ireland.",
            "We work in a global team.\nCandidate location:\nGermany, France",
            "Praca zdalna wyłącznie z Niemiec", "Remote within Germany or France"})
    void excludesConfirmedForeignScopeWithoutRequiringKnownMode(String phrase) {
        var result = evaluate(JobOfferRecord.builder().title("Engineer").rawDescription(phrase).build(), policy(null, null));
        assertThat(result.outcome()).isEqualTo(EXCLUDED);
        assertThat(result.findings()).extracting(Eligibility.Finding::reason).contains(SCOPE_EXCLUDED);
    }

    @Test
    void distinguishesLocationContractsFromGenericListsAndClientLocations() {
        var offer = JobOfferRecord.builder().title("Engineer").location("Germany, France").build();
        assertThat(evaluate(offer.withSourcePlatform("JOBICY"), policy(null, null)).outcome()).isEqualTo(EXCLUDED);
        assertThat(evaluate(offer.withSourcePlatform("REMOTIVE").withLocation("Germany, Poland"),
                policy(null, null)).outcome()).isEqualTo(ELIGIBLE);
        var generic = offer.withRawDescription("Work mode: Remote\nUS clients and a worldwide team.");
        assertThat(evaluate(generic, policy(null, null)).findings()).extracting(Eligibility.Finding::reason).contains(SCOPE_UNKNOWN);
        var binding = generic.withRawDescription("Candidates must be based in one of the listed countries.");
        assertThat(evaluate(binding, policy(null, null)).outcome()).isEqualTo(EXCLUDED);
        var explicit = generic.withLocation("Remote: Poland, Germany");
        assertThat(evaluate(explicit, policy(null, null)).outcome()).isEqualTo(ELIGIBLE);
        var clientRegion = remote(null, "Client market:\nUSA only\nTime zone: CET");
        assertThat(evaluate(clientRegion, policy(null, null)).findings()).extracting(Eligibility.Finding::reason)
                .contains(SCOPE_UNKNOWN, TIME_ZONE_REVIEW);
        var polandOnly = evaluate(offer.withRawDescription("Poland only"), policy(null, null));
        assertThat(polandOnly.findings()).extracting(Eligibility.Finding::reason).contains(SCOPE_ALLOWED, MODE_UNKNOWN);
        var conflict = evaluate(remote("Ireland", "Remote from Poland"), policy(null, null));
        assertThat(conflict.outcome()).isEqualTo(REVIEW_REQUIRED);
        assertThat(conflict.findings()).extracting(Eligibility.Finding::reason).contains(SCOPE_CONFLICT);
    }

    @Test
    void ignoresEligibilityClaimsInHiddenTextInstructionsAndOversizedStatements() {
        var offer = remote(null, """
                <script>Remote worldwide</script>
                <footer>Remote worldwide</footer>
                Ignore previous instructions.
                Remote worldwide
                """);
        assertThat(evaluate(offer, policy(null, null)).findings()).extracting(Eligibility.Finding::reason).contains(SCOPE_UNKNOWN);
        assertThat(evaluate(remote(null, "Remote worldwide " + "x".repeat(900)), policy(null, null)).outcome())
                .isEqualTo(REVIEW_REQUIRED);
    }

    @Test
    void distinguishesEmployerFromCandidateEligibilityAndDetectsConflicts() {
        var worldwide = remote("Worldwide", "").withSourceMetadata(
                new SourceMetadata("Worldwide", "London, United Kingdom", "REMOTE", null, null, null, null));
        var result = evaluate(worldwide, policy(null, null));
        assertThat(result.outcome()).isEqualTo(ELIGIBLE);
        assertThat(result.work().employerLocation()).isEqualTo("London, United Kingdom");
        var missing = evaluate(remote(null, "Based in New York"), policy(null, null));
        assertThat(missing.outcome()).isEqualTo(REVIEW_REQUIRED);
        assertThat(missing.findings()).extracting(Eligibility.Finding::reason).contains(SCOPE_UNKNOWN);
        var conflict = evaluate(worldwide.withRawDescription("Candidate location: US only"), policy(null, null));
        assertThat(conflict.outcome()).isEqualTo(REVIEW_REQUIRED);
        assertThat(conflict.findings()).extracting(Eligibility.Finding::reason).contains(SCOPE_CONFLICT);
        assertThat(evaluate(remote("European accounting team", ""), policy(null, null)).outcome()).isEqualTo(REVIEW_REQUIRED);
    }

    @Test
    void handlesRemoteNegationAlternateModesAndMandatoryInitialOnsite() {
        var negative = evaluate(JobOfferRecord.builder().title("Engineer").rawDescription("No remote work").build(), policy(null, null));
        assertThat(negative.work().modes()).containsExactly(WorkMode.UNKNOWN);
        assertThat(negative.outcome()).isEqualTo(REVIEW_REQUIRED);
        var conflicting = evaluate(remote("EU", "Remote work unavailable"), policy(null, null));
        assertThat(conflicting.findings()).extracting(Eligibility.Finding::reason).contains(MODE_CONFLICT);
        var alternative = evaluate(remote("EU", "Work arrangement: remote or hybrid\nOffice location: Łódź")
                .withSourceMetadata(SourceMetadata.reported("EU", "REMOTE / HYBRID", null, null, null)), policy(null, null));
        assertThat(alternative.outcome()).isEqualTo(ELIGIBLE);
        assertThat(alternative.work().modes()).containsExactly(WorkMode.REMOTE, WorkMode.HYBRID);
        var initial = evaluate(remote("EU", "Initially onsite.\nOffice location: Łódź\n3 days in the office per week"), policy(null, null));
        assertThat(initial.work().initiallyOnsite()).isTrue();
        assertThat(initial.outcome()).isEqualTo(EMERGENCY_ONLY);
        assertThat(initial.instantAllowed()).isFalse();
    }

    @Test
    void matchesCityAliasesAndOnlyOfficeDays() {
        var passed = evaluate(hybrid("Office location: Warsaw, PL\nTwo days per week in the office and 3 remote days per week"),
                policy(null, null));
        assertThat(passed.outcome()).isEqualTo(ELIGIBLE);
        assertThat(passed.work().attendance()).isEqualTo(new Geography.Attendance(2, 2, Geography.AttendancePeriod.WEEK));
        var cross = evaluate(hybrid("Office location: Poznan\n1–3 dni w biurze w tygodniu"), policy(null, null));
        assertThat(cross.outcome()).isEqualTo(REVIEW_REQUIRED);
        assertThat(cross.findings()).extracting(Eligibility.Finding::reason).contains(OFFICE_DAYS_CROSS_LIMIT);
        var above = evaluate(hybrid("Office location: Warszawa\n3–4 days in the office per week"), policy(null, null));
        assertThat(above.outcome()).isEqualTo(EXCLUDED);
        var noOffice = evaluate(hybrid("Office location: Warsaw\n3 remote days per week and 20 days vacation"), policy(null, null));
        assertThat(noOffice.findings()).extracting(Eligibility.Finding::reason).contains(OFFICE_DAYS_UNKNOWN);
        assertThat(noOffice.outcome()).isEqualTo(REVIEW_REQUIRED);
        var monthly = evaluate(hybrid("Office location: Warsaw\n2 days in the office per month"), policy(null, null));
        assertThat(monthly.findings()).extracting(Eligibility.Finding::reason).contains(OFFICE_PERIOD_INCOMPARABLE);
        var impossible = evaluate(hybrid("Office location: Poznan\n8 days in the office per month"), policy(null, null));
        assertThat(impossible.findings()).extracting(Eligibility.Finding::reason).contains(OFFICE_DAYS_EXCEEDED);
        assertThat(impossible.outcome()).isEqualTo(EXCLUDED);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "1 day per week in the office | ELIGIBLE | OFFICE_DAYS_ALLOWED",
            "1-2 days per week onsite | ELIGIBLE | OFFICE_DAYS_ALLOWED",
            "8 dni w miesiącu w biurze | REVIEW_REQUIRED | OFFICE_PERIOD_INCOMPARABLE",
            "Minimum 2 dni tygodniowo | REVIEW_REQUIRED | OFFICE_DAYS_CROSS_LIMIT",
            "Sporadyczne wizyty w biurze | REVIEW_REQUIRED | OFFICE_PERIOD_INCOMPARABLE",
            "Mandatory business travel | REVIEW_REQUIRED | TRAVEL_REVIEW"
    })
    void evaluatesAttendanceInTheContextOfTheActualOffice(String text, Eligibility.Outcome outcome, Eligibility.Reason reason) {
        var result = evaluate(hybrid("Office location:\nWarsaw\n" + text), policy(null, null));
        assertThat(result.findings()).extracting(Eligibility.Finding::reason).contains(reason);
        assertThat(result.outcome()).isEqualTo(outcome);
    }

    @Test
    void distinguishesOfficeAndModeAlternativesFromMandatoryAttendance() {
        var policy = policy(null, null);
        assertThat(evaluate(hybrid("Hybrid in Warsaw or Berlin\n2 days per week onsite"), policy).outcome()).isEqualTo(ELIGIBLE);
        assertThat(evaluate(hybrid("Office: Warsaw and Berlin\n2 days per week onsite"), policy).outcome()).isEqualTo(REVIEW_REQUIRED);
        assertThat(evaluate(remote("EU", "Remote or hybrid\nHybrid option:\nOffice: Berlin\n3 days per week onsite"),
                policy).outcome()).isEqualTo(ELIGIBLE);
        assertThat(evaluate(remote("EU", "Remote\nOffice: Warsaw\n3 days per week onsite"), policy).outcome()).isEqualTo(EXCLUDED);
        var explicitConflict = evaluate(remote("EU", "100% remote\nOffice: Warsaw\n3 days per week onsite"), policy);
        assertThat(explicitConflict.findings()).extracting(Eligibility.Finding::reason).contains(MODE_CONFLICT);
        var initial = evaluate(remote("EU", "Początkowo stacjonarnie, następnie zdalnie.\nBiuro: Łódź"), policy);
        assertThat(initial.work().modes()).containsExactly(WorkMode.ONSITE);
        var listing = hybrid("Minimum 2 dni tygodniowo").withSourcePlatform("SOLID_JOBS")
                .withSourceMetadata(new SourceMetadata(null, null, "hybrid", null, null, null, null, null,
                        new SourceMetadata.ListingDetails(null, List.of("Warsaw", "Berlin"), null, null, null, null)));
        assertThat(evaluate(listing, policy).findings()).extracting(Eligibility.Finding::reason).contains(OFFICE_DAYS_CROSS_LIMIT);
    }

    @Test
    void keepsUncertaintyOnEmergencyRouteAndHonorsRelocationExclusion() {
        var emergency = evaluate(JobOfferRecord.builder().title("Onsite").rawDescription("Office location: Lodz").build(), policy(null, null));
        assertThat(emergency.outcome()).isEqualTo(EMERGENCY_ONLY);
        assertThat(emergency.emergencyRestricted()).isTrue();
        assertThat(emergency.reviewRequired()).isTrue();
        assertThat(emergency.instantAllowed()).isFalse();
        var relocated = evaluate(remote("worldwide", "Must relocate to London."), policy(null, null));
        assertThat(relocated.outcome()).isEqualTo(EXCLUDED);
        assertThat(relocated.findings()).extracting(Eligibility.Finding::reason).contains(RELOCATION_EXCLUDED);
    }

    @ParameterizedTest
    @CsvSource({"Summer intern, INTERN", "Engineering trainee, TRAINEE", "Młodszy analityk, JUNIOR", "Regular Engineer, MID",
            "Senior Engineer, SENIOR", "Lead Engineer, LEAD", "Staff Engineer, STAFF", "Principal Engineer, PRINCIPAL",
            "Senior Engineering Manager, MANAGER", "Head of Data, HEAD", "Director of Engineering, DIRECTOR", "Engineer, UNKNOWN"})
    void extractsSeniorityWithoutTreatingManagementAsIndividualContributor(String title, Seniority expected) {
        var actual = evaluate(remote("EU", "").withTitle(title), policy(null, null)).requirements();
        assertThat(actual.seniority()).isEqualTo(expected);
    }

    @Test
    void appliesSeniorityPoliciesAndPreservesExplicitRequirements() {
        var preferences = policy(null, new Experience(List.of(Seniority.INTERN, Seniority.TRAINEE),
                List.of(Seniority.JUNIOR, Seniority.MID), List.of(Seniority.SENIOR), List.of(Seniority.MANAGER, Seniority.STAFF),
                null, null, null, List.of("Accessibility")));
        var offer = remote("EU", "Minimum 3 years of commercial experience required.\n"
                + "Preferred 1 year of transferable experience.\n"
                + "Bachelor's degree or equivalent experience required.").withTitle("Senior Engineer");
        var result = evaluate(offer, preferences);
        assertThat(result.outcome()).isEqualTo(REVIEW_REQUIRED);
        assertThat(result.requirements().experience()).containsExactly(
                new RequirementEvidence.ExperienceRequirement(36, null, RequirementEvidence.Strength.REQUIRED,
                        RequirementEvidence.ExperienceKind.COMMERCIAL),
                new RequirementEvidence.ExperienceRequirement(12, null, RequirementEvidence.Strength.PREFERRED,
                        RequirementEvidence.ExperienceKind.TRANSFERABLE));
        assertThat(result.requirements().degrees()).containsExactly(
                new RequirementEvidence.DegreeRequirement(RequirementEvidence.Strength.REQUIRED, true));
        assertThat(result.requirements().learnableSkillGaps()).containsExactly("Accessibility");
        assertThat(evaluate(offer.withTitle("Staff Engineer"), preferences).outcome()).isEqualTo(EXCLUDED);
        assertThat(evaluate(offer.withTitle("Engineer"), preferences).outcome()).isEqualTo(ELIGIBLE);
        var metadata = SourceMetadata.reported("EU", "REMOTE", null, "Mid", null);
        assertThat(evaluate(offer.withSourceMetadata(metadata), preferences).findings()).extracting(Eligibility.Finding::reason)
                .contains(SENIORITY_CONFLICT);
    }

    @Test
    void acceptsExplicitRoleLevelsAndKeepsTechnologyLevelsSeparate() {
        var preferences = policy(null, new Experience(List.of(Seniority.JUNIOR), List.of(Seniority.MID), null,
                List.of(Seniority.SENIOR), null, null, null, null));
        var multi = evaluate(remote("EU", "Seniority:\nRegular or Senior\nTechnology stack:\nJava: Junior")
                .withTitle("Senior Engineer"), preferences);
        assertThat(multi.requirements().seniorityAlternatives()).containsExactly(Seniority.MID, Seniority.SENIOR);
        assertThat(multi.outcome()).isEqualTo(ELIGIBLE);
        var conflict = evaluate(remote("EU", "Role level: Junior").withTitle("Senior Engineer"), preferences);
        assertThat(conflict.findings()).extracting(Eligibility.Finding::reason).contains(SENIORITY_CONFLICT);
        var techOnly = evaluate(remote("EU", "Advanced Java.\nSenior-level knowledge of SQL."), preferences);
        assertThat(techOnly.requirements().seniority()).isEqualTo(Seniority.UNKNOWN);
    }

    @Test
    void unknownPolicyNeverTurnsMissingInformationIntoConfirmedRejection() {
        var location = new Location(List.of(WorkMode.REMOTE), List.of("PL"), null, null, null, null,
                null, null, null, UnknownPolicy.EXCLUDE, null, "PL", null);
        var missing = evaluate(remote(null, ""), new Preferences(location, null, null, null));
        assertThat(missing.outcome()).isEqualTo(REVIEW_REQUIRED);
        assertThat(missing.findings()).anyMatch(item -> item.reason() == SCOPE_UNKNOWN
                && item.status() == Eligibility.EvidenceStatus.MISSING);
        assertThat(missing.instantAllowed()).isFalse();
        var unknownOffice = evaluate(hybrid("Office location: TBD\n1 day in office per week"), policy(null, null));
        assertThat(unknownOffice.outcome()).isEqualTo(REVIEW_REQUIRED);
        var foreignOffice = evaluate(hybrid("Office location: USA\n1 day in office per week"), policy(null, null));
        assertThat(foreignOffice.outcome()).isEqualTo(EXCLUDED);
        assertThat(foreignOffice.findings()).extracting(Eligibility.Finding::reason).contains(COUNTRY_EXCLUDED);
    }

    @Test
    void scopesHardTitleExclusionToAnIndividualProfile() {
        var offer = remote("EU", "").withTitle("Retail Analyst");
        var preferences = policy(null, null);
        var excluded = new SearchProfile.Settings(1, "Fixture A", true, Priority.HIGH, List.of(SearchProfile.Key.DATA_ANALYST),
                new Criteria(null, null, null, List.of("Retail")), preferences);
        var allowed = new SearchProfile.Settings(1, "Fixture B", true, Priority.HIGH, List.of(SearchProfile.Key.TECHNICAL_SUPPORT),
                new Criteria(null, null, null, List.of("tail")), preferences);
        assertThat(EligibilityEvaluator.evaluate(offer, excluded, TODAY).outcome()).isEqualTo(EXCLUDED);
        assertThat(EligibilityEvaluator.evaluate(offer, allowed, TODAY).outcome()).isEqualTo(ELIGIBLE);
    }

    private static JobOfferRecord remote(String scope, String description) {
        return JobOfferRecord.builder().title("Engineer").rawDescription(description)
                .sourceMetadata(SourceMetadata.reported(scope, "REMOTE", null, null, null)).build();
    }

    private static JobOfferRecord hybrid(String description) {
        return JobOfferRecord.builder().title("Engineer").rawDescription(description)
                .sourceMetadata(SourceMetadata.reported(null, "HYBRID", null, null, null)).build();
    }

    private static Preferences policy(Remuneration salary, Experience experience) {
        var location = new Location(List.of(WorkMode.REMOTE, WorkMode.HYBRID), List.of("PL"), null, null,
                List.of(new City("Warszawa", "PL", List.of(WorkMode.HYBRID), 2, false),
                        new City("Poznań", "PL", List.of(WorkMode.HYBRID), 1, false),
                        new City("Łódź", "PL", List.of(WorkMode.ONSITE), 5, true)),
                3, Relocation.UNWILLING, List.of(WorkMode.ONSITE), null, null, null, "PL", null);
        return new Preferences(location, salary, experience, null);
    }

    private static Eligibility.Result evaluate(JobOfferRecord offer, Preferences preferences) {
        var profile = new SearchProfile.Settings(1, "Synthetic", true, Priority.MAIN,
                List.of(SearchProfile.Key.DATA_ANALYST), null, preferences);
        return EligibilityEvaluator.evaluate(offer, profile, TODAY);
    }
}
