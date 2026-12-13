package com.workdone.backend.configuration;

import com.workdone.backend.common.config.WorkDoneProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.*;

class ConfigurationValidationTest {
    private final ConfigurationJson json = new ConfigurationJson();
    private final LegacySettings defaults = LegacySettings.from(new WorkDoneProperties(null, null, null, null, null, null));

    @ParameterizedTest
    @ValueSource(strings = {"true!", "", "0", "yes", "FALSE?"})
    void rejectsMalformedLegacyBoolean(String value) {
        assertThatIllegalArgumentException().isThrownBy(() -> defaults.patch("remote", value));
        assertThatIllegalArgumentException().isThrownBy(() -> defaults.patch("best_offer_fallback", value));
    }

    @ParameterizedTest
    @ValueSource(strings = {"City:true", "City:maybe:false:true", "City:true:true:true:-1", "City:true:true:true:6",
            "City:true:true:true:", "City:true:true:true:1:extra", "<City>:true:true:true", ":true:true:true"})
    void rejectsMalformedLocation(String value) {
        assertThatIllegalArgumentException().isThrownBy(() -> defaults.patch("location", value));
    }

    @Test
    void snapshotsCopyCollectionsAndRejectInvalidLegacyValues() {
        var keywords = new ArrayList<>(List.of("synthetic"));
        var patched = defaults.withMustHaveKeywords(keywords);
        keywords.clear();
        assertThat(patched.mustHaveKeywords()).containsExactly("synthetic");
        assertThatThrownBy(() -> patched.locationPolicies().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThat(defaults.patch("clear_locations", "").locationPolicies()).isEmpty();
        assertThat(defaults.patch("location", "Example City:true:true:false:2").locationPolicies().getLast().maxDaysInOffice()).isEqualTo(2);
        assertThatIllegalArgumentException().isThrownBy(() -> defaults.patch("seniority", "unsupported"));
        assertThatIllegalArgumentException().isThrownBy(() -> defaults.patch("digest", "NaN"));
        assertThatIllegalArgumentException().isThrownBy(() -> defaults.patch("digest", "999"));
        assertThatIllegalArgumentException().isThrownBy(() -> defaults.patch("digest", "90"));
        assertThatIllegalArgumentException().isThrownBy(() -> defaults.patch("musthave", "valid,,missing"));
        assertThatIllegalArgumentException().isThrownBy(() -> defaults.withMustHaveKeywords(
                java.util.stream.IntStream.range(0, 33).mapToObj(i -> "label " + i).toList()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"amount\":-1", "\"amount\":\"20\"", "\"currency\":\"XYZ\"", "\"currency\":\"usd\"",
            "\"period\":\"BIWEEKLY\"", "\"contract\":\"UNSUPPORTED\"", "\"basis\":\"INVOICE\""})
    void rejectsInvalidCompensation(String override) {
        var valid = "\"amount\":20,\"currency\":\"EUR\",\"period\":\"HOURLY\",\"basis\":\"GROSS\",\"contract\":\"EMPLOYMENT\"";
        String property = override.substring(0, override.indexOf(':'));
        var fields = java.util.Arrays.stream(valid.split(",")).filter(field -> !field.startsWith(property + ":")).toList();
        reject("{" + String.join(",", fields) + "," + override + "}", Preferences.Money.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"location\":{\"countriesAllowed\":[\"XX\"]}}",
            "{\"location\":{\"maxOfficeDays\":-1}}",
            "{\"location\":{\"cities\":[{\"name\":\"Example City\",\"country\":\"DE\",\"maxOfficeDays\":6}]}}",
            "{\"location\":{\"workModes\":[\"REMOTE\"],\"emergencyModes\":[\"REMOTE\"]}}",
            "{\"experience\":{\"accepted\":[\"JUNIOR\"],\"excluded\":[\"JUNIOR\"]}}",
            "{\"experience\":{\"accepted\":[\"OTHER\"]}}",
            "{\"operations\":{\"employment\":\"false\"}}",
            "{\"operations\":{\"discordToken\":\"synthetic\"}}",
            "{\"experience\":{\"learnableTechnologyGaps\":[123]}}"})
    void rejectsInvalidPreferenceShapes(String value) { reject(value, Preferences.class); }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"schemaVersion\":2,\"displayName\":\"Fixture\",\"enabled\":false,\"priority\":\"LOW\",\"roles\":[\"JAVA_BACKEND\"]}",
            "{\"schemaVersion\":1,\"displayName\":\"Fixture\",\"enabled\":false,\"priority\":0,\"roles\":[\"JAVA_BACKEND\"]}",
            "{\"schemaVersion\":1,\"displayName\":\"Fixture\",\"enabled\":\"false\",\"priority\":\"LOW\",\"roles\":[\"JAVA_BACKEND\"]}"})
    void rejectsUnsupportedProfileSchemaAndPriority(String value) { reject(value, SearchProfile.Settings.class); }

    @ParameterizedTest
    @ValueSource(strings = {
            """
            {"enabled":true,"channelId":123,"mode":"INSTANT","maxOffers":2}
            """,
            """
            {"enabled":true,"channelId":"https://discord.test/webhook","mode":"INSTANT","maxOffers":2}
            """,
            """
            {"enabled":true,"channelId":"123","mode":"INSTANT","maxOffers":21}
            """,
            """
            {"enabled":true,"channelId":"123","mode":"DIGEST","maxOffers":2}
            """,
            """
            {"enabled":true,"channelId":"123","mode":"DIGEST","maxOffers":2,"schedule":{"days":["MONDAY"],"time":"24:00"}}
            """,
            """
            {"enabled":true,"channelId":"123","mode":"DIGEST","maxOffers":2,"schedule":{"days":["MONDAY","MONDAY"],"time":"09:00"}}
            """,
            """
            {"enabled":false,"discordToken":"synthetic"}
            """
    })
    void rejectsInvalidProfileNotificationSettings(String value) { reject(value, NotificationSettings.class); }

    @Test
    void acceptsOldProfilesAndRetainsNotificationOverridesInEffectiveSettings() {
        var old = """
                {"schemaVersion":1,"displayName":"Fixture","enabled":true,"priority":"LOW","roles":["JAVA_BACKEND"]}
                """;
        var snapshot = new SettingsSnapshot(1, defaults, Preferences.EMPTY, null);
        assertThat(json.stored(old, SearchProfile.Settings.class).over(snapshot).notifications()).isNull();
        var configured = old.strip().replace("}", """
                ,"notifications":{"enabled":true,"channelId":"123","mode":"DIGEST","maxOffers":2,
                "schedule":{"days":["MONDAY","FRIDAY"],"time":"09:00"}}}
                """);
        var profile = json.request(configured.getBytes(StandardCharsets.UTF_8), SearchProfile.Settings.class);
        assertThat(profile.over(snapshot).notifications()).isEqualTo(profile.notifications());
        assertThat(json.stored(json.write(profile), SearchProfile.Settings.class)).isEqualTo(profile);
        assertThat(profile.notifications().schedule().localTime()).isEqualTo(java.time.LocalTime.of(9, 0));
    }

    @Test
    void distinguishesInheritedEmptyExplicitAndUnknownPreferences() {
        var global = new Preferences(new Preferences.Location(List.of(Preferences.WorkMode.REMOTE), List.of("DE"), null,
                List.of(Preferences.Region.EEA), null, 2, null, null, null, Preferences.UnknownPolicy.EXCLUDE, null), null, null, null);
        var local = new Preferences(null, null, null, new Preferences.Operations(null, false, true, List.of()));
        assertThat(local.over(global).location().countriesAllowed()).containsExactly("DE");
        assertThat(local.over(global).location().preferredRegions()).containsExactly(Preferences.Region.EEA);
        assertThat(local.over(global).location().maxOfficeDays()).isEqualTo(2);
        assertThat(local.over(global).operations().notificationRoutes()).isEmpty();
        var override = new Preferences(new Preferences.Location(List.of(), List.of(), null, null, null, 0, null, null, null,
                Preferences.UnknownPolicy.UNKNOWN, null), null, null, null).over(global);
        assertThat(override.location().countriesAllowed()).isEmpty();
        assertThat(override.location().preferredCountries()).isNull();
        assertThat(override.location().maxOfficeDays()).isZero();
        assertThat(override.location().unknownEligibility()).isEqualTo(Preferences.UnknownPolicy.UNKNOWN);
        assertThat(new Preferences.Criteria(List.of(), null, null, null)
                .over(new Preferences.Criteria(List.of("synthetic"), List.of("inherited"), null, null)).required())
                .containsExactly("inherited");
    }

    private void reject(String value, Class<?> type) {
        assertThatIllegalArgumentException().isThrownBy(() -> json.request(value.getBytes(StandardCharsets.UTF_8), type));
    }
}
