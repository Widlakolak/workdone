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
import java.util.Objects;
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
                        Contract contract, Vat vat, Workload workload, Source source, String original,
                        @JsonInclude(JsonInclude.Include.NON_NULL) Boolean estimated) {
        Range(BigDecimal minimum, BigDecimal maximum, String currency, Period period, Basis basis, Contract contract,
              Vat vat, Workload workload, Source source, String original) {
            this(minimum, maximum, currency, period, basis, contract, vat, workload, source, original, null);
        }
    }
    public record Parsed(Status status, List<Range> alternatives) {}

    private static final String LABEL = "salary(?: range)?|compensation|wynagrodzenie|stawka|fixed budget|budżet projektu|"
            + "planowany budżet na całość wdrożenia|project budget|budżet|budget";
    private static final Pattern DESCRIPTION = Pattern.compile("(?imU)^\\h*(?:" + LABEL
            + ")\\h*[:\\t]\\h*(?:\\R\\h*)?[^\\n]{1,320}\\h*$");
    private static final Pattern DESCRIPTION_LABEL = Pattern.compile("(?iuU)^(" + LABEL + ")\\h*(?:[:\\t]\\h*(.*))?$");
    private static final Pattern MONEY_LABEL = Pattern.compile("(?iuU)^\\h*(?:" + LABEL + "|budzet projektu|"
            + "planowany budzet na calosc wdrozenia|budzet)\\h*[:\\t]\\h*");
    private static final Pattern MISSING = Pattern.compile("(?iuU)(?:(?:wynagrodzenie|budżet|salary|budget)\\h+)?"
            + "(?:n/?a|not disclosed|undisclosed|nieujawnion[ey]|nie podano|do uzgodnienia|do negocjacji|"
            + "competitive(?: salary)?|negotiable|depending on experience|doe)[.!]?");
    private static final Pattern ESTIMATED = Pattern.compile("(?iuU)\\b(?:approx(?:imately)?|ok)\\b\\.?"
            + "|\\b(?:around|estimated|okolo|orientacyjnie|szacunkowo)\\b");
    private static final Pattern ESTIMATE_CONTINUED = Pattern.compile("(?iuU)\\b(?:ok|approx)\\.$");
    private static final Pattern PROJECT_LABEL = term("fixed budget|project budget|budzet projektu|budzet na calosc wdrozenia");
    private static final Pattern NEGOTIABLE_AMOUNT = Pattern.compile("(?iuU)(?:\\h*[,(-]\\h*|\\h+)"
            + "(?:do negocjacji|negotiable)\\)?[.!]?$");
    private static final Pattern PLN_SYMBOL = Pattern.compile("(?iuU)(?<!\\p{L})zł(?!\\p{L})");
    private static final Pattern AMOUNT_LINE = Pattern.compile("(?iu)^\\h*(?:\\d|(?:od|do|from|up to)\\h+\\d|[€£$]).*");
    private static final Pattern CURRENCY = Pattern.compile("(?<![\\p{L}\\p{N}])([A-Z]{3})(?![\\p{L}\\p{N}])");
    private static final Pattern VAT_EXCLUDED = Pattern.compile("(?iu)(?:\\+\\s*VAT|\\b(?:excluding|excl\\.?|without|bez)\\s+VAT\\b)");
    private static final Pattern VAT_INCLUDED = Pattern.compile("(?iu)\\b(?:including|incl\\.?|with|z)\\s+VAT\\b");
    private static final Pattern GROSS = Pattern.compile("(?iu)\\b(?:gross|brutto)\\b");
    private static final Pattern NET = Pattern.compile("(?iu)\\b(?:net|netto|take.home)\\b");
    private static final Pattern INVOICE = Pattern.compile("(?iu)\\b(?:invoice|faktura|fakture|fakturze)\\b");
    private static final Map<Contract, Pattern> CONTRACTS = Map.of(
            Contract.EMPLOYMENT, term("uop|umowa o prace|employment contract|permanent(?: employment| contract)?"),
            Contract.BUSINESS_TO_BUSINESS, term("b2b|business.to.business|self.employed"),
            Contract.CIVIL_CONTRACT, term("umowa[- ]zlecenie|umowa o dzielo|civil(?: law)? contract|contract of mandate|uz|uod"),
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

    public static Parsed parse(JobOfferRecord offer) { return parse(offer, OfferText.eligibilityText(offer.rawDescription())); }

    static Parsed parse(JobOfferRecord offer, String description) {
        var reportedContracts = contracts(offer);
        var work = workload(offer, DESCRIPTION.matcher(description).replaceAll(""));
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
            if (budget != null && (budget.minimum() != null || budget.maximum() != null)) {
                var range = new Range(budget.minimum(), budget.maximum(), currency(budget.currency()),
                        structuredPeriod(budget.period()), null, Contract.FREELANCE, null, work,
                        Source.ADVERTISED_PROJECT_BUDGET, null);
                return finish(List.of(range), inverted(range.minimum(), range.maximum()));
            }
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
        var salaryText = OfferText.bounded(offer.salaryRange(), 960);
        var salaryClauses = split(salaryText);
        if (raw != null && (present(raw.get("salaryMin")) || present(raw.get("salaryMax")))
                && salaryClauses.size() <= 1) {
            return structured(raw, offer.salaryRange(), single(reportedContracts), work);
        }
        var clauses = new ArrayList<String>();
        Source source;
        if (present(salaryText) && !missing(salaryText)) {
            if (offer.salaryRange().length() > 960) return new Parsed(Status.INVALID, List.of());
            source = Source.SALARY_TEXT;
            clauses.addAll(salaryClauses);
        } else {
            source = Source.LABELED_DESCRIPTION;
            clauses.addAll(labeledClauses(description));
            if (clauses.isEmpty() && offer.opportunityType().freelance()) {
                // In a project description, accept a standalone amount only when it explicitly has a currency and a rate.
                description.lines().filter(line -> line.length() <= 100 && line.matches("(?iu)^\\d.*(?:/h|za godzinę)[.]?$"))
                        .limit(5).forEach(clauses::add);
            }
        }
        var ranges = new ArrayList<Range>();
        boolean invalid = clauses.size() > 4;
        for (var clause : clauses.stream().limit(4).toList()) {
            if (missing(clause)) continue;
            var range = textRange(clause, source, single(reportedContracts), work);
            if (range == null) invalid = true;
            else ranges.add(range);
        }
        return ranges.isEmpty() && !invalid ? new Parsed(Status.MISSING, List.of()) : finish(ranges, invalid);
    }

    private static List<String> labeledClauses(String description) {
        var clauses = new ArrayList<String>();
        var lines = description.lines().toList();
        for (int i = 0; i < lines.size() && clauses.size() <= 4; i++) {
            var label = DESCRIPTION_LABEL.matcher(lines.get(i));
            if (!label.matches()) continue;
            var body = label.group(2);
            if (!present(body)) {
                if (i + 1 >= lines.size()) continue;
                var next = lines.get(i + 1);
                // A nested heading owns its own amount. An unrelated bullet cannot supply an amount.
                if (!AMOUNT_LINE.matcher(next).matches() && !MISSING.matcher(next).matches()
                        && !ESTIMATED.matcher(OfferText.fold(next)).lookingAt()) continue;
                body = next;
                i++;
            }
            if (ESTIMATE_CONTINUED.matcher(body).find() && i + 1 < lines.size()
                    && AMOUNT_LINE.matcher(lines.get(i + 1)).matches()) {
                // The shared sentence normalizer can split a line just after "ok.".
                body += " " + lines.get(++i);
            }
            clauses.addAll(split(label.group(1) + ": " + body));
            // Other amount lines can follow a label, each with its own explicit contract.
            while (i + 1 < lines.size() && clauses.size() <= 4) {
                var next = lines.get(i + 1);
                if (!AMOUNT_LINE.matcher(next).matches() || parseContracts(next).isEmpty()) break;
                clauses.add(next);
                i++;
            }
        }
        return clauses;
    }

    private static boolean missing(String text) {
        return !present(text) || MISSING.matcher(MONEY_LABEL.matcher(text).replaceFirst("").strip()).matches();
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
        var reportedContract = single(parseContracts(fields.get("salaryContract")));
        var period = structuredPeriod(fields.get("salaryPeriod"));
        var currency = currency(fields.get("salaryCurrency"));
        var text = present(original) ? textRange(original, Source.SALARY_TEXT, null, work) : null;
        boolean disagreement = text != null && (currency != null && text.currency != null && !currency.equals(text.currency)
                || period != null && text.period != null && period != text.period
                || min != null && text.minimum != null && !equal(min, text.minimum)
                || max != null && text.maximum != null && !equal(max, text.maximum));
        if (reportedContract != null && text != null && text.contract != null
                && (disagreement || text.contract != reportedContract)) {
            return new Parsed(Status.INVALID, List.of());
        }
        // A display label that describes a different amount cannot supply its tax basis or VAT.
        var folded = disagreement ? "" : OfferText.fold(OfferText.bounded(original, 240));
        var contract = reportedContract == null ? single(parseContracts(folded)) : reportedContract;
        if (contract == null) contract = fallbackContract;
        var structuredVat = vat(OfferText.fold(OfferText.bounded(fields.get("salaryVat"), 40)));
        var textVat = vat(folded);
        if (structuredVat != null && textVat != null && structuredVat != textVat) return new Parsed(Status.INVALID, List.of());
        var vat = structuredVat == null ? textVat : structuredVat;
        var structuredBasis = basis(OfferText.fold(OfferText.bounded(fields.get("salaryBasis"), 40)), contract, vat);
        var textBasis = basis(folded, contract, textVat);
        if (structuredBasis != null && textBasis != null && structuredBasis != textBasis) return new Parsed(Status.INVALID, List.of());
        if (folded.contains(";") || parseContracts(original).size() > 1
                || VAT_INCLUDED.matcher(folded).find() && VAT_EXCLUDED.matcher(folded).find()
                || GROSS.matcher(folded).find() && (NET.matcher(folded).find() || vat != null))
            return new Parsed(Status.INVALID, List.of());
        return finish(List.of(new Range(min, max, currency, period, structuredBasis == null ? textBasis : structuredBasis,
                contract, vat, text == null || disagreement ? work : text.workload, Source.PROVIDER_FIELDS,
                OfferText.bounded(original, 240), text == null || disagreement ? null : text.estimated)), false);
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
        var distinct = ranges.stream().distinct().toList();
        if (distinct.isEmpty() || invalid || conflicting(distinct)) return new Parsed(Status.INVALID, distinct);
        boolean incomplete = ranges.stream().anyMatch(r -> r.currency == null || r.period == null || r.basis == null
                || r.contract == null || r.minimum == null || r.maximum == null);
        return new Parsed(incomplete ? Status.PARTIAL : Status.PARSED, distinct);
    }

    private static boolean conflicting(List<Range> ranges) {
        return ranges.stream().anyMatch(a -> ranges.stream().anyMatch(b -> a != b && a.contract == b.contract
                && a.basis == b.basis && a.period == b.period && a.vat == b.vat
                && Objects.equals(a.currency, b.currency) && a.workload.equals(b.workload)
                && (!equal(a.minimum, b.minimum) || !equal(a.maximum, b.maximum))));
    }

    private static boolean equal(BigDecimal first, BigDecimal second) {
        return first == null ? second == null : second != null && first.compareTo(second) == 0;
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
        if (PROJECT_LABEL.matcher(folded).find()) periods.add(Period.FIXED_PROJECT);
        if (periods.size() > 1) return null;
        boolean negotiable = periods.contains(Period.FIXED_PROJECT) && NEGOTIABLE_AMOUNT.matcher(folded).find();
        boolean estimated = negotiable || ESTIMATED.matcher(folded).find() || folded.startsWith("planowany budzet");
        var localWork = workload(original, work.estimatedProjectHours());
        if (localWork.kind() != WorkloadKind.UNKNOWN || localWork.fraction() != null || localWork.hoursPerWeek() != null) {
            work = localWork;
        }

        var text = MONEY_LABEL.matcher(PLN_SYMBOL.matcher(original).replaceAll("PLN").replace('\u00a0', ' ').replace('\u202f', ' ')).replaceAll(" ");
        if (negotiable) text = NEGOTIABLE_AMOUNT.matcher(text).replaceFirst("");
        var majorCurrencies = Pattern.compile("(?iU)\\b(?:pln|eur|usd|gbp)\\b").matcher(text);
        text = majorCurrencies.replaceAll(match -> match.group().toUpperCase(Locale.ROOT));
        for (var pattern : List.of(VAT_EXCLUDED, VAT_INCLUDED, GROSS, NET, INVOICE, SLASH)) text = pattern.matcher(text).replaceAll(" ");
        for (var pattern : PERIODS.values()) text = pattern.matcher(text).replaceAll(" ");
        for (var pattern : CONTRACTS.values()) text = pattern.matcher(text).replaceAll(" ");
        // Match Polish diacritics after preserving uppercase currency tokens.
        text = java.text.Normalizer.normalize(text.replace('ł', 'l').replace('Ł', 'L'), java.text.Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "");
        text = ESTIMATED.matcher(text).replaceAll(" ");
        for (var pattern : List.of(FRACTION, HOURS, PART_TIME, FULL_TIME)) text = pattern.matcher(text).replaceAll(" ");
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
        if (!contracts.isEmpty()) bare = bare.replaceFirst("^(?:[-–—,:]+\\h+)", "")
                .replaceFirst("\\h+[-–—]+$", "").strip();
        bare = bare.replaceFirst("/\\h*$", "").strip();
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
                OfferText.bounded(original, 240), estimated ? Boolean.TRUE : null);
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
        var opportunity = offer.opportunity();
        BigDecimal projectHours = opportunity == null || opportunity.project() == null ? null : opportunity.project().estimatedHours();
        return workload(OfferText.bounded(declared, 320) + "\n" + listed + "\n" + description, projectHours);
    }

    private static Workload workload(String original, BigDecimal projectHours) {
        String text = OfferText.fold(original);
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
        boolean full = FULL_TIME.matcher(text).find() || BigDecimal.ONE.equals(scale);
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
        boolean net = NET.matcher(value).find();
        if (INVOICE.matcher(value).find() || (vat != null || net) && contract == Contract.BUSINESS_TO_BUSINESS
                || vat != null && contract == Contract.FREELANCE) return Basis.INVOICE;
        return net ? Basis.NET : null;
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
