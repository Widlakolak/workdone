package com.workdone.backend.configuration;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static com.workdone.backend.configuration.Preferences.*;
import static org.assertj.core.api.Assertions.*;

class EligibilityPreferencesTest {
    @Test
    void versionOneLegacyJsonKeepsItsMeaningAndShape() throws Exception {
        String legacy = """
                {"minimum":{"amount":5000,"currency":"PLN","period":"MONTHLY","basis":"GROSS","contract":"EMPLOYMENT"},
                "target":null,"emergencyBelowMinimum":false,"unknown":null}
                """;
        var json = new ConfigurationJson();
        var parsed = json.stored(legacy, Remuneration.class);
        assertThat(parsed.rules()).isNull();
        assertThat(parsed.effectiveRules()).singleElement().extracting(SalaryRule::minimum).isEqualTo(parsed.minimum());
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        assertThat(mapper.readTree(json.write(parsed))).isEqualTo(mapper.readTree(legacy));
        assertThat(new Remuneration(null, null, null, null).over(parsed).effectiveRules()).isEmpty();
    }

    @Test
    void overridesCorrespondingRulesAndRetainsOtherContracts() {
        var employee = rule(Contract.EMPLOYMENT, Basis.GROSS, Period.MONTHLY, "4000", null);
        var invoice = rule(Contract.BUSINESS_TO_BUSINESS, Basis.INVOICE, Period.MONTHLY, "7000", Vat.EXCLUDED);
        var hourly = rule(Contract.FREELANCE, Basis.INVOICE, Period.HOURLY, "55", Vat.EXCLUDED);
        var fixed = rule(Contract.FREELANCE, Basis.INVOICE, Period.FIXED_PROJECT, "200", Vat.EXCLUDED);
        var global = new Preferences(null, new Remuneration(null, null, null, null, List.of(employee, invoice, hourly, fixed)), null, null);
        var override = rule(Contract.BUSINESS_TO_BUSINESS, Basis.INVOICE, Period.MONTHLY, "7500", Vat.EXCLUDED);
        var preferences = new Preferences(null, new Remuneration(null, null, null, null, List.of(override)), null, null);
        assertThat(preferences.over(global).remuneration().effectiveRules()).containsExactly(employee, override, hourly, fixed);
        assertThat(Preferences.EMPTY.over(global).remuneration().effectiveRules()).hasSize(4);
        var empty = new Preferences(null, new Remuneration(null, null, null, null, List.of()), null, null);
        assertThat(empty.over(global).remuneration().effectiveRules()).isEmpty();
        assertThatThrownBy(() -> new Remuneration(null, null, null, null, List.of(override, invoice)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(new ConfigurationJson().stored(new ConfigurationJson().write(preferences), Preferences.class)).isEqualTo(preferences);
    }

    @Test
    void inheritsNewLocationFieldsAndPreservesExplicitEmptyExclusions() {
        var global = new Preferences(new Location(List.of(WorkMode.REMOTE), null, null, null, null, null,
                Relocation.UNWILLING, null, null, null, null, "DE", List.of(WorkMode.ONSITE)), null, null, null);
        var minimal = new Location(List.of(WorkMode.HYBRID), null, null, null, null, null, null, null, null, null, null);
        assertThat(new Preferences(minimal, null, null, null).over(global).location().homeCountry()).isEqualTo("DE");
        var override = new Location(List.of(WorkMode.ONSITE), null, null, null, null, null, null, null, null, null, null,
                null, List.of());
        var effective = new Preferences(override, null, null, null).over(global).location();
        assertThat(effective.homeCountry()).isEqualTo("DE");
        assertThat(effective.excludedModes()).isEmpty();
    }

    private static SalaryRule rule(Contract contract, Basis basis, Period period, String amount, Vat vat) {
        return new SalaryRule(new Money(new BigDecimal(amount), "PLN", period, basis, contract),
                null, vat, null, null, null, null, null);
    }
}
