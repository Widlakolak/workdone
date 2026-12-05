package com.workdone.backend.joboffer.eligibility;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.configuration.Preferences.City;
import com.workdone.backend.configuration.Preferences.Location;
import com.workdone.backend.configuration.Preferences.Relocation;
import com.workdone.backend.configuration.Preferences.WorkMode;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static com.workdone.backend.configuration.Preferences.WorkMode.*;
import static com.workdone.backend.joboffer.eligibility.Eligibility.*;
import static com.workdone.backend.joboffer.eligibility.Eligibility.Outcome.*;
import static com.workdone.backend.joboffer.eligibility.Eligibility.Reason.*;

public final class Geography {
    private static final Set<String> ISO = Set.of(Locale.getISOCountries());
    private static final Set<String> EU = codes("AT BE BG HR CY CZ DK EE FI FR DE GR HU IE IT LV LT LU MT NL PL PT RO SK SI ES SE");
    private static final Set<String> EEA = union(EU, codes("IS LI NO"));
    private static final Set<String> EUROPE = union(EEA, codes("AL AD BA BY CH GB GI GG IM JE MD MC ME MK RS RU SM UA VA XK").stream()
            .filter(ISO::contains).collect(java.util.stream.Collectors.toUnmodifiableSet()));
    private static final Map<String, String> COUNTRY_NAMES = countryNames();
    private static final Map<String, String> CITY_ALIASES = Map.ofEntries(
            Map.entry("warsaw", "warszawa"), Map.entry("cracow", "krakow"), Map.entry("krakau", "krakow"),
            Map.entry("bromberg", "bydgoszcz"), Map.entry("breslau", "wroclaw"), Map.entry("posen", "poznan"),
            Map.entry("danzig", "gdansk"), Map.entry("lodz", "lodz"));
    private static final Pattern NEGATIVE_REMOTE = Pattern.compile("(?iu)\\b(?:not remote|no remote work|remote work unavailable|"
            + "remote work (?:is )?not (?:available|offered)|bez pracy zdalnej|brak pracy zdalnej)\\b");
    private static final Pattern EXPLICIT_MODE = Pattern.compile("(?imU)^\\s*(?:(?:work (?:mode|arrangement)|tryb pracy|model pracy)\\s*:\\s*)?"
            + "(remote(?: work)?|zdaln[ae]|hybrid(?: working(?: arrangement)?)?|hybrydow[ae]|on[- ]?site|stacjonarn[ae])"
            + "(?:\\s*(?:/|or |lub |albo |and |i )\\s*(remote|zdaln[ae]|hybrid|hybrydow[ae]|on[- ]?site|stacjonarn[ae]))?"
            + "(?=[: .,;()\\n-]|$)");
    private static final Pattern HYBRID_DECLARATION = Pattern.compile("(?iu)\\b(?:hybrid working arrangement|hybrid work model|hybrydowy tryb pracy)\\b");
    private static final Pattern ONSITE_DECLARATION = Pattern.compile("(?iu)\\b(?:on[- ]?site only|wyłącznie stacjonarnie)\\b");
    private static final Pattern INITIAL = Pattern.compile("(?iu)\\b(?:initially on[- ]?site|on[- ]?site initially|początkowo stacjonarnie)\\b");
    private static final Pattern RELOCATION = Pattern.compile("(?iu)\\b(?:relocation (?:is )?(?:required|mandatory)|must relocate|"
            + "wymagana relokacja|konieczna relokacja)(?:\\s+(?:to|do)\\s+[^.!;\\n]{1,60})?");
    private static final Pattern TIME_ZONE = Pattern.compile("(?imu)\\b(?:must overlap|required overlap|wymagane pokrycie|"
            + "(?:must|wymagana praca) [^.!;\\n]{0,60}(?:working hours|time zone|strefie czasowej))[^.!;\\n]{0,60}");
    private static final Pattern TEXT_SCOPE = Pattern.compile("(?imu)^\\h*(?:(?:candidate (?:location|eligibility)|remote (?:eligibility|scope)|"
            + "lokalizacja kandydata|zasięg pracy zdalnej)\\h*:\\h*|(?:candidates?|applicants?) must be based in\\h+|"
            + "(?:work\\h+)?remote (?:from|within)\\h+|remote\\h+(?=worldwide|anywhere|europe\\b|eu\\b|eea\\b|[^.;\\n]{1,45}\\bonly\\b)|"
            + "praca zdalna\\h+(?:z|w)\\h+|remote\\h*\\(\\h*)([^.!;\\n)]{1,160})");
    private static final Pattern OFFICE_LOCATION = Pattern.compile("(?imu)^\\h*(?:(?:office(?: location)?|biuro|lokalizacja biura)\\h*:\\h*|"
            + "(?:hybrid|on[- ]?site) in\\h+|(?:hybrydowo|stacjonarnie)\\h+w\\h+)([^.;\\n]{1,100})");
    private static final String COUNT = "(\\d{1,2}|one|two|three|four|five|zero|jed(?:en|na|no)|dwa|trzy|cztery|pięć)";
    private static final String OFFICE = "(?:(?:on[- ]?site|(?:at|in) (?:the |our )?office)|w biurze|stacjonarnie)";
    private static final String FREQUENCY = "(?:(?:per |a |each )?(week|weekly|month|monthly|tydzień|tygodniu|tygodniowo|miesiąc|miesiącu|miesięcznie))";
    private static final String DAYS = COUNT + "(?:\\h*(?:[-–—]|to|do)\\h*" + COUNT + ")?\\h+(?:days?|dni|dzień)";
    private static final Pattern OFFICE_DAYS = Pattern.compile("(?iu)\\b" + DAYS + "\\h+" + OFFICE + "(?:\\h+(?:w\\h+)?" + FREQUENCY + ")?");
    private static final Pattern OFFICE_DAYS_FIRST = Pattern.compile("(?iu)\\b" + OFFICE + "\\h*:\\h*" + DAYS + "(?:\\h+(?:w\\h+)?" + FREQUENCY + ")?");
    private static final Pattern OFFICE_DAYS_PERIOD_FIRST = Pattern.compile("(?iu)\\b" + DAYS + "\\h+(?:w\\h+)?" + FREQUENCY + "\\h+" + OFFICE);
    private static final Pattern OCCASIONAL_OFFICE = Pattern.compile("(?iu)\\b(?:occasional office visits|occasional on[- ]site|"
            + "sporadyczne wizyty w biurze|okazjonalne wizyty w biurze)\\b");

    private Geography() {}

    public enum AttendancePeriod { WEEK, MONTH, UNSPECIFIED, OCCASIONAL }

    public record Attendance(Integer minimum, Integer maximum, AttendancePeriod period) {}
    public record Facts(List<WorkMode> modes, String employerLocation, String candidateLocation, String officeLocation,
                        Attendance attendance, boolean initiallyOnsite, boolean relocationRequired, boolean timeZoneRestricted) {}
    private record Scope(Set<String> allowed, Set<String> excluded, boolean complete, String evidence) {}
    private record Attended(Attendance value, boolean conflict) {}
    record Parsed(Facts facts, List<Scope> scopes, boolean modeConflict, boolean attendanceConflict) {}

    static Parsed parse(JobOfferRecord offer, String description) {
        var meta = offer.sourceMetadata();
        String candidate = meta == null ? null : meta.candidateLocation();
        String employer = meta == null ? null : meta.employerLocation();
        var posting = meta == null ? null : meta.employerPosting();
        var declared = modes(meta == null ? null : meta.workMode());
        var textModes = EnumSet.noneOf(WorkMode.class);
        var text = OfferText.bounded(offer.title(), 200) + "\n" + OfferText.bounded(offer.location(), 200) + "\n" + description;
        boolean noRemote = NEGATIVE_REMOTE.matcher(text).find();
        var withoutNegation = NEGATIVE_REMOTE.matcher(text).replaceAll(" ");
        var mode = EXPLICIT_MODE.matcher(withoutNegation);
        boolean alternatives = declared.size() > 1;
        while (mode.find()) {
            textModes.addAll(modes(mode.group(1)));
            if (mode.group(2) != null) {
                textModes.addAll(modes(mode.group(2)));
                alternatives = true;
            }
        }
        if (HYBRID_DECLARATION.matcher(withoutNegation).find()) textModes.add(HYBRID);
        if (ONSITE_DECLARATION.matcher(withoutNegation).find()) textModes.add(ONSITE);
        boolean initial = INITIAL.matcher(text).find();
        boolean conflict = !initial && ((noRemote && (declared.contains(REMOTE) || textModes.contains(REMOTE)))
                || (!declared.isEmpty() && !textModes.isEmpty() && !declared.containsAll(textModes) && !alternatives)
                || (declared.size() > 1 && !textModes.isEmpty() && java.util.Collections.disjoint(declared, textModes))
                || (declared.isEmpty() && textModes.size() > 1 && !alternatives));
        if (posting != null && posting.remoteReported() != null) {
            conflict |= posting.remoteReported() ? declared.contains(ONSITE) || declared.contains(HYBRID)
                    : declared.contains(REMOTE);
        }
        var effectiveModes = initial ? EnumSet.of(ONSITE) : declared.isEmpty() ? textModes : declared;
        if (!initial && alternatives) effectiveModes.addAll(textModes);
        if (noRemote) effectiveModes.remove(REMOTE);
        if (effectiveModes.isEmpty()) effectiveModes.add(UNKNOWN);

        var scopes = new ArrayList<Scope>();
        if (candidate != null && !candidate.isBlank()) scopes.add(scope(candidate));
        var scope = TEXT_SCOPE.matcher(description.replaceAll("(?iu)\\bU\\.S\\.(?:A\\.)?", "US"));
        while (scope.find() && scopes.size() < 5) scopes.add(scope(scope.group(1)));
        String office = null;
        var officeMatcher = OFFICE_LOCATION.matcher(description);
        if (officeMatcher.find()) office = OfferText.bounded(officeMatcher.group(1), 100);
        else if (posting != null && posting.offices() != null && posting.offices().size() == 1) office = posting.offices().getFirst();
        else if (!effectiveModes.contains(REMOTE) && !effectiveModes.contains(UNKNOWN) && candidate == null
                && offer.location() != null && !offer.location().equalsIgnoreCase(employer)
                && modes(offer.location()).isEmpty()) office = OfferText.bounded(offer.location(), 100);

        var attendance = attendance(description);
        return new Parsed(new Facts(List.copyOf(effectiveModes), nullable(employer), nullable(candidate), office,
                attendance.value, initial, RELOCATION.matcher(description).find(), TIME_ZONE.matcher(description).find()),
                List.copyOf(scopes), conflict, attendance.conflict);
    }

    static List<Finding> evaluate(Parsed parsed, Location policy) {
        var result = new ArrayList<Finding>();
        if (parsed.facts.relocationRequired) {
            boolean forbidden = policy != null && policy.relocation() == Relocation.UNWILLING;
            result.add(confirmed(Dimension.RELOCATION, forbidden ? EXCLUDED : REVIEW_REQUIRED,
                    forbidden ? RELOCATION_EXCLUDED : RELOCATION_REVIEW, null));
        }
        if (parsed.facts.timeZoneRestricted) {
            result.add(confirmed(Dimension.TIME_ZONE, REVIEW_REQUIRED, TIME_ZONE_REVIEW, null));
        }
        if (parsed.modeConflict) {
            result.add(new Finding(Dimension.WORK_MODE, REVIEW_REQUIRED, EvidenceStatus.CONTRADICTORY, MODE_CONFLICT, null));
            if (!parsed.scopes.isEmpty()) remoteScope(parsed, policy, result);
            return result;
        }
        var options = parsed.facts.modes.stream().map(mode -> evaluateMode(mode, parsed, policy)).toList();
        var best = options.stream().min(java.util.Comparator.comparing(Eligibility::outcome)).orElseThrow();
        result.addAll(best);
        return result;
    }

    private static List<Finding> evaluateMode(WorkMode mode, Parsed parsed, Location policy) {
        var result = new ArrayList<Finding>();
        if (mode == UNKNOWN) {
            result.add(unknown(Dimension.WORK_MODE, MODE_UNKNOWN, null, policy == null ? null : policy.unknownEligibility(), REVIEW_REQUIRED));
            return result;
        }
        if (policy != null && has(policy.excludedModes(), mode)) {
            result.add(confirmed(Dimension.WORK_MODE, EXCLUDED, MODE_EXCLUDED, mode.name()));
        } else if (policy != null && has(policy.emergencyModes(), mode)) {
            result.add(confirmed(Dimension.WORK_MODE, EMERGENCY_ONLY, MODE_EMERGENCY, mode.name()));
        } else if (policy != null && policy.workModes() != null && !has(policy.workModes(), mode)) {
            result.add(confirmed(Dimension.WORK_MODE, EXCLUDED, MODE_EXCLUDED, mode.name()));
        } else {
            result.add(confirmed(Dimension.WORK_MODE, ELIGIBLE, MODE_ALLOWED, mode.name()));
        }
        if (mode == REMOTE || !parsed.scopes.isEmpty()) remoteScope(parsed, policy, result);
        if (mode == HYBRID || mode == ONSITE) office(mode, parsed, policy, result);
        if (mode == REMOTE && parsed.facts.attendance != null) {
            result.add(new Finding(Dimension.OFFICE, REVIEW_REQUIRED, EvidenceStatus.CONTRADICTORY, OFFICE_DAYS_CONFLICT, null));
        }
        return result;
    }

    private static void remoteScope(Parsed parsed, Location policy, List<Finding> result) {
        var unknown = policy == null ? null : policy.unknownEligibility();
        var first = parsed.scopes.isEmpty() ? null : parsed.scopes.getFirst();
        if (first != null && parsed.scopes.stream().filter(Scope::complete).anyMatch(
                other -> first.complete && (!first.allowed.equals(other.allowed) || !first.excluded.equals(other.excluded)))) {
            result.add(new Finding(Dimension.GEOGRAPHY, REVIEW_REQUIRED, EvidenceStatus.CONTRADICTORY, SCOPE_CONFLICT, first.evidence));
            return;
        }
        String home = policy == null ? null : policy.homeCountry();
        if (home == null) {
            if (first != null && first.complete && first.allowed.equals(ISO) && first.excluded.isEmpty()
                    && (policy == null || policy.countriesAllowed() == null && policy.emergencyCountries() == null)) {
                result.add(confirmed(Dimension.GEOGRAPHY, ELIGIBLE, SCOPE_ALLOWED, first.evidence));
            } else {
                result.add(unknown(Dimension.GEOGRAPHY, HOME_COUNTRY_UNKNOWN, first == null ? null : first.evidence, unknown, REVIEW_REQUIRED));
            }
            return;
        }
        country(home, policy, result);
        if (first == null || !first.complete) {
            result.add(unknown(Dimension.GEOGRAPHY, SCOPE_UNKNOWN, first == null ? null : first.evidence, unknown, REVIEW_REQUIRED));
            return;
        }
        boolean allowed = first.allowed.contains(home) && !first.excluded.contains(home);
        result.add(confirmed(Dimension.GEOGRAPHY, allowed ? ELIGIBLE : EXCLUDED,
                allowed ? SCOPE_ALLOWED : SCOPE_EXCLUDED, first.evidence));
    }

    private static void office(WorkMode mode, Parsed parsed, Location policy, List<Finding> result) {
        String office = parsed.facts.officeLocation;
        if (office != null && isUnspecifiedCity(office, policy)) {
            String officeCountry = COUNTRY_NAMES.get(OfferText.fold(office));
            if (officeCountry != null) country(officeCountry, policy, result);
            office = null;
        }
        City city = null;
        if (policy != null && policy.cities() != null && office != null) {
            var names = office.split(",", 2);
            var expectedCountry = names.length == 2 ? COUNTRY_NAMES.get(OfferText.fold(names[1])) : null;
            var matching = policy.cities().stream().filter(c -> canonicalCity(names[0]).equals(canonicalCity(c.name())))
                    .filter(c -> expectedCountry == null || expectedCountry.equals(c.country())).toList();
            if (matching.size() == 1) {
                city = matching.getFirst();
                if (city.modes() != null && !has(city.modes(), mode)) {
                    result.add(confirmed(Dimension.OFFICE, EXCLUDED, OFFICE_CITY_EXCLUDED, office));
                } else if (Boolean.TRUE.equals(city.emergencyOnly())) {
                    result.add(confirmed(Dimension.OFFICE, EMERGENCY_ONLY, OFFICE_CITY_EMERGENCY, office));
                }
                country(city.country(), policy, result);
            } else if (matching.isEmpty()) {
                result.add(confirmed(Dimension.OFFICE, EXCLUDED, OFFICE_CITY_EXCLUDED, office));
            } else {
                result.add(unknown(Dimension.OFFICE, OFFICE_LOCATION_UNKNOWN, office, policy.unknownEligibility(), REVIEW_REQUIRED));
            }
        }
        if (office == null) {
            result.add(unknown(Dimension.OFFICE, OFFICE_LOCATION_UNKNOWN, parsed.facts.officeLocation,
                    policy == null ? null : policy.unknownEligibility(), REVIEW_REQUIRED));
        } else if (city == null && policy != null && (policy.countriesAllowed() != null || policy.emergencyCountries() != null)) {
            var pieces = office.split(",", 2);
            String country = pieces.length == 2 ? COUNTRY_NAMES.get(OfferText.fold(pieces[1])) : null;
            if (country == null) result.add(unknown(Dimension.GEOGRAPHY, OFFICE_LOCATION_UNKNOWN, office, policy.unknownEligibility(), REVIEW_REQUIRED));
            else country(country, policy, result);
        }

        Integer cap = city != null && city.maxOfficeDays() != null ? city.maxOfficeDays() : policy == null ? null : policy.maxOfficeDays();
        var attendance = parsed.facts.attendance;
        var unknown = policy == null ? null : policy.unknownOfficeDays();
        if (parsed.attendanceConflict) {
            result.add(new Finding(Dimension.OFFICE, REVIEW_REQUIRED, EvidenceStatus.CONTRADICTORY, OFFICE_DAYS_CONFLICT, null));
        } else if (attendance == null) {
            result.add(unknown(Dimension.OFFICE, OFFICE_DAYS_UNKNOWN, null, unknown, REVIEW_REQUIRED));
        } else if (cap != null && attendance.period != AttendancePeriod.WEEK) {
            result.add(new Finding(Dimension.OFFICE, REVIEW_REQUIRED, EvidenceStatus.INCOMPARABLE, OFFICE_PERIOD_INCOMPARABLE, null));
        } else if (cap != null && attendance.minimum > cap) {
            result.add(confirmed(Dimension.OFFICE, EXCLUDED, OFFICE_DAYS_EXCEEDED, null));
        } else if (cap != null && attendance.maximum > cap) {
            result.add(confirmed(Dimension.OFFICE, REVIEW_REQUIRED, OFFICE_DAYS_CROSS_LIMIT, null));
        } else {
            result.add(confirmed(Dimension.OFFICE, ELIGIBLE, OFFICE_DAYS_ALLOWED, null));
        }
    }

    private static void country(String country, Location policy, List<Finding> findings) {
        if (policy == null) return;
        if (has(policy.emergencyCountries(), country)) {
            findings.add(confirmed(Dimension.GEOGRAPHY, EMERGENCY_ONLY, COUNTRY_EMERGENCY, country));
        } else if (policy.countriesAllowed() != null && !has(policy.countriesAllowed(), country)) {
            findings.add(confirmed(Dimension.GEOGRAPHY, EXCLUDED, COUNTRY_EXCLUDED, country));
        }
    }

    private static Scope scope(String value) {
        String folded = OfferText.fold(OfferText.bounded(value, 160)).replaceAll("[.!]$", "");
        String[] parts = folded.split("\\s+(?:except|excluding|poza|z wylaczeniem)\\s+", 2);
        var allowed = new HashSet<String>();
        var excluded = new HashSet<String>();
        boolean complete = region(parts[0], allowed);
        if (parts.length == 2) complete &= region(parts[1], excluded);
        return new Scope(Set.copyOf(allowed), Set.copyOf(excluded), complete, value);
    }

    private static boolean region(String value, Set<String> output) {
        String normalized = value.replaceFirst("^(?:only |tylko )", "").replaceFirst("(?: only| jedynie)$", "").strip();
        var regions = switch (normalized) {
            case "worldwide", "anywhere", "global", "globally", "caly swiat", "dowolny kraj" -> ISO;
            case "europe", "europa", "european countries" -> EUROPE;
            case "eu", "ue", "european union", "unia europejska", "eu countries" -> EU;
            case "eea", "eog", "european economic area", "europejski obszar gospodarczy" -> EEA;
            default -> Set.<String>of();
        };
        if (!regions.isEmpty()) {
            output.addAll(regions);
            return true;
        }
        String country = COUNTRY_NAMES.get(normalized);
        if (country != null) {
            output.add(country);
            return true;
        }
        var terms = normalized.split("\\s*(?:,|/|\\bor\\b|\\band\\b|\\blub\\b|\\bi\\b|&)\\s*");
        if (terms.length < 2) return false;
        return Arrays.stream(terms).map(String::strip).filter(term -> !term.isEmpty())
                .map(term -> region(term, output)).reduce(true, (first, second) -> first && second);
    }

    private static Attended attendance(String text) {
        var values = new HashSet<Attendance>();
        boolean invalid = false;
        for (Pattern pattern : List.of(OFFICE_DAYS, OFFICE_DAYS_FIRST, OFFICE_DAYS_PERIOD_FIRST)) {
            var match = pattern.matcher(text);
            while (match.find()) {
                int minimum = number(match.group(1));
                int maximum = match.group(2) == null ? minimum : number(match.group(2));
                String period = OfferText.fold(match.group(3) == null ? "" : match.group(3));
                var interval = switch (period) {
                    case "week", "weekly", "tydzien", "tygodniu", "tygodniowo" -> AttendancePeriod.WEEK;
                    case "month", "monthly", "miesiac", "miesiacu", "miesiecznie" -> AttendancePeriod.MONTH;
                    default -> AttendancePeriod.UNSPECIFIED;
                };
                if (minimum > maximum || maximum > (interval == AttendancePeriod.WEEK ? 7 : 31)) invalid = true;
                else values.add(new Attendance(minimum, maximum, interval));
            }
        }
        if (OCCASIONAL_OFFICE.matcher(text).find()) values.add(new Attendance(null, null, AttendancePeriod.OCCASIONAL));
        return new Attended(values.size() == 1 ? values.iterator().next() : null, invalid || values.size() > 1);
    }

    private static int number(String value) {
        return switch (OfferText.fold(value)) {
            case "zero" -> 0;
            case "one", "jeden", "jedna", "jedno" -> 1;
            case "two", "dwa" -> 2;
            case "three", "trzy" -> 3;
            case "four", "cztery" -> 4;
            case "five", "piec" -> 5;
            default -> Integer.parseInt(value);
        };
    }

    private static EnumSet<WorkMode> modes(String value) {
        var result = EnumSet.noneOf(WorkMode.class);
        if (value == null) return result;
        for (String token : OfferText.fold(value).split("\\s*(?:/|,|\\band\\b|\\bor\\b|\\blub\\b|\\bi\\b)\\s*")) {
            switch (token) {
                case "remote", "remote work", "zdalna", "zdalne" -> result.add(REMOTE);
                case "hybrid", "hybrid working", "hybrid working arrangement", "hybrydowa", "hybrydowe" -> result.add(HYBRID);
                case "onsite", "on-site", "on site", "stacjonarna", "stacjonarne" -> result.add(ONSITE);
                default -> { }
            }
        }
        return result;
    }

    private static Map<String, String> countryNames() {
        var names = new HashMap<String, String>();
        for (String code : ISO) {
            var locale = Locale.of("", code);
            names.put(code.toLowerCase(Locale.ROOT), code);
            names.put(OfferText.fold(locale.getDisplayCountry(Locale.ENGLISH)), code);
            names.put(OfferText.fold(locale.getDisplayCountry(Locale.of("pl"))), code);
        }
        names.putAll(Map.ofEntries(Map.entry("usa", "US"), Map.entry("u.s.", "US"), Map.entry("u.s.a.", "US"),
                Map.entry("united states of america", "US"), Map.entry("stany zjednoczone", "US"),
                Map.entry("uk", "GB"), Map.entry("u.k.", "GB"), Map.entry("wielka brytania", "GB"),
                Map.entry("great britain", "GB"), Map.entry("czech republic", "CZ"),
                Map.entry("polsce", "PL"), Map.entry("niemczech", "DE")));
        return Map.copyOf(names);
    }

    private static Set<String> codes(String list) { return Set.of(list.split(" ")); }

    private static Set<String> union(Set<String> first, Set<String> second) {
        var result = new HashSet<>(first);
        result.addAll(second);
        return Set.copyOf(result);
    }

    private static <T> boolean has(List<T> values, T value) { return values != null && values.contains(value); }

    private static boolean isUnspecifiedCity(String value, Location policy) {
        String folded = OfferText.fold(value);
        boolean configuredCity = policy != null && policy.cities() != null
                && policy.cities().stream().anyMatch(city -> canonicalCity(city.name()).equals(canonicalCity(value)));
        return (COUNTRY_NAMES.containsKey(folded) && !configuredCity)
                || folded.matches("(?iu)unknown|unspecified|not specified|tbd|flexible|multiple locations|several locations|"
                        + "do ustalenia|rozne lokalizacje|nieznane")
                || folded.matches(".*(?:/|\\bor\\b|\\blub\\b).*");
    }

    private static String canonicalCity(String city) {
        String name = OfferText.fold(city);
        return CITY_ALIASES.getOrDefault(name, name);
    }

    private static String nullable(String value) { return value == null ? null : OfferText.bounded(value, 160); }
}
