package com.workdone.backend.joboffer.eligibility;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.model.Opportunity;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.workdone.backend.common.model.SourceMetadata;
import com.workdone.backend.configuration.Preferences.Basis;
import com.workdone.backend.configuration.Preferences.Contract;
import com.workdone.backend.configuration.Preferences.Period;
import com.workdone.backend.configuration.Preferences.Vat;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Currency;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

public final class RemunerationParser {
    public enum Status { MISSING, PARSED, PARTIAL, INVALID }
    public enum Source { PROVIDER_FIELDS, MANUAL_FIELDS, ADVERTISED_PROJECT_BUDGET, SALARY_TEXT, LABELED_DESCRIPTION }
    public enum WorkloadKind { FULL_TIME, PART_TIME, UNKNOWN }

    public record Workload(WorkloadKind kind, BigDecimal fraction, BigDecimal hoursPerWeek,
                           @JsonInclude(JsonInclude.Include.NON_NULL) BigDecimal estimatedProjectHours) {
        public Workload(WorkloadKind kind, BigDecimal fraction, BigDecimal hoursPerWeek) {
            this(kind, fraction, hoursPerWeek, null);
        }
    }
    public record Range(BigDecimal minimum, BigDecimal maximum, String currency, Period period, Basis basis,
                        Contract contract, Vat vat, Workload workload, Source source, String original) {}
    public record Parsed(Status status, List<Range> alternatives) {}

    private static final Pattern DESCRIPTION = Pattern.compile("(?imU)^\\h*(?:salary(?: range)?|compensation|wynagrodzenie|"
            + "stawka|fixed budget|budżet projektu)\\h*:\\h*[^\\n]{1,320}");
    private static final Pattern MONEY_LABEL = Pattern.compile("(?iu)\\b(?:salary(?: range)?|compensation|wynagrodzenie|stawka|"
            + "fixed budget|budzet projektu|budget)\\s*:");
    private static final Pattern CURRENCY = Pattern.compile("(?<![\\p{L}\\p{N}])([A-Z]{3})(?![\\p{L}\\p{N}])");
    private static final Pattern VAT_EXCLUDED = Pattern.compile("(?iu)(?:\\+\\s*VAT|\\b(?:excluding|excl\\.?|without|bez)\\s+VAT\\b)");
    private static final Pattern VAT_INCLUDED = Pattern.compile("(?iu)\\b(?:including|incl\\.?|with|z)\\s+VAT\\b");
    private static final Pattern GROSS = Pattern.compile("(?iu)\\b(?:gross|brutto)\\b");
    private static final Pattern NET = Pattern.compile("(?iu)\\b(?:net|netto|take.home)\\b");
    private static final Pattern INVOICE = Pattern.compile("(?iu)\\b(?:invoice|faktura|fakture|fakturze)\\b");
    private static final Map<Contract, Pattern> CONTRACTS = Map.of(
            Contract.EMPLOYMENT, term("uop|umowa o prace|employment contract"),
            Contract.BUSINESS_TO_BUSINESS, term("b2b|business.to.business|self.employed"),
            Contract.CIVIL_CONTRACT, term("umowa zlecenie|umowa o dzielo|civil contract"),
            Contract.FREELANCE, term("freelance|freelancer|freelancing"));
    private static final Map<Period, Pattern> PERIODS = Map.of(
            Period.HOURLY, term("hourly|per hour|an hour|za godzine|godzinowo"),
            Period.DAILY, term("daily|per day|a day|za dzien|dziennie"),
            Period.WEEKLY, term("weekly|per week|a week|na tydzien|tygodniowo"),
            Period.MONTHLY, term("monthly|per month|a month|na miesiac|miesiecznie"),
            Period.ANNUAL, term("annual(?:ly)?|yearly|per year|a year|rocznie|na rok"),
            Period.FIXED_PROJECT, term("fixed.price|fixed budget|fixed.project|budzet projektu|za projekt"));
    private static final Pattern SLASH = Pattern.compile("(?iu)/\\s*(hour|hours|h|godz\\.?|godzine|day|dzien|week|tydzien|month|"
            + "miesiac|mies\\.?|mo|year|rok|yr|project|projekt)\\b");
    private static final String AMOUNT = "(\\d[\\d .,'’]*[kK]?)";
    private static final Pattern AMOUNTS = Pattern.compile("(?iu)^(?:(from|od|up to|do|max(?:imum)?|min(?:imum)?)\\s+)?"
            + AMOUNT + "(?:\\s*(?:[–—-]|to|do)\\s*" + AMOUNT + ")?$");
    private static final Pattern PART_TIME = term("part.time|czesc etatu|pol etatu|half.time");
    private static final Pattern FULL_TIME = term("full.time|pelny etat|caly etat");
    private static final Pattern FRACTION = Pattern.compile("(?iu)\\b(0[.,]\\d{1,3}|1(?:[.,]0+)?|[1-9]\\d?\\s*%|100\\s*%)\\s*(?:fte|etatu|etat)\\b");
    private static final Pattern HOURS = Pattern.compile("(?iu)\\b(\\d{1,3})\\s*(?:working )?(?:hours?|hrs?|godzin(?:y)?)\\s*(?:per week|a week|tygodniowo|w tygodniu)\\b");

    private RemunerationParser() {}

    public static Parsed parse(JobOfferRecord offer) { return parse(offer, OfferText.text(offer.rawDescription())); }

    static Parsed parse(JobOfferRecord offer, String description) {
        var reportedContracts = contracts(offer);
        var work = workload(offer, description);
        var metadata = offer.sourceMetadata();
        if (metadata != null && metadata.listing() != null && metadata.listing().remuneration() != null) {
            var listed = listingRemuneration(metadata.listing().remuneration(), work);
            if (listed != null) return listed;
        }
        if (metadata != null && metadata.employerPosting() != null && metadata.employerPosting().compensation() != null
                && !metadata.employerPosting().compensation().isEmpty()) return new Parsed(Status.MISSING, List.of());
        var opportunity = offer.opportunity();
        if (opportunity != null && opportunity.project() != null
                && opportunity.origin() == Opportunity.Origin.MARKETPLACE_CLASSIFIED) {
            var budget = opportunity.project().advertisedBudget();
            if (budget == null || budget.minimum() == null && budget.maximum() == null)
                return new Parsed(Status.MISSING, List.of());
            return finish(List.of(new Range(budget.minimum(), budget.maximum(), currency(budget.currency()),
                    structuredPeriod(budget.period()), null, Contract.FREELANCE, null, work,
                    Source.ADVERTISED_PROJECT_BUDGET, null)), false);
        }
        var raw = offer.rawSalary();
        if (raw != null && offer.provenance() == JobOfferRecord.Provenance.MANUAL) {
            var contract = field(raw, "salaryContract", Contract.class);
            return finish(List.of(new Range(amount(raw.get("salaryMin")), amount(raw.get("salaryMax")),
                    raw.get("salaryCurrency"), field(raw, "salaryPeriod", Period.class),
                    field(raw, "salaryBasis", Basis.class), contract == null ? single(reportedContracts) : contract,
                    field(raw, "salaryVat", Vat.class), work, Source.MANUAL_FIELDS,
                    OfferText.bounded(offer.salaryRange(), 240))), false);
        }
        if (raw != null && (present(raw.get("salaryMin")) || present(raw.get("salaryMax")))
                && parseContracts(offer.salaryRange()).size() < 2) {
            return structured(raw, offer.salaryRange(), single(reportedContracts), work);
        }
        var clauses = new ArrayList<String>();
        Source source;
        if (present(offer.salaryRange()) && !offer.salaryRange().strip().matches("(?iu)n/?a|not disclosed|undisclosed|do uzgodnienia|"
                + "competitive(?: salary)?|negotiable|depending on experience|doe|wynagrodzenie do uzgodnienia")) {
            source = Source.SALARY_TEXT;
            clauses.addAll(split(OfferText.bounded(offer.salaryRange(), 960)));
        } else {
            source = Source.LABELED_DESCRIPTION;
            var matcher = DESCRIPTION.matcher(description);
            while (matcher.find() && clauses.size() < 4) {
                clauses.addAll(split(matcher.group()));
            }
        }
        if (clauses.isEmpty()) return new Parsed(Status.MISSING, List.of());
        var ranges = new ArrayList<Range>();
        boolean invalid = clauses.size() > 4;
        for (var clause : clauses.stream().limit(4).toList()) {
            var range = textRange(clause, source, single(reportedContracts), work);
            if (range == null) invalid = true;
            else ranges.add(range);
        }
        boolean conflict = ranges.stream().filter(r -> r.contract != null).anyMatch(a -> ranges.stream()
                .anyMatch(b -> a != b && a.contract == b.contract && a.basis == b.basis && a.period == b.period
                        && java.util.Objects.equals(a.currency, b.currency)
                        && (!java.util.Objects.equals(a.minimum, b.minimum) || !java.util.Objects.equals(a.maximum, b.maximum))));
        return finish(ranges, invalid || conflict);
    }

    private static Parsed listingRemuneration(List<SourceMetadata.Pay> pay, Workload workload) {
        var ranges = new ArrayList<Range>();
        boolean invalid = false;
        for (var entry : pay) {
            var min = entry.minimum();
            var max = entry.maximum();
            if (min == null && max == null) continue;
            if (inverted(min, max)) {
                invalid = true;
                continue;
            }
            // Wartość Fixed określa stałą kwotę bez wskazania jednostki rozliczenia.
            var period = "fixed".equalsIgnoreCase(entry.period()) ? null : structuredPeriod(entry.period());
            ranges.add(new Range(min, max, currency(entry.currency()), period, null,
                    listingContract(entry.contract()), null, workload, Source.PROVIDER_FIELDS, null));
        }
        return ranges.isEmpty() && !invalid ? null : finish(ranges, invalid);
    }

    private static Contract listingContract(String value) {
        if ("UZ".equalsIgnoreCase(value) || "UoD".equalsIgnoreCase(value)) return Contract.CIVIL_CONTRACT;
        return single(parseContracts(value));
    }

    private static <E extends Enum<E>> E field(Map<String, String> fields, String name, Class<E> type) {
        String value = fields.get(name);
        return value == null ? null : Enum.valueOf(type, value);
    }

    private static List<String> split(String text) {
        return List.of(text.split("\\s*(?:[;|\\n]|/\\s*(?=(?:UoP|B2B|freelance)\\b|\\d)|"
                + "\\b(?:or|lub)\\h+(?=(?:UoP|B2B|freelance)\\b))\\s*")).stream().filter(RemunerationParser::present).toList();
    }

    private static Parsed structured(Map<String, String> fields, String original, Contract fallbackContract, Workload work) {
        var min = amount(fields.get("salaryMin"));
        var max = amount(fields.get("salaryMax"));
        if (present(fields.get("salaryMin")) && min == null || present(fields.get("salaryMax")) && max == null
                || inverted(min, max)) return new Parsed(Status.INVALID, List.of());
        var contract = single(parseContracts(fields.get("salaryContract")));
        var folded = OfferText.fold(OfferText.bounded(original, 240));
        if (contract == null) contract = single(parseContracts(original));
        if (contract == null) contract = fallbackContract;
        var structuredVat = vat(OfferText.fold(OfferText.bounded(fields.get("salaryVat"), 40)));
        var textVat = vat(folded);
        if (structuredVat != null && textVat != null && structuredVat != textVat) return new Parsed(Status.INVALID, List.of());
        var vat = structuredVat == null ? textVat : structuredVat;
        var basis = basis(OfferText.fold(OfferText.bounded(fields.get("salaryBasis"), 40)) + " " + folded, contract, vat);
        var period = structuredPeriod(fields.get("salaryPeriod"));
        // A provider label can supply missing basis and VAT only for a single structured range.
        if (folded.contains(";") || parseContracts(original).size() > 1
                || VAT_INCLUDED.matcher(folded).find() && VAT_EXCLUDED.matcher(folded).find()
                || GROSS.matcher(folded).find() && (NET.matcher(folded).find() || vat != null))
            return new Parsed(Status.INVALID, List.of());
        return finish(List.of(new Range(min, max, currency(fields.get("salaryCurrency")), period, basis,
                contract, vat, work, Source.PROVIDER_FIELDS, OfferText.bounded(original, 240))), false);
    }

    private static Period structuredPeriod(String value) {
        return switch (OfferText.fold(OfferText.bounded(value, 40))) {
            case "h", "hour", "hourly" -> Period.HOURLY;
            case "day", "daily" -> Period.DAILY;
            case "week", "weekly" -> Period.WEEKLY;
            case "month", "monthly" -> Period.MONTHLY;
            case "year", "annual", "annually", "yearly" -> Period.ANNUAL;
            case "fixed", "project", "fixed-price" -> Period.FIXED_PROJECT;
            default -> null;
        };
    }

    private static Parsed finish(List<Range> ranges, boolean invalid) {
        if (ranges.isEmpty() || invalid) return new Parsed(Status.INVALID, List.copyOf(ranges));
        boolean incomplete = ranges.stream().anyMatch(r -> r.currency == null || r.period == null || r.basis == null
                || r.contract == null || r.minimum == null || r.maximum == null);
        return new Parsed(incomplete ? Status.PARTIAL : Status.PARSED, List.copyOf(ranges));
    }

    private static Range textRange(String original, Source source, Contract fallback, Workload work) {
        if (original.length() > 320) return null;
        String folded = OfferText.fold(original);
        var contracts = parseContracts(folded);
        if (contracts.size() > 1) return null;
        var contract = contracts.isEmpty() ? fallback : single(contracts);
        var vat = vat(folded);
        if (VAT_INCLUDED.matcher(folded).find() && VAT_EXCLUDED.matcher(folded).find()
                || GROSS.matcher(folded).find() && (NET.matcher(folded).find() || vat != null || INVOICE.matcher(folded).find())) return null;
        var basis = basis(folded, contract, vat);

        var periods = EnumSet.noneOf(Period.class);
        PERIODS.forEach((value, pattern) -> { if (pattern.matcher(folded).find()) periods.add(value); });
        var slash = SLASH.matcher(folded);
        while (slash.find()) {
            periods.add(switch (slash.group(1).toLowerCase(Locale.ROOT)) {
                case "hour", "hours", "h", "godz", "godz.", "godzine" -> Period.HOURLY;
                case "day", "dzien" -> Period.DAILY;
                case "week", "tydzien" -> Period.WEEKLY;
                case "month", "miesiac", "mies", "mies.", "mo" -> Period.MONTHLY;
                case "year", "rok", "yr" -> Period.ANNUAL;
                default -> Period.FIXED_PROJECT;
            });
        }
        if (periods.size() > 1) return null;

        var text = MONEY_LABEL.matcher(original.replace('\u00a0', ' ').replace('\u202f', ' ')).replaceAll(" ");
        var majorCurrencies = Pattern.compile("(?iU)\\b(?:pln|eur|usd|gbp)\\b").matcher(text);
        text = majorCurrencies.replaceAll(match -> match.group().toUpperCase(Locale.ROOT));
        for (var pattern : List.of(VAT_EXCLUDED, VAT_INCLUDED, GROSS, NET, INVOICE, SLASH)) text = pattern.matcher(text).replaceAll(" ");
        for (var pattern : PERIODS.values()) text = pattern.matcher(text).replaceAll(" ");
        for (var pattern : CONTRACTS.values()) text = pattern.matcher(text).replaceAll(" ");
        // Match Polish diacritics after preserving uppercase currency tokens.
        text = java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
        for (var pattern : PERIODS.values()) text = pattern.matcher(text).replaceAll(" ");
        for (var pattern : CONTRACTS.values()) text = pattern.matcher(text).replaceAll(" ");
        text = MONEY_LABEL.matcher(SLASH.matcher(text).replaceAll(" ")).replaceAll(" ");
        var currencies = new java.util.HashSet<String>();
        if (text.indexOf('€') >= 0) currencies.add("EUR");
        if (text.indexOf('£') >= 0) currencies.add("GBP");
        if (text.indexOf('$') >= 0) currencies.add("?");
        var matches = CURRENCY.matcher(text);
        while (matches.find()) currencies.add(matches.group(1));
        currencies.remove("?");
        if (currencies.size() > 1) return null;
        var currency = currencies.stream().findFirst().map(RemunerationParser::currency).orElse(null);
        var bare = CURRENCY.matcher(text).replaceAll(" ").replaceAll("[€£$()]", " ")
                .replaceFirst("^[\\s:,]+", "").replaceFirst("[\\s:,.]+$", "").strip();
        var values = AMOUNTS.matcher(bare);
        if (!values.matches()) return null;
        var left = amount(values.group(2));
        String second = values.group(3);
        var right = amount(second);
        if (left == null || second != null && (right == null || inverted(left, right) || values.group(1) != null
                || values.group(2).strip().toLowerCase(Locale.ROOT).endsWith("k") != second.strip().toLowerCase(Locale.ROOT).endsWith("k"))) return null;
        BigDecimal min = left;
        BigDecimal max = right == null ? left : right;
        if (values.group(1) != null) {
            switch (values.group(1).toLowerCase(Locale.ROOT)) {
                case "from", "od", "min", "minimum" -> max = null;
                default -> min = null;
            }
        }
        return new Range(min, max, currency, single(periods), basis, contract, vat, work, source,
                OfferText.bounded(original, 240));
    }

    private static BigDecimal amount(String value) {
        if (!present(value) || value.length() > 40) return null;
        String numeric = value.strip().replace('\u00a0', ' ').replace('\u202f', ' ').replace('’', '\'');
        boolean thousand = numeric.toLowerCase(Locale.ROOT).endsWith("k");
        if (thousand) numeric = numeric.substring(0, numeric.length() - 1).strip();
        if (numeric.matches("\\d{1,3}(?:[ ']\\d{3})+(?:[.,]\\d{1,4})?"))
            numeric = numeric.replace(" ", "").replace("'", "");
        else if (numeric.matches("[1-9]\\d{0,2}(?:\\.\\d{3})+(?:,\\d{1,4})?"))
            numeric = numeric.replace(".", "");
        else if (numeric.matches("[1-9]\\d{0,2}(?:,\\d{3})+(?:\\.\\d{1,4})?"))
            numeric = numeric.replace(",", "");
        numeric = numeric.replace(',', '.');
        if (!numeric.matches("\\d{1,12}(?:\\.\\d{1,4})?")) return null;
        var amount = new BigDecimal(numeric);
        return thousand ? amount.movePointRight(3) : amount;
    }

    private static boolean inverted(BigDecimal min, BigDecimal max) { return min != null && max != null && min.compareTo(max) > 0; }

    static Set<Contract> contracts(JobOfferRecord offer) {
        var result = EnumSet.noneOf(Contract.class);
        var meta = offer.sourceMetadata();
        if (meta != null && meta.employmentTypes() != null) {
            if (offer.provenance() == JobOfferRecord.Provenance.MANUAL) {
                meta.employmentTypes().forEach(type -> result.add(Contract.valueOf(type)));
            } else if (meta.listing() != null) {
                for (String type : meta.employmentTypes()) {
                    var contract = listingContract(type);
                    if (contract != null) result.add(contract);
                }
            } else {
                meta.employmentTypes().forEach(type -> result.addAll(parseContracts(type)));
            }
        }
        if (result.isEmpty() && offer.opportunityType() == Opportunity.Type.FREELANCE_PROJECT) result.add(Contract.FREELANCE);
        return result;
    }

    private static Set<Contract> parseContracts(String value) {
        var result = EnumSet.noneOf(Contract.class);
        var folded = OfferText.fold(OfferText.bounded(value, 320));
        if (folded.equals("employment")) result.add(Contract.EMPLOYMENT);
        CONTRACTS.forEach((key, pattern) -> { if (pattern.matcher(folded).find()) result.add(key); });
        return result;
    }

    private static Workload workload(JobOfferRecord offer, String description) {
        String declared = offer.sourceMetadata() == null || offer.sourceMetadata().employmentTypes() == null ? ""
                : String.join(" ", offer.sourceMetadata().employmentTypes());
        var meta = offer.sourceMetadata();
        String listed = meta == null || meta.listing() == null ? "" : OfferText.bounded(meta.listing().workload(), 40);
        String text = OfferText.fold(OfferText.bounded(declared, 320) + "\n" + listed + "\n" + description);
        var fraction = FRACTION.matcher(text);
        BigDecimal scale = null;
        if (fraction.find()) {
            String value = fraction.group(1).replace(" ", "").replace(',', '.');
            scale = value.endsWith("%") ? new BigDecimal(value.substring(0, value.length() - 1)).movePointLeft(2)
                    : new BigDecimal(value);
            if (fraction.find()) scale = null;
        } else if (text.contains("pol etatu") || text.contains("half-time")) scale = new BigDecimal("0.5");
        var hours = HOURS.matcher(text);
        BigDecimal hoursPerWeek = null;
        if (hours.find()) {
            var value = new BigDecimal(hours.group(1));
            if (!hours.find() && value.signum() > 0 && value.compareTo(BigDecimal.valueOf(168)) <= 0) hoursPerWeek = value;
        }
        boolean part = PART_TIME.matcher(text).find() || scale != null && scale.compareTo(BigDecimal.ONE) < 0;
        boolean full = FULL_TIME.matcher(text).find();
        var opportunity = offer.opportunity();
        BigDecimal projectHours = opportunity == null || opportunity.project() == null ? null : opportunity.project().estimatedHours();
        return new Workload(part == full ? WorkloadKind.UNKNOWN : part ? WorkloadKind.PART_TIME : WorkloadKind.FULL_TIME,
                scale, hoursPerWeek, projectHours);
    }

    private static Vat vat(String value) {
        if (VAT_INCLUDED.matcher(value).find() || value.strip().equals("included")) return Vat.INCLUDED;
        if (VAT_EXCLUDED.matcher(value).find() || value.strip().equals("excluded")) return Vat.EXCLUDED;
        return null;
    }

    private static Basis basis(String value, Contract contract, Vat vat) {
        if (GROSS.matcher(value).find()) return Basis.GROSS;
        if (INVOICE.matcher(value).find() || vat != null && (contract == Contract.BUSINESS_TO_BUSINESS || contract == Contract.FREELANCE))
            return Basis.INVOICE;
        return NET.matcher(value).find() ? Basis.NET : null;
    }

    static String currency(String value) {
        if (!present(value)) return null;
        try {
            var currency = Currency.getInstance(value.strip().toUpperCase(Locale.ROOT));
            return currency.getDefaultFractionDigits() < 0 ? null : currency.getCurrencyCode();
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static boolean present(String value) { return value != null && !value.isBlank(); }

    private static <T> T single(Set<T> values) { return values.size() == 1 ? values.iterator().next() : null; }

    private static Pattern term(String pattern) { return Pattern.compile("(?iuU)\\b(?:" + pattern + ")\\b"); }
}
