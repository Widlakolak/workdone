package com.workdone.backend.configuration;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;
import java.util.Currency;
import java.util.HashSet;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

public record Preferences(Location location, Remuneration remuneration, Experience experience, Operations operations) {
    public static final Preferences EMPTY = new Preferences(null, null, null, null);
    private static final Set<String> COUNTRIES = Set.of(Locale.getISOCountries());

    public Preferences over(Preferences global) {
        return new Preferences(location == null ? global.location : location.over(global.location),
                remuneration == null ? global.remuneration : remuneration.over(global.remuneration),
                or(experience, global.experience), or(operations, global.operations));
    }

    public enum Priority { MAIN, HIGH, MEDIUM, LOW }
    public enum WorkMode { REMOTE, HYBRID, ONSITE, UNKNOWN }
    public enum Region { EUROPE, EUROPEAN_UNION, EEA, NORTH_AMERICA, LATIN_AMERICA, ASIA, AFRICA, OCEANIA, MIDDLE_EAST }
    public enum UnknownPolicy { UNKNOWN, ACCEPT, EXCLUDE, EMERGENCY_ONLY }
    public enum Relocation { UNKNOWN, WILLING, UNWILLING, CONDITIONAL }
    public enum Period { MONTHLY, HOURLY, FIXED_PROJECT, DAILY, WEEKLY, ANNUAL }
    public enum Basis { GROSS, NET, INVOICE }
    public enum Vat { INCLUDED, EXCLUDED }
    public enum Contract { EMPLOYMENT, BUSINESS_TO_BUSINESS, CIVIL_CONTRACT, FREELANCE }
    public enum Seniority { INTERN, JUNIOR, MID, SENIOR, LEAD, PRINCIPAL, TRAINEE, STAFF, MANAGER, HEAD, DIRECTOR, UNKNOWN }
    public enum DegreeSubstitution { UNKNOWN, ACCEPT, EXCLUDE }
    public enum SourceCategory { JOB_BOARD, COMPANY, AGGREGATOR, MARKETPLACE, RSS }
    public enum Route { INSTANT, DIGEST, PENDING }

    public record Location(List<WorkMode> workModes, List<String> countriesAllowed, List<String> preferredCountries,
                           List<Region> preferredRegions, List<City> cities, Integer maxOfficeDays, Relocation relocation,
                           List<WorkMode> emergencyModes, List<String> emergencyCountries, UnknownPolicy unknownEligibility,
                           UnknownPolicy unknownOfficeDays,
                           @JsonInclude(JsonInclude.Include.NON_NULL) String homeCountry,
                           @JsonInclude(JsonInclude.Include.NON_NULL) List<WorkMode> excludedModes) {
        public Location(List<WorkMode> workModes, List<String> countriesAllowed, List<String> preferredCountries,
                        List<Region> preferredRegions, List<City> cities, Integer maxOfficeDays, Relocation relocation,
                        List<WorkMode> emergencyModes, List<String> emergencyCountries, UnknownPolicy unknownEligibility,
                        UnknownPolicy unknownOfficeDays) {
            this(workModes, countriesAllowed, preferredCountries, preferredRegions, cities, maxOfficeDays, relocation,
                    emergencyModes, emergencyCountries, unknownEligibility, unknownOfficeDays, null, null);
        }

        Location over(Location inherited) {
            if (inherited == null) return this;
            return new Location(workModes, countriesAllowed, preferredCountries, preferredRegions, cities, maxOfficeDays,
                    relocation, emergencyModes, emergencyCountries, unknownEligibility, unknownOfficeDays,
                    or(homeCountry, inherited.homeCountry), or(excludedModes, inherited.excludedModes));
        }


        public Location {
            workModes = modes(workModes);
            countriesAllowed = countries(countriesAllowed);
            preferredCountries = countries(preferredCountries);
            preferredRegions = unique(preferredRegions, Region.values().length);
            emergencyCountries = countries(emergencyCountries);
            cities = ordered(cities, 24);
            if (cities != null) unique(cities.stream().map(city -> city.country + ":" + city.name.toLowerCase(Locale.ROOT)).toList(), 24);
            officeDays(maxOfficeDays);
            emergencyModes = modes(emergencyModes);
            excludedModes = modes(excludedModes);
            if (homeCountry != null && !COUNTRIES.contains(homeCountry)) throw invalid();
            if (overlap(workModes, emergencyModes) || overlap(workModes, excludedModes) || overlap(emergencyModes, excludedModes)) throw invalid();
        }
    }

    public record City(String name, String country, List<WorkMode> modes, Integer maxOfficeDays, Boolean emergencyOnly) {
        public City {
            name = cityName(name);
            if (country == null || !COUNTRIES.contains(country)) throw invalid();
            modes = Preferences.modes(modes);
            officeDays(maxOfficeDays);
        }
    }

    public record Money(BigDecimal amount, String currency, Period period, Basis basis, Contract contract) {
        public Money {
            if (amount == null || amount.signum() < 0 || amount.precision() > 14 || amount.scale() < 0 || amount.scale() > 4
                    || currency == null || !currency.matches("[A-Z]{3}") || period == null || basis == null || contract == null) {
                throw invalid();
            }
            if (Currency.getInstance(currency).getDefaultFractionDigits() < 0
                    || (basis == Basis.INVOICE && contract != Contract.BUSINESS_TO_BUSINESS && contract != Contract.FREELANCE)
                    || (period == Period.FIXED_PROJECT && contract == Contract.EMPLOYMENT)) throw invalid();
        }
    }

    public record Remuneration(Money minimum, Money target, Boolean emergencyBelowMinimum, UnknownPolicy unknown,
                               @JsonInclude(JsonInclude.Include.NON_NULL) List<SalaryRule> rules) {
        public Remuneration(Money minimum, Money target, Boolean emergencyBelowMinimum, UnknownPolicy unknown) {
            this(minimum, target, emergencyBelowMinimum, unknown, null);
        }

        public Remuneration {
            thresholds(minimum, target, emergencyBelowMinimum);
            rules = ordered(rules, 32);
            if (rules != null) unique(rules.stream().map(SalaryRule::key).toList(), 32);
        }

        Remuneration over(Remuneration inherited) {
            if (inherited == null || rules == null && inherited.rules == null) return this;
            if (rules != null && rules.isEmpty()) return this;
            var merged = new LinkedHashMap<RuleKey, SalaryRule>();
            inherited.effectiveRules().forEach(rule -> merged.put(rule.key(), rule));
            effectiveRules().forEach(rule -> merged.put(rule.key(), rule));
            return new Remuneration(minimum, target, emergencyBelowMinimum, or(unknown, inherited.unknown),
                    List.copyOf(merged.values()));
        }

        public List<SalaryRule> effectiveRules() {
            if (minimum == null && target == null) return rules == null ? List.of() : rules;
            var legacy = new SalaryRule(minimum, target, null, emergencyBelowMinimum, unknown, null, null, null);
            if (rules == null || rules.isEmpty()) return List.of(legacy);
            if (rules.stream().anyMatch(rule -> rule.key().equals(legacy.key()))) return rules;
            var result = new java.util.ArrayList<>(rules);
            result.add(legacy);
            return List.copyOf(result);
        }
    }

    public record RuleKey(Contract contract, Basis basis, Period period) {}

    public record SalaryRule(Money minimum, Money target, Vat vat, Boolean emergencyBelowMinimum, UnknownPolicy unknown,
                             BigDecimal monthlyHours, BigDecimal monthlyDays, Boolean proratePartTime) {
        public SalaryRule {
            if (minimum == null && target == null) throw invalid();
            thresholds(minimum, target, emergencyBelowMinimum);
            Money amount = or(minimum, target);
            if (vat != null && amount.basis() != Basis.INVOICE) throw invalid();
            workload(monthlyHours, 744);
            workload(monthlyDays, 31);
        }

        public RuleKey key() {
            Money value = or(minimum, target);
            return new RuleKey(value.contract(), value.basis(), value.period());
        }

        private static void workload(BigDecimal value, int maximum) {
            if (value != null && (value.signum() <= 0 || value.scale() < 0 || value.scale() > 4
                    || value.compareTo(BigDecimal.valueOf(maximum)) > 0)) throw invalid();
        }
    }

    private static void thresholds(Money minimum, Money target, Boolean emergencyBelowMinimum) {
        if (minimum != null && target != null && (!minimum.currency.equals(target.currency) || minimum.period != target.period
                || minimum.basis != target.basis || minimum.contract != target.contract
                || minimum.amount.compareTo(target.amount) > 0)) throw invalid();
        if (Boolean.TRUE.equals(emergencyBelowMinimum) && minimum == null) throw invalid();
    }

    public record Experience(List<Seniority> accepted, List<Seniority> preferred, List<Seniority> conditional,
                             List<Seniority> excluded, UnknownPolicy unknown, Integer experienceShortfallMonths,
                             DegreeSubstitution degreeSubstitution, List<String> learnableTechnologyGaps) {
        public Experience {
            accepted = seniorities(accepted);
            preferred = seniorities(preferred);
            conditional = seniorities(conditional);
            excluded = seniorities(excluded);
            if (overlap(accepted, excluded) || overlap(preferred, excluded) || overlap(conditional, excluded)
                    || overlap(accepted, conditional)) throw invalid();
            if (experienceShortfallMonths != null && (experienceShortfallMonths < 0 || experienceShortfallMonths > 120)) throw invalid();
            learnableTechnologyGaps = labels(learnableTechnologyGaps, 24, 80);
        }
    }

    public record Operations(Map<SourceCategory, Priority> sourcePriorities, Boolean employment, Boolean freelance,
                             List<Route> notificationRoutes) {
        public Operations {
            if (sourcePriorities != null) {
                if (sourcePriorities.entrySet().stream().anyMatch(entry -> entry.getKey() == null || entry.getValue() == null))
                    throw invalid();
                sourcePriorities = Map.copyOf(sourcePriorities);
            }
            notificationRoutes = unique(notificationRoutes, 3);
        }
    }

    public record Criteria(List<String> keywords, List<String> required, List<String> preferred, List<String> exclusions) {
        public Criteria {
            keywords = labels(keywords, 32, 80);
            required = labels(required, 24, 160);
            preferred = labels(preferred, 24, 160);
            exclusions = labels(exclusions, 24, 160);
            if (exclusions != null) {
                var excluded = exclusions.stream().map(value -> value.toLowerCase(Locale.ROOT)).toList();
                if (containsExcluded(required, excluded) || containsExcluded(preferred, excluded)) throw invalid();
            }
        }

        public Criteria over(Criteria global) {
            return new Criteria(or(keywords, global.keywords), or(required, global.required),
                    or(preferred, global.preferred), or(exclusions, global.exclusions));
        }

        private static boolean containsExcluded(List<String> criteria, List<String> excluded) {
            return criteria != null && criteria.stream().map(value -> value.toLowerCase(Locale.ROOT)).anyMatch(excluded::contains);
        }
    }

    static String cityName(String value) {
        String city = label(value, 80);
        if (!city.matches("[\\p{L}\\p{M}\\p{Nd}][\\p{L}\\p{M}\\p{Nd} .,'’\\-]*")
                || city.codePoints().noneMatch(Character::isLetter)) throw invalid();
        return city;
    }

    static void officeDays(Integer days) {
        if (days != null && (days < 0 || days > 5)) throw invalid();
    }

    static String label(String value, int length) {
        if (value == null || value.length() > length || value.isBlank() || value.codePoints().anyMatch(Character::isISOControl)) {
            throw invalid();
        }
        return value.strip();
    }

    static List<String> labels(List<String> values, int count, int length) {
        if (values == null) return null;
        if (values.size() > count) throw invalid();
        var result = values.stream().map(value -> label(value, length)).toList();
        unique(result.stream().map(value -> value.toLowerCase(Locale.ROOT)).toList(), count);
        return result;
    }

    static <T> List<T> unique(List<T> values, int count) {
        var result = ordered(values, count);
        if (result != null && new HashSet<>(result).size() != result.size()) throw invalid();
        return result;
    }

    private static <T> List<T> ordered(List<T> values, int count) {
        if (values == null) return null;
        if (values.size() > count || values.stream().anyMatch(Objects::isNull)) throw invalid();
        return List.copyOf(values);
    }

    private static List<WorkMode> modes(List<WorkMode> values) {
        var result = unique(values, 3);
        if (result != null && result.contains(WorkMode.UNKNOWN)) throw invalid();
        return result;
    }

    private static List<Seniority> seniorities(List<Seniority> values) {
        var result = unique(values, Seniority.values().length - 1);
        if (result != null && result.contains(Seniority.UNKNOWN)) throw invalid();
        return result;
    }

    private static List<String> countries(List<String> values) {
        var result = unique(values, 32);
        if (result != null && result.stream().anyMatch(country -> !COUNTRIES.contains(country))) throw invalid();
        return result;
    }

    static boolean overlap(List<?> first, List<?> second) {
        return first != null && second != null && first.stream().anyMatch(second::contains);
    }

    static <T> T or(T value, T inherited) { return value == null ? inherited : value; }

    static IllegalArgumentException invalid() { return new IllegalArgumentException("Nieprawidłowa wartość konfiguracji."); }
}
