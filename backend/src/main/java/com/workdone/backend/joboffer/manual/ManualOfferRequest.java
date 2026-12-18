package com.workdone.backend.joboffer.manual;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.model.Opportunity;
import com.workdone.backend.common.model.SourceMetadata;
import com.workdone.backend.configuration.Preferences.Basis;
import com.workdone.backend.configuration.Preferences.Contract;
import com.workdone.backend.configuration.Preferences.Period;
import com.workdone.backend.configuration.Preferences.Seniority;
import com.workdone.backend.configuration.Preferences.Vat;
import com.workdone.backend.configuration.Preferences.WorkMode;
import com.workdone.backend.joboffer.analysis.TechStackExtractor;
import com.workdone.backend.joboffer.storage.OfferIdentity;
import org.springframework.web.util.HtmlUtils;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

import static com.workdone.backend.joboffer.manual.ManualOfferException.invalid;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ManualOfferRequest(
        String sourceUrl, String sourcePlatform, String title, String company, String description,
        String employerLocation, String candidateLocation, WorkMode workMode, List<Contract> employmentTypes,
        Seniority seniority, String salaryText, Salary salary, String publishedDate, List<String> technologies,
        Opportunity.Type opportunityType, Project project
) {
    private static final Pattern HTML_CODE = Pattern.compile("(?is)<(script|style)\\b[^<>]*>.*?(?:</\\1\\s*>|\\z)");
    private static final Pattern HTML_BREAK = Pattern.compile("(?i)<(?:br\\s*/?|/?(?:p|li|div|tr|h[1-6]))(?:\\s[^<>]*)?>");
    private static final Pattern HTML_TAG = Pattern.compile("</?[a-zA-Z][^<>]*+>");

    public ManualOfferRequest(String sourceUrl, String sourcePlatform, String title, String company, String description,
                              String employerLocation, String candidateLocation, WorkMode workMode, List<Contract> employmentTypes,
                              Seniority seniority, String salaryText, Salary salary, String publishedDate, List<String> technologies) {
        this(sourceUrl, sourcePlatform, title, company, description, employerLocation, candidateLocation, workMode,
                employmentTypes, seniority, salaryText, salary, publishedDate, technologies, null, null);
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Project(String scope, BigDecimal estimatedHours, Integer estimatedDurationDays,
                          String deliveryDeadline, String applicationDeadline) {
        private Project normalize() {
            if (estimatedHours != null && (estimatedHours.signum() <= 0 || estimatedHours.scale() < -6
                    || estimatedHours.scale() > 2 || estimatedHours.compareTo(BigDecimal.valueOf(10_000)) > 0))
                throw invalid("PROJECT_HOURS");
            if (estimatedDurationDays != null && (estimatedDurationDays < 1 || estimatedDurationDays > 3650))
                throw invalid("PROJECT_DURATION");
            if (scope != null && scope.length() > 4000) throw invalid("PROJECT_SCOPE");
            return new Project(normalizeDescription(scope), estimatedHours == null ? null : estimatedHours.stripTrailingZeros(),
                    estimatedDurationDays, date(deliveryDeadline, "DELIVERY_DEADLINE"),
                    date(applicationDeadline, "APPLICATION_DEADLINE"));
        }

        private boolean empty() {
            return scope == null && estimatedHours == null && estimatedDurationDays == null
                    && deliveryDeadline == null && applicationDeadline == null;
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Salary(BigDecimal minimum, BigDecimal maximum, String currency, Period period,
                         Basis basis, Contract contract, Vat vat) {
        private Salary normalize() {
            if (minimum == null && maximum == null) throw invalid("SALARY_RANGE");
            BigDecimal min = amount(minimum);
            BigDecimal max = amount(maximum);
            if (min != null && max != null && min.compareTo(max) > 0) throw invalid("SALARY_RANGE");
            String code = singleLine(currency, 3, "SALARY_CURRENCY");
            if (code != null) {
                code = code.toUpperCase(Locale.ROOT);
                try {
                    if (code.equals("XXX") || code.equals("XTS")) throw invalid("SALARY_CURRENCY");
                    Currency.getInstance(code);
                } catch (IllegalArgumentException ex) {
                    throw invalid("SALARY_CURRENCY");
                }
            }
            if (basis == Basis.GROSS && vat != null) throw invalid("SALARY_BASIS");
            return new Salary(min, max, code, period, basis, contract, vat);
        }

        private Map<String, String> fields() {
            var fields = new LinkedHashMap<String, String>();
            if (minimum != null) fields.put("salaryMin", minimum.toPlainString());
            if (maximum != null) fields.put("salaryMax", maximum.toPlainString());
            if (currency != null) fields.put("salaryCurrency", currency);
            if (period != null) fields.put("salaryPeriod", period.name());
            if (basis != null) fields.put("salaryBasis", basis.name());
            if (contract != null) fields.put("salaryContract", contract.name());
            if (vat != null) fields.put("salaryVat", vat.name());
            return fields;
        }

        private static BigDecimal amount(BigDecimal value) {
            if (value == null) return null;
            if (value.signum() <= 0 || value.scale() < -9 || value.scale() > 2
                    || value.compareTo(BigDecimal.valueOf(100_000_000)) > 0) throw invalid("SALARY_RANGE");
            return value.stripTrailingZeros();
        }
    }

    public ManualOfferRequest normalize() {
        String url = sourceUrl == null ? null : sourceUrl.strip();
        if (url != null && (sourceUrl.length() > 2000 || sourceUrl.codePoints().anyMatch(c -> Character.isISOControl(c) || invalidCharacter(c))
                || OfferIdentity.manualCanonicalUrl(url) == null)) throw invalid("SOURCE_URL");
        if (employmentTypes != null && (employmentTypes.size() > 4 || employmentTypes.stream().anyMatch(Objects::isNull))) {
            throw invalid("EMPLOYMENT_TYPES");
        }
        var contracts = employmentTypes == null || employmentTypes.isEmpty() ? null
                : employmentTypes.stream().distinct().sorted().toList();
        var normalizedSalary = salary == null ? null : salary.normalize();
        if (normalizedSalary != null && normalizedSalary.contract() != null
                && contracts != null && !contracts.contains(normalizedSalary.contract())) throw invalid("SALARY_CONTRACT");
        var normalizedProject = project == null ? null : project.normalize();
        if (normalizedProject != null && normalizedProject.empty()) normalizedProject = null;
        if (normalizedProject != null && opportunityType == Opportunity.Type.EMPLOYMENT) throw invalid("PROJECT_TYPE");
        return new ManualOfferRequest(url, singleLine(sourcePlatform, 100, "SOURCE_PLATFORM"),
                singleLine(title, 240, "TITLE"), singleLine(company, 160, "COMPANY"),
                normalizeDescription(description), singleLine(employerLocation, 160, "EMPLOYER_LOCATION"),
                singleLine(candidateLocation, 160, "CANDIDATE_LOCATION"), workMode == WorkMode.UNKNOWN ? null : workMode,
                contracts, seniority == Seniority.UNKNOWN ? null : seniority, singleLine(salaryText, 960, "SALARY_TEXT"),
                normalizedSalary, date(publishedDate, "PUBLISHED_DATE"), normalizeTechnologies(technologies),
                opportunityType == Opportunity.Type.UNKNOWN ? null : opportunityType, normalizedProject);
    }

    public boolean empty() {
        return sourceUrl == null && sourcePlatform == null && title == null && company == null
                && description == null && employerLocation == null && candidateLocation == null
                && workMode == null && employmentTypes == null && seniority == null
                && salaryText == null && salary == null && publishedDate == null && technologies == null
                && opportunityType == null && project == null;
    }

    public static ManualOfferRequest fromText(String url, String description) {
        return new ManualOfferRequest(url, null, null, null, description, null, null, null,
                null, null, null, null, null, null);
    }

    public ManualOfferRequest withDescription(String text) {
        return new ManualOfferRequest(sourceUrl, sourcePlatform, title, company, text, employerLocation,
                candidateLocation, workMode, employmentTypes, seniority, salaryText, salary, publishedDate, technologies,
                opportunityType, project);
    }

    public ManualOfferRequest withSourceUrl(String url) {
        return new ManualOfferRequest(url, sourcePlatform, title, company, description, employerLocation,
                candidateLocation, workMode, employmentTypes, seniority, salaryText, salary, publishedDate, technologies,
                opportunityType, project);
    }

    public List<String> missing() {
        String content = offerDescription();
        if (sourceUrl == null) return hasDescriptionContent(content, 48) ? List.of() : List.of("DESCRIPTION");
        boolean structured = title != null && (employerLocation != null || candidateLocation != null
                || workMode != null || employmentTypes != null || seniority != null || salaryText != null
                || salary != null || technologies != null || project != null);
        return hasDescriptionContent(content, 24) || structured ? List.of() : List.of("DESCRIPTION_OR_STRUCTURED_DETAILS");
    }

    public boolean hasFullDescription() {
        return hasDescriptionContent(description, 48);
    }

    private static boolean hasDescriptionContent(String text, int minimum) {
        return text != null && text.codePoints().filter(Character::isLetterOrDigit).limit(minimum).count() == minimum;
    }

    public JobOfferRecord toOffer(TechStackExtractor extractor) {
        List<String> inferred = technologies == null ? extractor.extract(title, offerDescription()) : List.of();
        Boolean technologyInferred = technologies != null ? Boolean.FALSE : inferred.isEmpty() ? null : Boolean.TRUE;
        var stack = technologies != null ? technologies : inferred.isEmpty() ? null : inferred;
        List<String> contracts = employmentTypes == null ? null : employmentTypes.stream().map(Enum::name).toList();
        var metadata = new SourceMetadata(candidateLocation, employerLocation, name(workMode), contracts, name(seniority),
                null, null, technologyInferred, null, opportunity());
        return JobOfferRecord.builder().sourceUrl(sourceUrl).sourcePlatform(sourcePlatform).title(title)
                .companyName(company).rawDescription(offerDescription()).location(employerLocation)
                .salaryRange(salaryText).rawSalary(salary == null ? null : salary.fields())
                .sourceDate(publishedDate).sourceMetadata(metadata).techStack(stack)
                .provenance(JobOfferRecord.Provenance.MANUAL).build();
    }

    private Opportunity opportunity() {
        if (opportunityType == null && project == null) return null;
        var details = project == null ? null : new Opportunity.Project(project.scope(), project.estimatedHours(),
                project.estimatedDurationDays(), project.deliveryDeadline(), project.applicationDeadline(),
                null, null, null, null, null, null, null, null);
        return new Opportunity(opportunityType, Opportunity.Origin.OWNER_DECLARED, details);
    }

    private String offerDescription() {
        return description != null ? description : project == null ? null : project.scope();
    }

    private static String name(Enum<?> value) {
        return value == null ? null : value.name();
    }

    private static String date(String value, String field) {
        if (value == null) return null;
        try {
            if (value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) {
                var parsed = LocalDate.parse(value);
                if (parsed.getYear() >= 1900 && parsed.getYear() <= 2100) return parsed.toString();
            }
        } catch (DateTimeParseException ignored) {
            throw invalid(field);
        }
        throw invalid(field);
    }

    private static List<String> normalizeTechnologies(List<String> values) {
        if (values == null || values.isEmpty()) return null;
        if (values.size() > 32) throw invalid("TECHNOLOGIES");
        return values.stream().map(value -> {
            String result = singleLine(value, 64, "TECHNOLOGIES");
            if (result == null) throw invalid("TECHNOLOGIES");
            return result;
        }).distinct().sorted().toList();
    }

    private static String singleLine(String value, int limit, String field) {
        if (value == null) return null;
        if (value.length() > limit || value.codePoints().anyMatch(ManualOfferRequest::invalidCharacter)) throw invalid(field);
        return nonempty(unicode(value).replaceAll("[\\p{Cc}\\p{Z}]+", " ").strip());
    }

    private static String normalizeDescription(String value) {
        if (value == null) return null;
        if (value.length() > 24_000 || value.codePoints().anyMatch(ManualOfferRequest::invalidCharacter)) throw invalid("DESCRIPTION");
        String text = HTML_CODE.matcher(value).replaceAll("");
        text = HTML_BREAK.matcher(text).replaceAll("\n");
        text = HtmlUtils.htmlUnescape(HTML_TAG.matcher(text).replaceAll(" "));
        if (text.codePoints().anyMatch(ManualOfferRequest::invalidCharacter)) throw invalid("DESCRIPTION");
        return nonempty(unicode(text).replace("\r\n", "\n").replace('\r', '\n')
                .replaceAll("[\\p{Zl}\\p{Zp}\\u0085]", "\n").replaceAll("[\\p{Cc}&&[^\\n\\t]]", " ")
                .replaceAll("(?m)^\\h*[•●▪◦‣]\\h*", "- ")
                .replaceAll("\\h+", " ").replaceAll("(?m)^ +| +$", "")
                .replaceAll("\\n{3,}", "\n\n").strip());
    }

    private static boolean invalidCharacter(int codePoint) {
        return codePoint == 0 || codePoint >= Character.MIN_SURROGATE && codePoint <= Character.MAX_SURROGATE;
    }

    private static String unicode(String value) {
        return Normalizer.normalize(value.replace('\u00a0', ' ').replace('\u202f', ' '), Normalizer.Form.NFC);
    }

    private static String nonempty(String value) {
        return value.isEmpty() ? null : value;
    }
}
