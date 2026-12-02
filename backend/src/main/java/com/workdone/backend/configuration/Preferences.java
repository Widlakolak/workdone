package com.workdone.backend.configuration;

import java.math.BigDecimal;
import java.util.Currency;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

public record Preferences(Location location, Remuneration remuneration, Experience experience, Operations operations) {
    public static final Preferences EMPTY = new Preferences(null, null, null, null);
    private static final Set<String> COUNTRIES = Set.of(Locale.getISOCountries());

    public Preferences over(Preferences global) {
        return new Preferences(or(location, global.location), or(remuneration, global.remuneration),
                or(experience, global.experience), or(operations, global.operations));
    }

    public enum Priority { MAIN, HIGH, MEDIUM, LOW }
    public enum WorkMode { REMOTE, HYBRID, ONSITE }
    public enum Region { EUROPE, EUROPEAN_UNION, EEA, NORTH_AMERICA, LATIN_AMERICA, ASIA, AFRICA, OCEANIA, MIDDLE_EAST }
    public enum UnknownPolicy { UNKNOWN, ACCEPT, EXCLUDE, EMERGENCY_ONLY }
    public enum Relocation { UNKNOWN, WILLING, UNWILLING, CONDITIONAL }
    public enum Period { MONTHLY, HOURLY, FIXED_PROJECT }
    public enum Basis { GROSS, NET, INVOICE }
    public enum Contract { EMPLOYMENT, BUSINESS_TO_BUSINESS, CIVIL_CONTRACT, FREELANCE }
    public enum Seniority { INTERN, JUNIOR, MID, SENIOR, LEAD, PRINCIPAL }
    public enum DegreeSubstitution { UNKNOWN, ACCEPT, EXCLUDE }
    public enum SourceCategory { JOB_BOARD, COMPANY, AGGREGATOR, MARKETPLACE, RSS }
    public enum Route { INSTANT, DIGEST, PENDING }

    public record Location(List<WorkMode> workModes, List<String> countriesAllowed, List<String> preferredCountries,
                           List<Region> preferredRegions, List<City> cities, Integer maxOfficeDays, Relocation relocation,
                           List<WorkMode> emergencyModes, List<String> emergencyCountries, UnknownPolicy unknownEligibility,
                           UnknownPolicy unknownOfficeDays) {
        public Location {
            workModes = unique(workModes, 3);
            countriesAllowed = countries(countriesAllowed);
            preferredCountries = countries(preferredCountries);
            preferredRegions = unique(preferredRegions, Region.values().length);
            emergencyCountries = countries(emergencyCountries);
            cities = ordered(cities, 24);
            if (cities != null) unique(cities.stream().map(city -> city.country + ":" + city.name.toLowerCase(Locale.ROOT)).toList(), 24);
            officeDays(maxOfficeDays);
            emergencyModes = unique(emergencyModes, 3);
            if (overlap(workModes, emergencyModes)) throw invalid();
        }
    }

    public record City(String name, String country, List<WorkMode> modes, Integer maxOfficeDays, Boolean emergencyOnly) {
        public City {
            name = cityName(name);
            if (country == null || !COUNTRIES.contains(country)) throw invalid();
            modes = unique(modes, 3);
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

    public record Remuneration(Money minimum, Money target, Boolean emergencyBelowMinimum, UnknownPolicy unknown) {
        public Remuneration {
            if (minimum != null && target != null && (!minimum.currency.equals(target.currency) || minimum.period != target.period
                    || minimum.basis != target.basis || minimum.contract != target.contract
                    || minimum.amount.compareTo(target.amount) > 0)) throw invalid();
            if (Boolean.TRUE.equals(emergencyBelowMinimum) && minimum == null) throw invalid();
        }
    }

    public record Experience(List<Seniority> accepted, List<Seniority> preferred, List<Seniority> conditional,
                             List<Seniority> excluded, UnknownPolicy unknown, Integer experienceShortfallMonths,
                             DegreeSubstitution degreeSubstitution, List<String> learnableTechnologyGaps) {
        public Experience {
            accepted = unique(accepted, 6);
            preferred = unique(preferred, 6);
            conditional = unique(conditional, 6);
            excluded = unique(excluded, 6);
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
