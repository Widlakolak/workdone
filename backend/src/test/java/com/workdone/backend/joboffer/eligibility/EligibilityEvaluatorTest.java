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
    @CsvSource({"Worldwide", "EMEA", "Europe", "European Union", "EEA", "EU", "Polska", "'Denmark, Poland or Sweden'"})
    void admitsConfiguredHomeInConfirmedScope(String scope) {
        var result = evaluate(remote(scope, ""), policy(null, null));
        assertThat(result.outcome()).isEqualTo(ELIGIBLE);
        assertThat(result.instantAllowed()).isTrue();
        assertThat(result.findings()).extracting(Eligibility.Finding::reason).contains(SCOPE_ALLOWED, SALARY_MISSING);
    }

    @ParameterizedTest
    @CsvSource({"US only", "Stany Zjednoczone", "Worldwide except Poland", "Europe excluding Poland", "Germany / France"})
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
            "Praca zdalna wyłącznie z Niemiec", "Remote within Germany or France",
            "We are seeking a UK-based Technical Support Engineer.",
            "Location Requirements\nBased in the UK.", "Applicants must reside in Germany.",
            "Kandydat musi mieszkać w Niemczech."})
    void excludesConfirmedForeignScopeWithoutRequiringKnownMode(String phrase) {
        var result = evaluate(JobOfferRecord.builder().title("Engineer").rawDescription(phrase).build(), policy(null, null));
        assertThat(result.outcome()).isEqualTo(EXCLUDED);
        assertThat(result.findings()).extracting(Eligibility.Finding::reason).contains(SCOPE_EXCLUDED);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"UK, Ireland, Spain and Germany | EXCLUDED | SCOPE_EXCLUDED",
            "UK, Poland and Germany | ELIGIBLE | SCOPE_ALLOWED", "UK, other locations | REVIEW_REQUIRED | SCOPE_UNKNOWN",
            " | REVIEW_REQUIRED | SCOPE_UNKNOWN"})
    void resolvesDesignatedCountriesOnlyFromAnExplicitReference(String locations, Eligibility.Outcome outcome, Eligibility.Reason reason) {
        var offer = JobOfferRecord.builder().title("Engineer").location(locations)
                .rawDescription("Our remote-first culture lets you work remotely from one of our designated countries.").build();
        var result = evaluate(offer, policy(null, null));
        assertThat(result.work().modes()).containsExactly(WorkMode.REMOTE);
        assertThat(result.outcome()).isEqualTo(outcome);
        assertThat(result.findings()).extracting(Eligibility.Finding::reason).contains(reason);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "This is a remote opportunity and we would be interested in applications from the UK, Ireland, Spain and Germany.",
            "This is a remote opportunity.\nHeadquarters\nUK only.",
            "This is a remote opportunity.\nClient locations:\nGermany only.\nWe work in a global team.",
            "This is a remote opportunity.\nOur global team\nUK only.",
            "This is a remote opportunity.\nWe are seeking a UK-based Technical Support Engineer or a remote contractor."
    })
    void leavesScopeUnknownForPreferencesHeadquartersAndAmbiguousRoleAlternatives(String description) {
        var offer = JobOfferRecord.builder().title("Engineer").location("UK, Ireland, Spain and Germany")
                .rawDescription(description).build();
        var result = evaluate(offer, policy(null, null));
        assertThat(result.outcome()).isEqualTo(REVIEW_REQUIRED);
        assertThat(result.findings()).extracting(Eligibility.Finding::reason).contains(SCOPE_UNKNOWN).doesNotContain(SCOPE_EXCLUDED);
    }

    @Test
    void remoteListingOfficesAndRemoteModeDoNotEstablishCandidateScope() {
        var offer = JobOfferRecord.builder().title("Engineer").rawDescription("""
                Remote

                Work Model
                100% remote

                Office location
                Warszawa
                centrum
                Łódź
                centrum
                Poznań
                centrum
                """).build();
        var preferences = policy(null, null);
        var plain = evaluate(offer, preferences);
        assertThat(plain.work().modes()).containsExactly(WorkMode.REMOTE);
        assertThat(plain.findings()).extracting(Eligibility.Finding::reason).contains(SCOPE_UNKNOWN);
        var listing = new SourceMetadata.ListingDetails("it", List.of("Warszawa", "Łódź", "Poznań"),
                null, null, null, null);
        var cities = offer.withSourcePlatform("SOLID_JOBS").withSourceMetadata(
                new SourceMetadata(null, null, "REMOTE", null, null, null, null, null, listing));
        assertThat(evaluate(cities, preferences).findings()).extracting(Eligibility.Finding::reason).contains(SCOPE_UNKNOWN);
        var scoped = cities.withSourceMetadata(new SourceMetadata("Poland", null, "REMOTE", null, null, null, null, null, listing));
        assertThat(evaluate(scoped, preferences).outcome()).isEqualTo(ELIGIBLE);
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

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "8 razy w miesiącu w biurze. | VISITS | MONTH | 8 | 8 | OFFICE_UNIT_INCOMPARABLE",
            "2 dni tygodniowo z biura klienta. | DAYS | WEEK | 2 | 2 | OFFICE_DAYS_ALLOWED",
            "Hybrid working - 8 office days per month. | DAYS | MONTH | 8 | 8 | OFFICE_PERIOD_INCOMPARABLE",
            "Regular in-office meetings limited to no more than monthly. | VISITS | MONTH | 0 | 1 | OFFICE_UNIT_INCOMPARABLE"
    })
    void measuresOfficeVisitsAndWorkdaysSeparately(String text, Geography.AttendanceUnit unit, Geography.AttendancePeriod period,
                                                  int lower, int upper, Eligibility.Reason reason) {
        var result = evaluate(hybrid("Office location: Warsaw\n" + text), policy(null, null));
        assertThat(result.work().attendance()).isEqualTo(new Geography.Attendance(lower, upper, period, unit));
        assertThat(result.findings()).extracting(Eligibility.Finding::reason).contains(reason).doesNotContain(OFFICE_DAYS_UNKNOWN);
    }

    @Test
    void identifiesHybridClientOfficeAndDoesNotConvertEightVisitsToDays() {
        var offer = JobOfferRecord.builder().title("Engineer").rawDescription(
                "Świadczenie usług odbywa się w modelu hybrydowym - 8 x w miesiącu z biura klienta w Łodzi.").build();
        var location = new Location(List.of(WorkMode.HYBRID), List.of("PL"), null, null,
                List.of(new City("Łódź", "PL", List.of(WorkMode.HYBRID), 1, false)), 1, null,
                null, null, null, null, "PL", null);
        var result = evaluate(offer, new Preferences(location, null, null, null));
        assertThat(result.work().modes()).containsExactly(WorkMode.HYBRID);
        assertThat(result.work().officeLocation()).isEqualTo("Łodzi");
        assertThat(result.work().attendance()).isEqualTo(new Geography.Attendance(8, 8, Geography.AttendancePeriod.MONTH,
                Geography.AttendanceUnit.VISITS));
        assertThat(result.outcome()).isEqualTo(REVIEW_REQUIRED);
        assertThat(result.findings()).extracting(Eligibility.Finding::reason).contains(OFFICE_UNIT_INCOMPARABLE)
                .doesNotContain(OFFICE_DAYS_EXCEEDED, OFFICE_LOCATION_UNKNOWN);
    }

    @Test
    void remoteFirstMeetingsNeedIndependentEvidenceOfTheOfficeCountry() {
        var body = "Remote-first.\nRegular in-office meetings are mandatory and limited to no more than monthly.";
        var offer = JobOfferRecord.builder().title("UK Support Engineer").location("UK").rawDescription(body).build();
        var preferences = policy(null, null);
        var ambiguous = evaluate(offer, preferences);
        assertThat(ambiguous.work().modes()).containsExactly(WorkMode.REMOTE);
        assertThat(ambiguous.outcome()).isEqualTo(REVIEW_REQUIRED);
        assertThat(ambiguous.findings()).extracting(Eligibility.Finding::reason)
                .contains(OFFICE_LOCATION_UNKNOWN, OFFICE_UNIT_INCOMPARABLE, SCOPE_UNKNOWN).doesNotContain(COUNTRY_EXCLUDED);
        var confirmed = evaluate(offer.withRawDescription(body + "\nOffice location: UK"), preferences);
        assertThat(confirmed.outcome()).isEqualTo(EXCLUDED);
        assertThat(confirmed.findings()).anyMatch(f -> f.reason() == COUNTRY_EXCLUDED && f.status() == Eligibility.EvidenceStatus.CONFIRMED);
        var hybrid = evaluate(offer.withRawDescription("Hybrid working\n8 office days per month."), preferences);
        assertThat(hybrid.findings()).extracting(Eligibility.Finding::reason).contains(OFFICE_LOCATION_UNKNOWN)
                .doesNotContain(COUNTRY_EXCLUDED);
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
        assertThat(initial.work().modes()).containsExactly(WorkMode.REMOTE);
        assertThat(initial.outcome()).isEqualTo(EMERGENCY_ONLY);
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
            "Medior Developer, MID", "Mid-Market Account Executive, UNKNOWN", "Mid Market Account Executive, UNKNOWN",
            "Associate Director, DIRECTOR", "Senior Clinical Research Associate, SENIOR", "Semi-Senior Developer, UNKNOWN",
            "SSR Engineer, UNKNOWN", "Associate Engineer, UNKNOWN", "Młodszego programisty, JUNIOR",
            "Starszej specjalistki, SENIOR", "Senior Engineer, SENIOR", "Lead Engineer, LEAD", "Staff Engineer, STAFF", "Principal Engineer, PRINCIPAL",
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

    @ParameterizedTest
    @CsvSource({"Junior/Mid Developer, Senior, REVIEW_REQUIRED",
            "Junior/Mid Developer, Mid, ELIGIBLE",
            "Mid/Senior Developer, Senior, ELIGIBLE",
            "Junior Developer, Senior, REVIEW_REQUIRED",
            "Junior/Mid Developer, , ELIGIBLE"})
    void broaderDescriptionDoesNotOverrideTitleAndMetadata(String title, String metadata, Eligibility.Outcome expected) {
        var preferences = policy(null, new Experience(List.of(Seniority.JUNIOR, Seniority.MID), null, null,
                List.of(Seniority.SENIOR), null, null, null, null));
        var offer = remote("EU", "Seniority: Junior/Mid/Senior").withTitle(title)
                .withSourceMetadata(SourceMetadata.reported("EU", "REMOTE", null, metadata, null));
        var result = evaluate(offer, preferences);
        assertThat(result.requirements().seniorityConflict()).isEqualTo(expected == REVIEW_REQUIRED);
        assertThat(result.outcome()).isEqualTo(expected);
        if (expected == REVIEW_REQUIRED) assertThat(result.instantAllowed()).isFalse();
    }

    @Test
    void acceptsExplicitRoleLevelsAndKeepsTechnologyLevelsSeparate() {
        var preferences = policy(null, new Experience(List.of(Seniority.JUNIOR), List.of(Seniority.MID), null,
                List.of(Seniority.SENIOR), null, null, null, null));
        var mid = evaluate(remote("EU", "Stanowisko: Mid"), preferences);
        assertThat(mid.requirements().seniority()).isEqualTo(Seniority.MID);
        assertThat(mid.outcome()).isEqualTo(ELIGIBLE);
        var junior = evaluate(remote("EU", "").withTitle("Junior/Mid Developer"), preferences);
        assertThat(junior.requirements().seniorityAlternatives()).containsExactly(Seniority.JUNIOR, Seniority.MID);
        assertThat(junior.outcome()).isEqualTo(ELIGIBLE);
        var multi = evaluate(remote("EU", "Seniority:\nRegular or Senior\nTechnology stack:\nJava: Junior")
                .withTitle("Senior Engineer"), preferences);
        assertThat(multi.requirements().seniorityAlternatives()).containsExactly(Seniority.MID, Seniority.SENIOR);
        assertThat(multi.outcome()).isEqualTo(ELIGIBLE);
        var conflict = evaluate(remote("EU", "Role level: Junior").withTitle("Senior Engineer"), preferences);
        assertThat(conflict.findings()).extracting(Eligibility.Finding::reason).contains(SENIORITY_CONFLICT);
        var contradictory = evaluate(remote("EU", "Stanowisko: Mid/Senior").withTitle("Mid Developer")
                .withSourceMetadata(SourceMetadata.reported("EU", "REMOTE", null, "Senior", null)), preferences);
        assertThat(contradictory.requirements().seniorityConflict()).isTrue();
        var techOnly = evaluate(remote("EU", "Advanced Java.\nSenior-level knowledge of SQL.\nLevel: Medior\nSeniority: Junior proficiency in Python"), preferences);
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

    @Test
    void keepsTravelAndTimeZoneIndependentOfOfficeOptions() {
        var result = evaluate(remote("EU", "Remote or hybrid\nHybrid option: 4 days per week onsite\n"
                + "Business travel required.\nTime zone: CET"), geographyPolicy());
        assertThat(result.findings()).extracting(Eligibility.Finding::reason)
                .contains(TRAVEL_REVIEW, TIME_ZONE_REVIEW).doesNotContain(OFFICE_DAYS_EXCEEDED);
        assertThat(result.instantAllowed()).isFalse();
        var shared = evaluate(remote("EU", "Remote or hybrid\nHybrid option:\nOffice: Warsaw\n"
                + "4 days per week onsite for everyone"), geographyPolicy());
        assertThat(shared.outcome()).isEqualTo(EXCLUDED);
    }

    @Test
    void gmailNfjCardLocationDoesNotConfirmOfficeOrCandidateScope() {
        var lead = remote(null, "").withSourcePlatform("nofluffjobs").withProvenance(JobOfferRecord.Provenance.PROVIDER);
        var remote = evaluate(lead.withLocation("Remote: Poland"), geographyPolicy());
        assertThat(remote.work().candidateLocation()).isNull();
        assertThat(remote.instantAllowed()).isFalse();
        var hybrid = evaluate(lead.withLocation("Warsaw").withRawDescription("2 days in office per week")
                .withSourceMetadata(SourceMetadata.reported(null, "HYBRID", null, null, null)), geographyPolicy());
        assertThat(hybrid.work().officeLocation()).isNull();
        assertThat(hybrid.instantAllowed()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"Poland", "USA", "USA<br>Headquarters: Poland"})
    void wwrHeadquartersCannotResolveCandidateScope(String headquarters) {
        var source = remote(null, "<strong>Headquarters:</strong> " + headquarters).withSourcePlatform("WeWorkRemotely");
        var offer = com.workdone.backend.joboffer.ingestion.rss.WwrMapper.normalize(source, "backend");
        var result = evaluate(offer, policy(null, null));
        assertThat(result.outcome()).isEqualTo(REVIEW_REQUIRED);
        assertThat(Geography.hasCandidateScope(offer)).isFalse();
        if (headquarters.contains("<br>")) assertThat(result.work().employerLocation()).isNull();
        var restricted = offer.withRawDescription(source.rawDescription() + "<br>Candidate location: Germany");
        assertThat(Geography.hasCandidateScope(restricted)).isTrue();
        assertThat(evaluate(restricted, policy(null, null)).outcome()).isEqualTo(EXCLUDED);
    }

    @Test
    void preservesRssHeadquartersWithoutInferringCandidateCountry() {
        var result = evaluate(remote(null, "<p>Headquarters: Germany</p><p>Office: Warsaw</p>")
                .withSourcePlatform("WeWorkRemotely"), geographyPolicy());
        assertThat(result.work().employerLocation()).isEqualTo("Germany");
        assertThat(result.work().officeLocation()).isEqualTo("Warsaw");
        assertThat(result.work().candidateLocation()).isNull();
        assertThat(result.instantAllowed()).isFalse();
    }

    @Test
    void narrowsCandidateRegionWithoutMergingIncompatibleSources() {
        var result = evaluate(remote("Europe", "Candidate location: Poland"), policy(null, null));
        assertThat(result.outcome()).isEqualTo(ELIGIBLE);
        assertThat(result.instantAllowed()).isTrue();
        assertThat(evaluate(remote("Europe", "Candidate location: Germany"), policy(null, null)).outcome()).isEqualTo(EXCLUDED);
        for (String text : List.of("Candidate location: Poland, France", "Remote from Poland, France")) {
            var partial = evaluate(remote("Germany, Poland", text), policy(null, null));
            assertThat(partial.outcome()).isEqualTo(REVIEW_REQUIRED);
            assertThat(partial.instantAllowed()).isFalse();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"REMOTIVE", "JOBICY"})
    void headquartersAreNeitherOfficeNorCandidateScope(String source) {
        var offer = remote(null, "Headquarters: Poland").withLocation("Poland").withSourcePlatform(source)
                .withSourceMetadata(new SourceMetadata(null, "Poland", "REMOTE", null, null, null, null));
        var result = evaluate(offer, policy(null, null));
        assertThat(result.work().candidateLocation()).isNull();
        assertThat(result.work().officeLocation()).isNull();
        assertThat(result.instantAllowed()).isFalse();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "3 days per week in the office | 3 | 3 | ELIGIBLE",
            "4 dni w biurze tygodniowo | 4 | 4 | EXCLUDED",
            "2-4 days in office per week | 2 | 4 | REVIEW_REQUIRED",
            "up to 4 days in office per week | 0 | 4 | REVIEW_REQUIRED",
            "maksymalnie 3 dni tygodniowo | 0 | 3 | ELIGIBLE",
            "do 3 dni w biurze tygodniowo | 0 | 3 | ELIGIBLE",
            "minimum 3 days in office per week | 3 | 7 | REVIEW_REQUIRED",
            "Optional meeting and mandatory 4 days in office per week | 4 | 4 | EXCLUDED",
            "4 days in office per week but meetings are not required | 4 | 4 | EXCLUDED",
            "80% remote / 20% onsite (5 days per week) | 1 | 1 | ELIGIBLE",
            "80/20 office/remote (5-day work week) | 4 | 4 | EXCLUDED"
    })
    void checksWarsawLimit(String text, int min, int max, Eligibility.Outcome outcome) {
        var result = evaluate(hybrid("Office location: Warsaw\n" + text), geographyPolicy());
        assertThat(result.work().attendance()).isEqualTo(new Geography.Attendance(min, max, Geography.AttendancePeriod.WEEK));
        assertThat(result.outcome()).isEqualTo(outcome);
        assertThat(result.instantAllowed()).isEqualTo(outcome == ELIGIBLE);
    }

    private static Preferences geographyPolicy() {
        return new Preferences(new Location(List.of(WorkMode.REMOTE, WorkMode.HYBRID), List.of("PL"), null, null,
                List.of(new City("Warszawa", "PL", List.of(WorkMode.HYBRID), 3, false),
                        new City("Łódź", "PL", List.of(WorkMode.HYBRID), null, false)),
                null, null, null, null, null, null, "PL", null), null, null, null);
    }

    @Test
    void mindboxRatioNeedsDirectionAndTimeBaseEvenWithoutCityLimit() {
        for (String text : List.of("80% remote / 20% onsite", "80/20 (5 days per week)", "")) {
            var result = evaluate(hybrid("Office location: Lodz\n" + text), geographyPolicy());
            assertThat(result.work().attendance()).isNull();
            assertThat(result.outcome()).isEqualTo(REVIEW_REQUIRED);
        }
        var monthly = evaluate(hybrid("Office location: Warsaw\n80% remote, 20% onsite (20 working days per month)"),
                geographyPolicy());
        assertThat(monthly.work().attendance()).isEqualTo(new Geography.Attendance(4, 4, Geography.AttendancePeriod.MONTH));
        assertThat(monthly.instantAllowed()).isFalse();
        assertThat(evaluate(hybrid("Office location: Łódź\n4 days in office per week"), geographyPolicy())
                .outcome()).isEqualTo(ELIGIBLE);
    }

    @Test
    void retainsConflictsForExplicitRemoteBansAndContradictoryFullRemoteClaims() {
        for (String text : List.of("Not remote. Onsite only.", "Remote work is not available.")) {
            var result = evaluate(remote("EU", text), geographyPolicy());
            assertThat(result.findings()).extracting(Eligibility.Finding::reason).contains(MODE_CONFLICT);
            assertThat(result.instantAllowed()).isFalse();
        }
        var offer = remote("EU", "This position is not fully remote.")
                .withSourceMetadata(SourceMetadata.reported("EU", "100% remote", null, null, null));
        assertThat(evaluate(offer, geographyPolicy()).findings()).extracting(Eligibility.Finding::reason)
                .contains(MODE_CONFLICT);
    }

    @Test
    void partialRemoteNegationNeedsIndependentEvidenceOfHybridWork() {
        var result = evaluate(remote("EU", "This position is not fully remote."), geographyPolicy());
        assertThat(result.work().modes()).containsExactly(WorkMode.UNKNOWN);
        assertThat(result.outcome()).isEqualTo(REVIEW_REQUIRED);
        assertThat(result.findings()).extracting(Eligibility.Finding::reason).contains(MODE_UNKNOWN);
        assertThat(result.instantAllowed()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"This position is not fully remote.\nHybrid work is available.",
            "This role is not 100% remote.\nTwo office days are mandatory."})
    void acceptsHybridEvidenceAlongsideGenericRemoteMetadata(String text) {
        var result = evaluate(remote("EU", text), geographyPolicy());
        assertThat(result.work().modes()).containsExactly(WorkMode.HYBRID);
        assertThat(result.findings()).extracting(Eligibility.Finding::reason).doesNotContain(MODE_CONFLICT);
        if (text.contains("Two office days")) {
            assertThat(result.work().attendance()).isEqualTo(new Geography.Attendance(2, 2, Geography.AttendancePeriod.UNSPECIFIED));
        }
        assertThat(result.outcome()).isEqualTo(REVIEW_REQUIRED);
        assertThat(result.instantAllowed()).isFalse();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "This position is not fully remote. Hybrid work is available. | HYBRID | REVIEW_REQUIRED",
            "Not remote. Onsite only. | ONSITE | EMERGENCY_ONLY",
            "This role is not 100% remote. Two office days are mandatory. | UNKNOWN | REVIEW_REQUIRED",
            "Remote work is not available. | UNKNOWN | REVIEW_REQUIRED",
            "Fully remote. No office attendance required. | REMOTE | ELIGIBLE"
    })
    void distinguishesRemoteNegationsWithoutModeMetadata(String text, WorkMode mode, Eligibility.Outcome outcome) {
        var offer = remote("EU", text).withSourceMetadata(SourceMetadata.reported("EU", null, null, null, null));
        var result = evaluate(offer, policy(null, null));
        assertThat(result.work().modes()).containsExactly(mode);
        assertThat(result.outcome()).isEqualTo(outcome);
        assertThat(result.instantAllowed()).isEqualTo(outcome == ELIGIBLE);
    }

    @Test
    void recognizesRemoteRoleInProseAndKeepsInitialOnsiteSeparate() {
        var offer = remote("EU", "").withSourceMetadata(SourceMetadata.reported("EU", null, null, null, null));
        assertThat(evaluate(offer.withRawDescription("This position is fully remote."), geographyPolicy())
                .instantAllowed()).isTrue();
        assertThat(evaluate(offer.withRawDescription("This is a fully remote position."), geographyPolicy())
                .instantAllowed()).isTrue();
        for (String text : List.of("This position is not fully remote.", "We support fully remote teams.",
                "This role is fully remote. Mandatory 2 days in office per week.")) {
            assertThat(evaluate(offer.withRawDescription(text), geographyPolicy()).instantAllowed()).isFalse();
        }
        var initial = evaluate(offer.withRawDescription("Initially onsite, then fully remote.\nOffice location: Łódź"),
                policy(null, null));
        assertThat(initial.work().modes()).containsExactly(WorkMode.REMOTE);
        assertThat(initial.instantAllowed()).isFalse();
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
