package com.workdone.backend.joboffer.eligibility;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.configuration.Preferences.City;
import com.workdone.backend.configuration.Preferences.Location;
import com.workdone.backend.configuration.Preferences.Relocation;
import com.workdone.backend.configuration.Preferences.WorkMode;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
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
    private static final Set<String> EMEA = union(EUROPE, codes("AE AO BH BI BJ BW BF CD CF CG CI CM CV DJ DZ EG ER ET GA GH GM "
            + "GN GQ GW IL IQ IR JO KE KM KW LB LR LS LY MA MG ML MR MU MW MZ NA NE NG OM PS QA RE RW SA SC SD SH SL SN SO SS ST "
            + "SY SZ TD TG TN TR TZ UG YE YT ZA ZM ZW"));
    private static final Map<String, String> COUNTRY_NAMES = countryNames();
    private static final Map<String, String> CITY_ALIASES = Map.ofEntries(
            Map.entry("warsaw", "warszawa"), Map.entry("cracow", "krakow"), Map.entry("krakau", "krakow"),
            Map.entry("bromberg", "bydgoszcz"), Map.entry("breslau", "wroclaw"), Map.entry("posen", "poznan"),
            Map.entry("danzig", "gdansk"), Map.entry("lodzi", "lodz"));
    private static final Pattern NOT_FULLY_REMOTE = Pattern.compile("(?iu)\\bnot\\h+(?:fully|100%)\\h+remote\\b");
    private static final Pattern NEGATIVE_REMOTE = Pattern.compile("(?iu)\\b(?:not remote|no remote work|remote work unavailable|"
            + "remote work (?:is )?not (?:available|offered)|bez pracy zdalnej|brak pracy zdalnej)\\b");
    private static final String MODE = "remote(?: work)?|zdaln[ae]|praca zdalna|hybrid(?: working(?: arrangement)?)?|"
            + "hybrydow[aeo]|on[- ]?site|stacjonarn[ae]";
    private static final String MODE_SEPARATOR = "(?:/|or\\b|lub\\b|albo\\b)";
    private static final Pattern EXPLICIT_MODE = Pattern.compile("(?imU)^\\h*(?:(?:work (?:mode|arrangement|model)|"
            + "tryb pracy|model pracy)\\h*(?:[:\\t]\\h*(?:\\R\\h*)?|\\R\\h*))?"
            + "(?:100%\\h+|fully\\h+)?(" + MODE + ")(?:\\h*" + MODE_SEPARATOR
            + "\\h*(" + MODE + "))?(?=[: .,;()\\s-]|$)");
    private static final Pattern FULLY_REMOTE = Pattern.compile("(?iu)(?:100%|\\bfully)\\h+remote\\b");
    private static final Pattern REMOTE_ROLE = Pattern.compile("(?iu)\\b(?:(?:role|job|position|work|opportunity|it|you|this) "
            + "(?:is|will be|can be|can work)|we offer|then|afterwards|this is a|we offer a)\\h+(?:fully|100%)\\h+remote\\b"
            + "(?!\\h+(?:teams?|clients?|customers?|support|services?)\\b)|\\b(?:następnie|docelowo) zdalnie\\b");
    private static final Pattern HEADQUARTERS = Pattern.compile("(?imU)^\\h*headquarters\\h*[:\\t]\\h*(?:\\R\\h*)?([^\\n]{1,160})$");
    private static final Pattern HYBRID_DECLARATION = Pattern.compile("(?iu)\\b(?:hybrid working arrangement|hybrid work model|"
            + "hybrydowy tryb pracy|w modelu hybrydowym)\\b");
    private static final Pattern REMOTE_OPPORTUNITY = Pattern.compile("(?iu)\\bthis is a remote opportunity\\b");
    private static final Pattern ONSITE_DECLARATION = Pattern.compile("(?iu)\\b(?:on[- ]?site only|wyłącznie stacjonarnie)\\b");
    private static final Pattern INITIAL = Pattern.compile("(?iu)\\b(?:initially on[- ]?site|on[- ]?site initially|początkowo stacjonarnie)\\b");
    private static final Pattern RELOCATION = Pattern.compile("(?iu)\\b(?:relocation (?:is )?(?:required|mandatory)|must relocate|"
            + "wymagana relokacja|konieczna relokacja)(?:\\s+(?:to|do)\\s+[^.!;\\n]{1,60})?");
    private static final Pattern TIME_ZONE = Pattern.compile("(?imu)(?:^\\h*(?:time zone|strefa czasowa)\\h*[:\\t]|"
            + "\\bmust overlap|\\brequired overlap|\\bwymagane pokrycie|"
            + "(?:must|wymagana praca) [^.!;\\n]{0,60}(?:working hours|time zone|strefie czasowej))[^.!;\\n]{0,60}");
    private static final Pattern OTHER_LOCATION = Pattern.compile("(?imU)^\\h*(?:(?:employer|company|client|customer)"
            + "\\h+(?:locations?|market|region)|headquarters|(?:our )?(?:global|international) team"
            + "|(?:lokalizacj[ae]|rynek)\\h+(?:pracodawcy|klientów))"
            + "\\h*(?:[:\\t]\\h*(?:\\R\\h*)?|\\R\\h*)[^\\n]{1,160}$");
    private static final Pattern LISTED_LOCATIONS = Pattern.compile("(?i)(?:one of )?(?:(?:the )?listed|(?:our|the) designated)"
            + " (?:countries|locations)[.]?");
    private static final Pattern CANDIDATE_SCOPE = Pattern.compile("(?imU)^\\h*(?:(?:candidate (?:location|eligibility)|"
            + "lokalizacja kandydata)\\h*[:\\t]\\h*(?:\\R\\h*)?|(?:candidates?|applicants?) must (?:be based|reside|live) in\\h+|"
            + "(?:only candidates|only applicants) based in\\h+|kandydat(?:ka)? musi mieszkać w\\h+|"
            + "location requirements\\h*(?:[:\\t]\\h*)?\\R\\h*based in\\h+)([^!;\\n]{1,160})[!]?$");
    private static final Pattern ROLE_SCOPE = Pattern.compile("(?imU)^\\h*we(?: are|['’]re) (?:seeking|hiring|looking for) (?:an? )?"
            + "([\\p{L} .]{2,45}?)[-–‑ ]based\\h+"
            + "(?![^\\n]*\\b(?:or|ideally|preferred|alternatively)\\b)[^!;\\n]{1,130}[!]?$");
    private static final Pattern CANDIDATE_ONLY = Pattern.compile("(?imU)^\\h*(.{1,140}?)(?:[- ]based (?:candidates?|applicants?))?"
            + "\\h+only[.!]?\\h*$");
    private static final Pattern REMOTE_SCOPE = Pattern.compile("(?imU)^\\h*(?:"
            + "(?:remote (?:eligibility|scope)|zasięg pracy zdalnej)\\h*[:\\t]\\h*(?:\\R\\h*)?|"
            + "(?:our remote[- ]first culture lets you|you can) work remotely from\\h+|"
            + "(?:(?:work\\h+)?(?:fully\\h+|100%\\h+)?remote|praca zdalna|zdalnie)"
            + "(?:\\h+(?:only|wyłącznie|tylko))?(?:\\h+(?:from|within|in|z|w)\\h+|\\h*[:(]\\h*|\\h+))"
            + "([^!;\\n]{1,160})$");
    private static final Pattern OFFICE_LOCATION = Pattern.compile("(?imu)^\\h*(?:(?:office(?: location)?|biuro|lokalizacja biura)"
            + "\\h*(?:[:\\t]\\h*(?:\\R\\h*)?|\\R\\h*)|"
            + "(?:hybrid|on[- ]?site) in\\h+|(?:hybrydowo|stacjonarnie)\\h+w\\h+)([^;\\n]{1,100})$");
    private static final Pattern OFFICE_HEADER = Pattern.compile("(?iu)^(?:office location|lokalizacja biura)\\h*:?$");
    private static final Pattern NAMED_OFFICE = Pattern.compile("(?u)\\b(?:(?:in|at|from) (?:the |our )?(\\p{Lu}[\\p{L}-]{1,30}) office"
            + "|(?:z biura|w biurze) klienta w (\\p{Lu}[\\p{L}-]{1,30}))\\b");
    private static final String COUNT = "(\\d{1,2}|one|two|three|four|five|zero|jed(?:en|na|no)|dwa|trzy|cztery|pięć)";
    private static final String OFFICE = "(?:(?:on[- ]?site|(?:at|in) (?:the |our )?(?:[\\p{L}-]{2,30} )?office)|w biurze|z biura|stacjonarnie)\\b";
    private static final String FREQUENCY = "(?:(?:per |a |each )?(week|weekly|month|monthly|tydzień|tygodniu|tygodniowo|miesiąc|miesiącu|miesięcznie))";
    private static final String RANGE = COUNT + "(?:\\h*(?:[-–—]|to|do)\\h*" + COUNT + ")?";
    private static final String DAYS = RANGE + "\\h+(?:days?|dni|dzień)";
    private static final Pattern OFFICE_DAYS = Pattern.compile("(?iu)\\b" + DAYS + "\\h+" + OFFICE + "(?:\\h+(?:w\\h+)?" + FREQUENCY + ")?");
    private static final Pattern OFFICE_DAYS_FIRST = Pattern.compile("(?iu)\\b" + OFFICE + "\\h*:\\h*" + DAYS + "(?:\\h+(?:w\\h+)?" + FREQUENCY + ")?");
    private static final Pattern OFFICE_DAYS_PERIOD_FIRST = Pattern.compile("(?iu)\\b" + DAYS + "\\h+(?:w\\h+)?" + FREQUENCY + "\\h+" + OFFICE);
    private static final Pattern OFFICE_DAY_NOUN = Pattern.compile("(?iu)\\b" + RANGE + "\\h+office days?\\h+(?:"
            + FREQUENCY + "|(?:are |is )?(?:mandatory|required))\\b");
    private static final Pattern OFFICE_VISITS = Pattern.compile("(?iu)\\b" + RANGE + "\\h*(?:x|raz(?:y)?|wizyt(?:y|a)?|visits?)\\h+"
            + "(?:w\\h+)?" + FREQUENCY + "\\h+" + OFFICE + "\\b");
    private static final Pattern MONTHLY_MEETINGS = Pattern.compile("(?iu)\\bin[- ]office meetings? "
            + "(?:are )?(?:(?:mandatory|required) and )?limited to no more than monthly\\b");
    private static final Pattern REQUIRED_MEETINGS = Pattern.compile("(?iu)\\b(?:mandatory|required) in[- ]office meetings?\\b|"
            + "\\bin[- ]office meetings? (?:are )?(?:mandatory|required)\\b|"
            + "\\b(?:obowiązkowe spotkania w biurze|spotkania w biurze są obowiązkowe)\\b");
    private static final Pattern OCCASIONAL_OFFICE = Pattern.compile("(?iu)\\b(?:occasional office visits|occasional on[- ]site|"
            + "sporadyczne wizyty w biurze|okazjonalne wizyty w biurze)\\b");
    private static final String LOWER_BOUND = "minimum|at least|co najmniej|min\\.?";
    private static final String UPPER_BOUND = "up to|at most|maximum|max\\.?|do|maksymalnie|maks\\.?";
    private static final Pattern OFFICE_CONTEXT_DAYS = Pattern.compile("(?imu)^\\h*(?:" + LOWER_BOUND + "|"
            + UPPER_BOUND + ")\\h+" + DAYS + "\\h+(?:w\\h+)?" + FREQUENCY + "[.]?\\h*$");
    private static final Pattern MINIMUM_DAYS = Pattern.compile("(?iu)\\b(?:" + LOWER_BOUND + ")\\h+$");
    private static final Pattern MAXIMUM_DAYS = Pattern.compile("(?iu)\\b(?:" + UPPER_BOUND + ")\\h+$");
    private static final String SHARE_MODE = "(remote|on[- ]?site|office|in (?:the )?office|zdalnie|w biurze|stacjonarnie)";
    private static final Pattern RATIO = Pattern.compile("(?iu)\\b(?:80%?\\h+" + SHARE_MODE
            + "\\h*(?:[/,]|and|i)\\h*20%?\\h+" + SHARE_MODE
            + "|80\\h*/\\h*20\\h+" + SHARE_MODE + "\\h*/\\h*" + SHARE_MODE + ")\\b");
    private static final Pattern TIME_BASE = Pattern.compile("(?iu)\\b(\\d{1,2})(?:[- ]day work ?(week|month)"
            + "| (?:working )?days per (week|month)| dni (tygodniowo|miesięcznie))\\b");
    private static final Pattern HYBRID_OPTION = Pattern.compile("(?imU)^\\h*(?:for (?:the )?hybrid (?:option|mode)|"
            + "wariant hybrydowy|hybrid(?: option)?|hybryda)\\h*[:\\t]");
    private static final Pattern GLOBAL_ATTENDANCE = Pattern.compile("(?iu)\\b(?:for (?:everyone|all (?:employees|candidates|work modes))|"
            + "regardless of (?:the )?(?:work )?mode|dla wszystkich (?:pracowników|kandydatów))\\b");
    private static final Pattern OFFICE_REQUIRED = Pattern.compile("(?iu)\\b(?:must (?:work|be) (?:from|in) (?:the |our )?office|"
            + "(?<!\\bno\\h)office attendance (?:is )?(?:mandatory|required)|mandatory (?:office attendance|on[- ]?site)|"
            + "obowiązkow[ae] (?:obecność|praca) w biurze|wymagana obecność w biurze)\\b");
    private static final Pattern TRAVEL = Pattern.compile("(?iu)\\b(?:business travel|business trips?|travel required|"
            + "podróże służbowe|wyjazdy służbowe|delegacje)\\b");
    private static final Pattern OPTIONAL = Pattern.compile("(?iu)\\b(?:optional|not required|non-mandatory|dobrowoln[ea]|niewymagan[ea])\\b");
    private static final String OFFICE_ALTERNATIVE = "\\h+(?:or|lub|albo)\\h+|\\h+/\\h+";
    private static final Pattern MULTIPLE_OFFICES = Pattern.compile("(?iu)\\b(?:and|oraz|both|i|obu)\\b|[/;]");
    private static final int MAX_WEEKS_TOUCHED_BY_MONTH = 6;

    private Geography() {}

    public enum AttendancePeriod { WEEK, MONTH, UNSPECIFIED, OCCASIONAL }

    public enum AttendanceUnit { DAYS, VISITS }

    public record Attendance(Integer minimum, Integer maximum, AttendancePeriod period, AttendanceUnit unit) {
        public Attendance(Integer minimum, Integer maximum, AttendancePeriod period) {
            this(minimum, maximum, period, AttendanceUnit.DAYS);
        }

        public Attendance { if (unit == null) unit = AttendanceUnit.DAYS; }
    }
    public record Facts(List<WorkMode> modes, String employerLocation, String candidateLocation, String officeLocation,
                        Attendance attendance, boolean initiallyOnsite, boolean relocationRequired, boolean timeZoneRestricted) {}
    private record Scope(Set<String> allowed, Set<String> excluded, boolean complete, String evidence) {}
    private record Attended(Attendance value, boolean conflict, boolean workdays) {}
    record Parsed(Facts facts, List<Scope> candidateScopes, List<Scope> remoteScopes, List<String> offices,
                  boolean modeConflict, boolean attendanceConflict, boolean travelRequired,
                  boolean independentOfficeCondition, boolean officePresenceRequired) {}

    public static boolean hasCandidateScope(JobOfferRecord offer) {
        var parsed = parse(offer, OfferText.eligibilityText(offer.rawDescription()));
        return !parsed.candidateScopes().isEmpty() || !parsed.remoteScopes().isEmpty();
    }

    static Parsed parse(JobOfferRecord offer, String description) {
        var meta = offer.sourceMetadata();
        String employer = meta == null ? null : meta.employerLocation();
        var headquarters = HEADQUARTERS.matcher(description);
        if (blank(employer) && (meta == null || meta.wwr() == null) && headquarters.find()) {
            employer = headquarters.group(1).strip();
        }
        String candidate = meta == null ? null : meta.candidateLocation();
        String location = listingLocation(offer, 200);
        // These mappers map the same source field to both location and candidateLocation.
        boolean remoteFeed = offer.provenance() != JobOfferRecord.Provenance.MANUAL
                && ("REMOTIVE".equals(offer.sourcePlatform()) || "JOBICY".equals(offer.sourcePlatform()));
        if (blank(candidate) && remoteFeed && !blank(location) && !location.equalsIgnoreCase(employer)) {
            candidate = location;
        }
        var posting = meta == null ? null : meta.employerPosting();
        var declared = modes(meta == null ? null : listingField(meta.workMode(), 100));
        if (declared.isEmpty() && posting != null) {
            declared.addAll(modes(listingField(posting.workplaceType(), 100)));
            if (declared.isEmpty() && Boolean.TRUE.equals(posting.remoteReported())) declared.add(REMOTE);
        }
        if (declared.isEmpty() && remoteFeed) declared.add(REMOTE);
        if (location.equalsIgnoreCase(employer)) location = "";
        var listingText = listingField(offer.title(), 240) + "\n" + location;
        var geographyText = OTHER_LOCATION.matcher(description).replaceAll("\n");
        var text = listingText + "\n" + geographyText;
        boolean noRemote = NEGATIVE_REMOTE.matcher(text).find();
        var partialNegation = NOT_FULLY_REMOTE.matcher(text);
        boolean notFullyRemote = partialNegation.find();
        var withoutNegation = NEGATIVE_REMOTE.matcher(partialNegation.replaceAll(" ")).replaceAll(" ");
        var role = REMOTE_ROLE.matcher(withoutNegation);
        boolean remoteRole = role.find();
        var scopeText = remoteRole ? role.replaceAll("\nRemote") : withoutNegation;
        var textModes = EnumSet.noneOf(WorkMode.class);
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
        if (REMOTE_OPPORTUNITY.matcher(withoutNegation).find() || remoteRole) textModes.add(REMOTE);
        if (ONSITE_DECLARATION.matcher(withoutNegation).find()) textModes.add(ONSITE);
        var candidateScopes = new ArrayList<Scope>();
        if (!blank(candidate)) candidateScopes.add(scope(candidate));
        collectScopes(CANDIDATE_SCOPE, geographyText, location, candidateScopes, false);
        collectScopes(ROLE_SCOPE, geographyText, location, candidateScopes, true);
        collectScopes(CANDIDATE_ONLY, text, location, candidateScopes, true);
        var remoteScopes = new ArrayList<Scope>();
        collectScopes(REMOTE_SCOPE, scopeText, location, remoteScopes, true);
        if (!remoteScopes.isEmpty()) textModes.add(REMOTE);
        boolean initial = INITIAL.matcher(text).find();
        var offices = offices(offer, geographyText, candidate, employer, declared, textModes, initial);
        var conditions = mandatoryConditions(geographyText);
        var attended = attendance(conditions, !offices.isEmpty() || declared.contains(HYBRID) || textModes.contains(HYBRID));
        boolean officeForHybridOption = alternatives && officeOnlyForHybridOption(conditions);
        boolean mandatoryWorkdays = !officeForHybridOption && (attended.workdays || OFFICE_REQUIRED.matcher(conditions).find());
        boolean officePresenceRequired = mandatoryWorkdays || !officeForHybridOption && (REQUIRED_MEETINGS.matcher(conditions).find()
                || attended.value != null && attended.value.minimum != null && attended.value.minimum > 0);
        boolean independentOfficeCondition = !officeForHybridOption && (officePresenceRequired || attended.value != null || attended.conflict);
        // Ogólne REMOTE może oznaczać pracę częściowo zdalną. Sama negacja nie potwierdza hybrydy.
        if (notFullyRemote && !noRemote && !initial && declared.contains(REMOTE)) {
            declared.remove(REMOTE);
            if (mandatoryWorkdays || textModes.contains(HYBRID)) declared.add(HYBRID);
        }
        boolean conflict = !initial && ((noRemote && (declared.contains(REMOTE) || textModes.contains(REMOTE)))
                || (notFullyRemote && (textModes.contains(REMOTE)
                    || meta != null && FULLY_REMOTE.matcher(listingField(meta.workMode(), 100)).find()))
                || (!declared.isEmpty() && !textModes.isEmpty() && !declared.containsAll(textModes) && !alternatives
                    && !(mandatoryWorkdays && (declared.contains(REMOTE) || textModes.contains(REMOTE))))
                || (declared.size() > 1 && !textModes.isEmpty() && java.util.Collections.disjoint(declared, textModes))
                || (declared.isEmpty() && textModes.size() > 1 && !alternatives && !mandatoryWorkdays));
        if (posting != null && posting.remoteReported() != null) {
            conflict |= posting.remoteReported() ? declared.contains(ONSITE) || declared.contains(HYBRID)
                    : declared.contains(REMOTE);
        }
        boolean useTextMode = declared.isEmpty() || initial && !textModes.isEmpty();
        var effectiveModes = useTextMode ? textModes : declared;
        if (!initial && alternatives) effectiveModes.addAll(textModes);
        if (!initial && mandatoryWorkdays && effectiveModes.contains(REMOTE)) {
            conflict |= FULLY_REMOTE.matcher(withoutNegation).find();
            effectiveModes.remove(REMOTE);
            if (effectiveModes.isEmpty()) effectiveModes.add(HYBRID);
        }
        if (noRemote) effectiveModes.remove(REMOTE);
        if (effectiveModes.isEmpty()) effectiveModes.add(initial ? ONSITE : UNKNOWN);
        return new Parsed(new Facts(List.copyOf(effectiveModes), nullable(employer), nullable(candidate),
                offices.isEmpty() ? null : String.join(" / ", offices), attended.value, initial,
                RELOCATION.matcher(description).find(), TIME_ZONE.matcher(description).find()),
                List.copyOf(candidateScopes), List.copyOf(remoteScopes), offices, conflict, attended.conflict,
                conditions.lines().anyMatch(line -> TRAVEL.matcher(line).find()
                        && !OfferText.fold(line).matches(".*\\b(?:no|without|bez|brak)\\b.*")),
                independentOfficeCondition, officePresenceRequired);
    }

    private static boolean requiresOffice(String text, boolean officeContext) {
        var attended = attendance(text, officeContext);
        return attended.value != null || attended.conflict || OFFICE_REQUIRED.matcher(text).find()
                || REQUIRED_MEETINGS.matcher(text).find();
    }

    private static boolean officeOnlyForHybridOption(String description) {
        var hybrid = HYBRID_OPTION.matcher(description);
        if (!hybrid.find() || requiresOffice(description.substring(0, hybrid.start()), true)
                || GLOBAL_ATTENDANCE.matcher(description).find()) return false;
        var lines = description.substring(hybrid.start()).split("\n");
        int end = 1;
        while (end < lines.length && (OFFICE_LOCATION.matcher(lines[end]).find() || OFFICE_HEADER.matcher(lines[end]).matches()
                || RequirementSections.heading(new OfferText.Line(lines[end], false, false)) == null)) end++;
        return requiresOffice(String.join("\n", Arrays.copyOfRange(lines, 0, end)), true)
                && !requiresOffice(String.join("\n", Arrays.copyOfRange(lines, end, lines.length)), true);
    }

    private static String listingLocation(JobOfferRecord offer, int limit) {
        // 09B przekazuje lokalizację z karty NFJ do location bez potwierdzenia jej znaczenia.
        if ("nofluffjobs".equals(offer.sourcePlatform()) && offer.provenance() == JobOfferRecord.Provenance.PROVIDER)
            return "";
        return listingField(offer.location(), limit);
    }

    private static String listingField(String value, int limit) {
        if (value == null || value.length() > limit || RequirementSections.agentInstruction(OfferText.fold(value))) return "";
        return OfferText.bounded(value, limit).replaceAll("\\R", " ");
    }

    private static void collectScopes(Pattern pattern, String text, String location, List<Scope> scopes, boolean requireKnownRegion) {
        var matcher = pattern.matcher(text);
        while (matcher.find()) {
            var captured = matcher.group(1).replaceFirst("\\)\\h*[.!]?$", "");
            if (pattern == REMOTE_SCOPE) {
                captured = captured.replaceFirst("(?iu)\\h+(?:(?:serving|supporting|for)\\h+[^.!]*\\b(?:clients|customers)"
                        + "|(?:przy obsłudze|obsługując|dla)\\h+klientów\\b[^.!]*)[.]?$", "");
            }
            boolean referencesLocations = LISTED_LOCATIONS.matcher(captured).matches();
            var scope = scope(referencesLocations ? location : captured);
            if (!requireKnownRegion || referencesLocations || !scope.allowed.isEmpty()) {
                if (scopes.size() >= 5) {
                    scopes.add(new Scope(Set.of(), Set.of(), false, null));
                    return;
                }
                scopes.add(scope);
            }
        }
    }

    private static List<String> offices(JobOfferRecord offer, String description, String candidate, String employer,
                                         Set<WorkMode> declared, Set<WorkMode> textModes, boolean initial) {
        var matcher = OFFICE_LOCATION.matcher(description);
        var stated = matcher.results().limit(5).map(match -> match.group(1).strip().replaceFirst("[.!]$", ""))
                .distinct().toList();
        if (stated.size() == 1) return Arrays.stream(stated.getFirst().split(OFFICE_ALTERNATIVE)).map(String::strip).toList();
        if (stated.size() > 1) return List.of(); // The relationship between these offices is unspecified.
        var namedOffices = NAMED_OFFICE.matcher(description).results().limit(5)
                .map(match -> match.group(1) == null ? match.group(2) : match.group(1)).distinct().toList();
        if (!namedOffices.isEmpty()) return namedOffices.size() == 1 ? namedOffices : List.of();
        var metadata = offer.sourceMetadata();
        var posting = metadata == null ? null : metadata.employerPosting();
        if (posting != null && posting.offices() != null && !posting.offices().isEmpty()) {
            return posting.offices().size() == 1 ? posting.offices() : List.of();
        }
        var listing = metadata == null ? null : metadata.listing();
        boolean onsiteOption = initial || declared.contains(HYBRID) || declared.contains(ONSITE)
                || textModes.contains(HYBRID) || textModes.contains(ONSITE);
        if (onsiteOption && posting == null && listing != null && listing.locations() != null) {
            return listing.locations().stream().limit(16).map(value -> OfferText.bounded(value, 100)).toList();
        }
        var location = listingLocation(offer, 100);
        if (onsiteOption && blank(candidate) && !blank(location) && !location.equalsIgnoreCase(employer)
                && !COUNTRY_NAMES.containsKey(OfferText.fold(location)) && modes(location).isEmpty()
                && !EXPLICIT_MODE.matcher(location).find()) {
            return Arrays.stream(OfferText.bounded(location, 100).split(OFFICE_ALTERNATIVE)).map(String::strip).toList();
        }
        return List.of();
    }

    static List<Finding> evaluate(Parsed parsed, Location policy) {
        var result = new ArrayList<Finding>();
        if (parsed.facts.relocationRequired) {
            boolean forbidden = policy != null && policy.relocation() == Relocation.UNWILLING;
            result.add(confirmed(Dimension.RELOCATION, forbidden ? EXCLUDED : REVIEW_REQUIRED,
                    forbidden ? RELOCATION_EXCLUDED : RELOCATION_REVIEW, null));
        }
        if (parsed.travelRequired) {
            result.add(new Finding(Dimension.OFFICE, REVIEW_REQUIRED, EvidenceStatus.INCOMPARABLE, TRAVEL_REVIEW, null));
        }
        if (parsed.facts.timeZoneRestricted) {
            result.add(confirmed(Dimension.TIME_ZONE, REVIEW_REQUIRED, TIME_ZONE_REVIEW, null));
        }
        // A candidate requirement applies even when the working arrangement is uncertain.
        boolean incompatibleScopes = parsed.facts.modes.equals(List.of(REMOTE))
                && parsed.candidateScopes.stream().filter(Scope::complete).anyMatch(candidate -> parsed.remoteScopes.stream()
                .filter(Scope::complete).anyMatch(remote -> !compatible(candidate, remote)));
        if (parsed.modeConflict) {
            result.add(new Finding(Dimension.WORK_MODE, REVIEW_REQUIRED, EvidenceStatus.CONTRADICTORY, MODE_CONFLICT, null));
        } else {
            var assessedModes = parsed.facts.initiallyOnsite ? List.of(ONSITE) : parsed.facts.modes;
            var options = assessedModes.stream().map(mode -> evaluateMode(mode, parsed, policy, incompatibleScopes)).toList();
            result.addAll(best(options));
        }
        if (incompatibleScopes) {
            result.add(new Finding(Dimension.GEOGRAPHY, REVIEW_REQUIRED, EvidenceStatus.CONTRADICTORY, SCOPE_CONFLICT,
                    parsed.candidateScopes.getFirst().evidence));
        } else if (!parsed.candidateScopes.isEmpty()) {
            evaluateScope(parsed.candidateScopes, policy, result);
        }
        return result;
    }

    private static List<Finding> best(List<List<Finding>> options) {
        return options.stream().min(Comparator.comparing(Eligibility::outcome)
                .thenComparing(findings -> findings.stream().anyMatch(finding -> finding.status() != EvidenceStatus.CONFIRMED)))
                .orElseThrow();
    }

    private static List<Finding> evaluateMode(WorkMode mode, Parsed parsed, Location policy, boolean incompatibleScopes) {
        var result = new ArrayList<Finding>();
        if (mode == UNKNOWN) {
            result.add(unknown(Dimension.WORK_MODE, MODE_UNKNOWN, null, policy == null ? null : policy.unknownEligibility(), REVIEW_REQUIRED));
            if (parsed.independentOfficeCondition) result.addAll(evaluateOffice(mode, parsed, policy));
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
        if (mode == REMOTE && !incompatibleScopes && (!parsed.remoteScopes.isEmpty() || parsed.candidateScopes.isEmpty())) {
            evaluateScope(parsed.remoteScopes, policy, result);
        }
        if (mode == HYBRID || mode == ONSITE || parsed.independentOfficeCondition)
            result.addAll(evaluateOffice(mode, parsed, policy));
        return result;
    }

    private static List<Finding> evaluateOffice(WorkMode mode, Parsed parsed, Location policy) {
        if ((mode == REMOTE || mode == UNKNOWN) && !parsed.officePresenceRequired) {
            var result = new ArrayList<Finding>();
            officeAttendance(parsed, policy, policy == null ? null : policy.maxOfficeDays(), result);
            return result;
        }
        var offices = parsed.offices.isEmpty() ? java.util.Collections.<String>singletonList(null) : parsed.offices;
        return best(offices.stream().<List<Finding>>map(location -> {
            var findings = new ArrayList<Finding>();
            office(mode, parsed, location, policy, findings);
            return findings;
        }).toList());
    }

    private static void evaluateScope(List<Scope> scopes, Location policy, List<Finding> result) {
        var unknown = policy == null ? null : policy.unknownEligibility();
        var complete = scopes.stream().filter(Scope::complete).toList();
        var first = complete.stream().min(Comparator.comparingInt(scope -> effectiveCountries(scope).size())).orElse(null);
        String evidence = scopes.isEmpty() ? null : scopes.getFirst().evidence;
        if (complete.stream().anyMatch(left -> complete.stream().anyMatch(right -> !compatible(left, right)))) {
            result.add(new Finding(Dimension.GEOGRAPHY, REVIEW_REQUIRED, EvidenceStatus.CONTRADICTORY, SCOPE_CONFLICT, evidence));
            return;
        }
        String home = policy == null ? null : policy.homeCountry();
        if (home == null) {
            if (first != null && first.allowed.equals(ISO) && first.excluded.isEmpty()
                    && (policy == null || policy.countriesAllowed() == null && policy.emergencyCountries() == null)) {
                result.add(confirmed(Dimension.GEOGRAPHY, ELIGIBLE, SCOPE_ALLOWED, first.evidence));
            } else {
                result.add(unknown(Dimension.GEOGRAPHY, HOME_COUNTRY_UNKNOWN, evidence, unknown, REVIEW_REQUIRED));
            }
            return;
        }
        country(home, policy, result);
        if (first == null || scopes.stream().anyMatch(scope -> !scope.complete)) {
            result.add(unknown(Dimension.GEOGRAPHY, SCOPE_UNKNOWN, evidence, unknown, REVIEW_REQUIRED));
            return;
        }
        boolean allowed = first.allowed.contains(home) && !first.excluded.contains(home);
        result.add(confirmed(Dimension.GEOGRAPHY, allowed ? ELIGIBLE : EXCLUDED,
                allowed ? SCOPE_ALLOWED : SCOPE_EXCLUDED, first.evidence));
    }

    private static boolean compatible(Scope left, Scope right) {
        var a = effectiveCountries(left);
        var b = effectiveCountries(right);
        if (a.equals(b)) return true;
        // Nie zawężamy deklaracji wyłączności ani zakresów z wyjątkami.
        return !exclusive(left) && !exclusive(right) && (a.containsAll(b) || b.containsAll(a));
    }

    private static boolean exclusive(Scope scope) {
        return !scope.excluded.isEmpty() || OfferText.fold(scope.evidence).matches(".*\\b(?:only|tylko|jedynie)\\b.*");
    }

    private static Set<String> effectiveCountries(Scope scope) {
        var countries = new HashSet<>(scope.allowed);
        countries.removeAll(scope.excluded);
        return countries;
    }

    private static void office(WorkMode mode, Parsed parsed, String office, Location policy, List<Finding> result) {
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
                if ((mode == HYBRID || mode == ONSITE) && city.modes() != null && !has(city.modes(), mode)) {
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
        officeAttendance(parsed, policy, cap, result);
    }

    private static void officeAttendance(Parsed parsed, Location policy, Integer cap, List<Finding> result) {
        var attendance = parsed.facts.attendance;
        var unknown = policy == null ? null : policy.unknownOfficeDays();
        if (parsed.attendanceConflict) {
            result.add(new Finding(Dimension.OFFICE, REVIEW_REQUIRED, EvidenceStatus.CONTRADICTORY, OFFICE_DAYS_CONFLICT, null));
        } else if (attendance == null) {
            result.add(unknown(Dimension.OFFICE, OFFICE_DAYS_UNKNOWN, null, unknown, REVIEW_REQUIRED));
        } else if (cap != null && attendance.unit == AttendanceUnit.VISITS && attendance.period != AttendancePeriod.OCCASIONAL) {
            result.add(new Finding(Dimension.OFFICE, REVIEW_REQUIRED, EvidenceStatus.INCOMPARABLE, OFFICE_UNIT_INCOMPARABLE, null));
        } else if (cap != null && attendance.unit == AttendanceUnit.DAYS && (attendance.period == AttendancePeriod.WEEK && attendance.minimum > cap
                || attendance.period == AttendancePeriod.MONTH && attendance.minimum > cap * MAX_WEEKS_TOUCHED_BY_MONTH)) {
            result.add(confirmed(Dimension.OFFICE, EXCLUDED, OFFICE_DAYS_EXCEEDED, null));
        } else if (cap != null && attendance.period != AttendancePeriod.WEEK) {
            result.add(new Finding(Dimension.OFFICE, REVIEW_REQUIRED, EvidenceStatus.INCOMPARABLE, OFFICE_PERIOD_INCOMPARABLE, null));
        } else if (cap != null && attendance.maximum != null && attendance.maximum > cap) {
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
        String[] parts = folded.split(",?\\s+(?:except|excluding|poza|z wylaczeniem)\\s+", 2);
        var allowed = new HashSet<String>();
        var excluded = new HashSet<String>();
        boolean complete = region(parts[0], allowed) && value.length() <= 160;
        if (parts.length == 2) complete &= region(parts[1], excluded);
        return new Scope(Set.copyOf(allowed), Set.copyOf(excluded), complete, value);
    }

    private static boolean region(String value, Set<String> output) {
        String normalized = value.replaceFirst("^(?:(?:only|tylko) )?(?:the )?", "")
                .replaceFirst("(?: only| jedynie)$", "").strip();
        var regions = switch (normalized) {
            case "worldwide", "anywhere", "global", "globally", "caly swiat", "dowolny kraj" -> ISO;
            case "europe", "europa", "european countries" -> EUROPE;
            case "emea", "europe middle east and africa", "europe, middle east and africa" -> EMEA;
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

    private static String mandatoryConditions(String description) {
        if (!OPTIONAL.matcher(description).find()) return description;
        return description.lines().map(line -> {
            if (!OPTIONAL.matcher(line).find()) return line;
            var parts = line.split("(?iu)\\h*[,;]\\h*|\\h+(?:and|but|oraz|ale|i|however|natomiast)\\h+");
            return String.join("\n", Arrays.stream(parts).filter(part -> !OPTIONAL.matcher(part).find()).toList());
        }).collect(java.util.stream.Collectors.joining("\n"));
    }

    private static Attended attendance(String text, boolean officeContext) {
        var values = new HashSet<Attendance>();
        boolean invalid = false;
        boolean workdays = false;
        for (String line : text.split("[;\\n]")) {
            var ratio = RATIO.matcher(line);
            while (ratio.find()) {
                int index = ratio.group(1) == null ? 3 : 1;
                boolean remoteFirst = ratio.group(index).matches("(?iu)remote|zdalnie");
                if (remoteFirst == ratio.group(index + 1).matches("(?iu)remote|zdalnie")) continue;
                workdays = true;
                var base = TIME_BASE.matcher(line);
                if (!base.find()) continue;
                int total = Integer.parseInt(base.group(1));
                var period = base.group().matches("(?iu).*(?:month|miesięcznie)") ? AttendancePeriod.MONTH : AttendancePeriod.WEEK;
                if (base.find() || total == 0 || total % 5 != 0 || total > (period == AttendancePeriod.WEEK ? 7 : 31)) {
                    continue;
                }
                int days = total / 5 * (remoteFirst ? 1 : 4);
                values.add(new Attendance(days, days, period));
            }
        }
        var patterns = new ArrayList<>(List.of(OFFICE_DAYS, OFFICE_DAYS_FIRST, OFFICE_DAYS_PERIOD_FIRST, OFFICE_DAY_NOUN, OFFICE_VISITS));
        if (officeContext) patterns.add(OFFICE_CONTEXT_DAYS);
        for (Pattern pattern : patterns) {
            var match = pattern.matcher(text);
            while (match.find()) {
                var unit = pattern == OFFICE_VISITS ? AttendanceUnit.VISITS : AttendanceUnit.DAYS;
                int minimum = number(match.group(1));
                int maximum = match.group(2) == null ? minimum : number(match.group(2));
                String period = OfferText.fold(match.group(3) == null ? "" : match.group(3));
                var interval = switch (period) {
                    case "week", "weekly", "tydzien", "tygodniu", "tygodniowo" -> AttendancePeriod.WEEK;
                    case "month", "monthly", "miesiac", "miesiacu", "miesiecznie" -> AttendancePeriod.MONTH;
                    default -> AttendancePeriod.UNSPECIFIED;
                };
                int periodMaximum = unit == AttendanceUnit.VISITS ? 99 : interval == AttendancePeriod.WEEK ? 7 : 31;
                if (match.group(2) == null) {
                    var prefix = pattern == OFFICE_CONTEXT_DAYS
                            ? text.substring(match.start(), match.start(1))
                            : text.substring(Math.max(0, match.start() - 24), match.start());
                    if (MAXIMUM_DAYS.matcher(prefix).find()) minimum = 0;
                    else if (MINIMUM_DAYS.matcher(prefix).find()) maximum = periodMaximum;
                }
                if (minimum > maximum || maximum > periodMaximum) invalid = true;
                else values.add(new Attendance(minimum, maximum, interval, unit));
                workdays |= unit == AttendanceUnit.DAYS && (maximum > 0 || minimum > 0);
            }
        }
        if (OCCASIONAL_OFFICE.matcher(text).find()) values.add(new Attendance(null, null, AttendancePeriod.OCCASIONAL, AttendanceUnit.VISITS));
        if (MONTHLY_MEETINGS.matcher(text).find()) values.add(new Attendance(0, 1, AttendancePeriod.MONTH, AttendanceUnit.VISITS));
        return new Attended(values.size() == 1 ? values.iterator().next() : null, invalid || values.size() > 1, workdays);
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
                case "remote", "remote work", "fully remote", "100% remote", "praca zdalna", "zdalna", "zdalne" -> result.add(REMOTE);
                case "hybrid", "hybrid working", "hybrid working arrangement", "hybrydowa", "hybrydowe", "hybrydowo" -> result.add(HYBRID);
                case "onsite", "on-site", "on site", "stacjonarna", "stacjonarne" -> result.add(ONSITE);
                default -> { }
            }
        }
        return result;
    }

    public static String countryCode(String name) {
        return COUNTRY_NAMES.get(OfferText.fold(name));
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
                Map.entry("polsce", "PL"), Map.entry("polski", "PL"), Map.entry("niemczech", "DE"),
                Map.entry("niemiec", "DE"), Map.entry("irlandii", "IE")));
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
                || MULTIPLE_OFFICES.matcher(folded).find()
                || value.split(",", -1).length > 2
                || value.contains(",") && COUNTRY_NAMES.containsKey(OfferText.fold(value.split(",", 2)[0]))
                || value.contains(",") && !COUNTRY_NAMES.containsKey(OfferText.fold(value.split(",", 2)[1]));
    }

    private static String canonicalCity(String city) {
        String name = OfferText.fold(city);
        return CITY_ALIASES.getOrDefault(name, name);
    }

    private static boolean blank(String value) { return value == null || value.isBlank(); }

    private static String nullable(String value) { return blank(value) ? null : OfferText.bounded(value, 160); }
}
