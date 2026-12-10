package com.workdone.backend.joboffer.matching;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import com.workdone.backend.joboffer.analysis.MatchingBand;
import com.workdone.backend.joboffer.eligibility.Eligibility;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.workdone.backend.joboffer.matching.OfflineMatchingCorpus.*;
import static com.workdone.backend.joboffer.matching.OfflineMatchingScenario.*;

public final class OfflineMatchingEvaluation {
    static final int K = 5;

    enum Planning { SELECTED, NO_QUERY_HIT, REQUEST_OMITTED, NOT_MEASURED }
    enum Omission { PLANNING, PROFILE_APPLICABILITY, ELIGIBILITY, QUALIFICATION, ROUTING, REPORT_LIMIT }

    record Prediction(String status, Eligibility.Outcome eligibility, Double priority, MatchingBand band,
                      Double coverage, Omission blockedBy, List<String> reasonCodes) {
        boolean computed() { return priority != null; }
    }

    record SampleItem(String id, Language language, Kind kind, Role role, Completeness completeness, Labels labels,
                      List<Query> fixtureQueryHits) {
        static SampleItem from(Entry entry) {
            return new SampleItem(entry.id(), entry.language(), entry.kind(), entry.role(), entry.completeness(),
                    entry.labels(), entry.queryHits());
        }
    }

    record Result(SampleItem entry, Planning planning, Prediction prediction, AssessmentBatch assessment) {
        boolean arrived() { return planning == Planning.SELECTED; }
        boolean inAssessmentPool() { return arrived() || planning == Planning.NOT_MEASURED; }
        boolean reportable() { return inAssessmentPool() && prediction.blockedBy() == null; }

        Omission omission(Map<String, Integer> positions) {
            if (!inAssessmentPool()) return Omission.PLANNING;
            if (prediction.blockedBy() != null) return prediction.blockedBy();
            return positions.containsKey(entry.id()) ? null : Omission.REPORT_LIMIT;
        }
    }

    record StructuredRun(Plan plan, List<Entry> entries, List<Result> results) {}

    record Fraction(long numerator, long denominator, Double value) {
        static Fraction of(long numerator, long denominator) {
            return new Fraction(numerator, denominator, denominator == 0 ? null : (double) numerator / denominator);
        }
    }

    record Coverage(double sumPercent, long denominator, Double meanPercent) {}
    record Metrics(long samples, Fraction planned, Fraction recommendationsComputed, Fraction reportable,
                   Fraction precisionAtK, long unjudgedInTopK, Fraction relevantMissed,
                   Fraction wrongHardExclusions, Fraction noApplicableProfile,
                   Fraction systemReview, Fraction labelReview, Coverage evidenceCoverage,
                   Map<String, Fraction> bands, Map<Omission, Long> missedByStage) {}
    record Row(String id, Language language, Kind kind, Role role, Completeness completeness, Labels labels,
               Planning planning, String engineStatus, Eligibility.Outcome engineEligibility, MatchingBand band,
               boolean recommendationComputed, boolean reportable, Integer reportPosition,
               Omission firstOmission, List<String> reasonCodes) {}
    record Mode(Metrics overall, Map<String, Map<String, Metrics>> byDimension, List<String> topK, List<Row> rows) {}
    record Comparison(String status, List<String> ids, boolean precisionComparable, Metrics structured, Metrics legacy,
                      List<String> structuredTopK, List<String> legacyTopK) {}
    record Sample(Mode structured, Mode legacyEmployment, Comparison commonPlannedEmployment) {}
    record Local(String status, Sample sample) {}
    record Report(String schema, String context, String evaluatedAt, int configurationRevision, int candidateVersion,
                  Map<String, Integer> profileRevisions, String exchangeRates, int k, Sample synthetic, Local local) {}

    public static void main(String[] args) {
        // This standalone JVM never emits production service logs for the opt-in input.
        ((LoggerContext) LoggerFactory.getILoggerFactory()).getLogger(Logger.ROOT_LOGGER_NAME).setLevel(Level.OFF);
        List<Entry> local = null;
        String input = System.getenv("WORKDONE_MATCHING_OBSERVATIONS");
        if (input != null) {
            try {
                local = OfflineMatchingCorpus.local(Path.of(input), Path.of(".."));
            } catch (IOException | RuntimeException e) {
                System.err.println("MATCHING_OBSERVATIONS_REJECTED");
                System.exit(2);
            }
        }
        try {
            var structured = assess(fixture());
            var report = report(structured, local);
            write(Path.of(args[0]), report);
            if (args.length > 1) {
                write(Path.of(args[1]), OfflineOpportunityDiagnostics.report(structured, report));
            }
        } catch (IOException | RuntimeException e) {
            System.err.println("MATCHING_EVALUATION_FAILED");
            System.exit(1);
        }
    }

    private static void write(Path output, Object report) throws IOException {
        Files.createDirectories(output.toAbsolutePath().getParent());
        JSON.writerWithDefaultPrettyPrinter().writeValue(output.toFile(), report);
    }

    static Report report(List<Entry> fixture, List<Entry> local) {
        return report(assess(fixture), local);
    }

    static Report report(StructuredRun structured, List<Entry> local) {
        var revisions = STRUCTURED.profiles().stream().collect(Collectors.toMap(
                profile -> profile.revision().key().name(), profile -> profile.revision().revision()));
        var observations = local == null ? new Local("NO_REAL_OFFER_MEASUREMENT", null)
                : local.isEmpty() ? new Local("EMPTY_APPROVED_INPUT", null) : new Local("MEASURED", evaluate(local));
        return new Report(SCHEMA, VERSION, AT.toString(), STRUCTURED.configurationRevision(), STRUCTURED.candidate().version(),
                revisions, "NONE", K, evaluate(structured), observations);
    }

    static StructuredRun assess(List<Entry> entries) {
        var engine = new AssessmentEngine();
        var plan = structuredPlan();
        var sorted = entries.stream().sorted(Comparator.comparing(Entry::id)).toList();
        var results = sorted.stream().map(entry -> {
            var batch = engine.evaluate(entry.offer(), STRUCTURED);
            return new Result(SampleItem.from(entry), planning(entry, plan), structured(batch), batch);
        }).toList();
        return new StructuredRun(plan, sorted, results);
    }

    static Sample evaluate(List<Entry> entries) {
        return evaluate(assess(entries));
    }

    private static Sample evaluate(StructuredRun run) {
        var structured = run.results();
        var legacy = new Legacy();
        var legacyPlan = legacy.plan();
        var employment = run.entries().stream().filter(entry -> entry.kind() == Kind.EMPLOYMENT)
                .map(entry -> new Result(SampleItem.from(entry), planning(entry, legacyPlan), legacy(legacy.grade(entry.offer())), null)).toList();
        var common = employment.stream().filter(Result::arrived).map(result -> result.entry().id()).collect(Collectors.toSet());
        var sharedStructured = structured.stream().filter(Result::arrived).filter(r -> common.contains(r.entry().id())).toList();
        var sharedIds = sharedStructured.stream().map(r -> r.entry().id()).toList();
        var sharedLegacy = employment.stream().filter(r -> sharedIds.contains(r.entry().id())).toList();
        return new Sample(mode(structured, true), mode(employment, false), comparison(sharedStructured, sharedLegacy, sharedIds));
    }

    private static Planning planning(Entry entry, Plan plan) {
        if (plan.selected().stream().anyMatch(entry::matches)) return Planning.SELECTED;
        return plan.criteria().stream().anyMatch(entry::matches) ? Planning.REQUEST_OMITTED : Planning.NO_QUERY_HIT;
    }

    static Prediction structured(AssessmentBatch batch) {
        var primary = batch.primary();
        if (primary == null) return new Prediction(batch.status().name(), null, null, null, null,
                Omission.PROFILE_APPLICABILITY, List.of());
        var qualification = primary.qualification();
        var reasons = Stream.of(primary.findings().stream().map(f -> f.reason().name()),
                        primary.restrictions().reasons().stream(),
                        qualification == null ? Stream.<String>empty() : qualification.findings().stream().map(Qualification.Finding::reason))
                .flatMap(Function.identity()).distinct().sorted().toList();
        Omission blockedBy = null;
        if (batch.status() == AssessmentBatch.Status.EXCLUDED) {
            blockedBy = qualification == null ? Omission.ELIGIBILITY : Omission.QUALIFICATION;
        } else if (!primary.restrictions().instant() && !primary.restrictions().digest()) {
            blockedBy = qualification.mandatoryUncertainty() ? Omission.QUALIFICATION : Omission.ROUTING;
        }
        return new Prediction(batch.status().name(), primary.eligibility(), primary.priorityScore(), primary.band(),
                qualification == null ? null : qualification.coverage(), blockedBy, reasons);
    }

    private static Prediction legacy(Legacy.Graded result) {
        if (result == null) return new Prediction("MUST_HAVE_FILTERED", null, null, null, null,
                Omission.QUALIFICATION, List.of("MUST_HAVE_FILTERED"));
        boolean reportable = result.band() == MatchingBand.INSTANT || result.band() == MatchingBand.DIGEST;
        return new Prediction("SCORED", null, result.priority(), result.band(), null,
                reportable ? null : Omission.ROUTING, List.of());
    }

    private static List<String> topK(List<Result> results) {
        return ranked(results).stream().limit(K).map(result -> result.entry().id()).toList();
    }

    static List<Result> ranked(List<Result> results) {
        return results.stream().filter(Result::reportable)
                .sorted(Comparator.<Result, Double>comparing(result -> result.prediction().priority()).reversed()
                        .thenComparing(result -> result.entry().id())).toList();
    }

    static Map<String, Integer> positions(List<String> top) {
        var result = new HashMap<String, Integer>();
        for (int i = 0; i < top.size(); i++) result.put(top.get(i), i + 1);
        return result;
    }

    private static Comparison comparison(List<Result> structured, List<Result> legacy, List<String> ids) {
        if (ids.isEmpty()) return new Comparison("NOT_COMPARABLE", ids, false, null, null, List.of(), List.of());
        var structuredTop = topK(structured);
        var legacyTop = topK(legacy);
        var structuredMetrics = metrics(structured, positions(structuredTop), true);
        var legacyMetrics = metrics(legacy, positions(legacyTop), false);
        boolean precisionComparable = structuredMetrics.precisionAtK().denominator() > 0
                && legacyMetrics.precisionAtK().denominator() > 0;
        return new Comparison("COMPARABLE", ids, precisionComparable, structuredMetrics, legacyMetrics, structuredTop, legacyTop);
    }

    private static Mode mode(List<Result> results, boolean structured) {
        var top = topK(results);
        var positions = positions(top);
        var dimensions = Map.of(
                "language", slice(results, positions, structured, Language.values(), SampleItem::language),
                "kind", slice(results, positions, structured, Kind.values(), SampleItem::kind),
                "role", slice(results, positions, structured, Role.values(), SampleItem::role),
                "completeness", slice(results, positions, structured, Completeness.values(), SampleItem::completeness));
        return new Mode(metrics(results, positions, structured), dimensions, top, results.stream().map(result -> {
            var entry = result.entry();
            var prediction = result.prediction();
            return new Row(entry.id(), entry.language(), entry.kind(), entry.role(), entry.completeness(), entry.labels(),
                    result.planning(), prediction.status(), prediction.eligibility(), prediction.band(), prediction.computed(),
                    result.reportable(), positions.get(entry.id()), result.omission(positions), prediction.reasonCodes());
        }).toList());
    }

    private static <T extends Enum<T>> Map<String, Metrics> slice(List<Result> results, Map<String, Integer> positions,
                                                                 boolean structured, T[] values, Function<SampleItem, T> dimension) {
        return Arrays.stream(values).collect(Collectors.toMap(Enum::name, value -> metrics(
                results.stream().filter(result -> dimension.apply(result.entry()) == value).toList(), positions, structured)));
    }

    private static Metrics metrics(List<Result> results, Map<String, Integer> positions, boolean structured) {
        var arrived = results.stream().filter(Result::arrived).toList();
        var top = arrived.stream().filter(result -> positions.containsKey(result.entry().id())).toList();
        var relevant = results.stream().filter(r -> r.entry().labels().relevant()).toList();
        var missed = new EnumMap<Omission, Long>(Omission.class);
        for (var stage : Omission.values()) missed.put(stage, count(relevant, r -> r.omission(positions) == stage));
        var judgedInTop = count(top, r -> r.entry().labels().judged());
        var noHardExclusionExpected = arrived.stream()
                .filter(r -> r.entry().labels().eligibility() != EligibilityLabel.INELIGIBLE).toList();
        var coverage = arrived.stream().map(r -> r.prediction().coverage()).filter(Objects::nonNull).toList();
        double covered = coverage.stream().mapToDouble(Double::doubleValue).sum();
        var bands = Arrays.stream(MatchingBand.values()).collect(Collectors.toMap(Enum::name,
                band -> Fraction.of(count(arrived, r -> r.prediction().band() == band), arrived.size())));
        bands.put("UNSCORED", Fraction.of(count(arrived, r -> r.prediction().band() == null), arrived.size()));
        return new Metrics(results.size(), Fraction.of(arrived.size(), results.size()),
                Fraction.of(count(results, r -> r.prediction().computed()), results.size()),
                Fraction.of(count(arrived, Result::reportable), arrived.size()),
                Fraction.of(count(top, r -> r.entry().labels().relevant()), judgedInTop), top.size() - judgedInTop,
                Fraction.of(count(relevant, r -> r.omission(positions) != null), relevant.size()),
                structured ? Fraction.of(count(noHardExclusionExpected,
                        r -> r.prediction().eligibility() == Eligibility.Outcome.EXCLUDED), noHardExclusionExpected.size()) : null,
                structured ? Fraction.of(count(arrived, r -> r.prediction().status().equals("NO_APPLICABLE_PROFILE")), arrived.size()) : null,
                structured ? Fraction.of(count(arrived, r -> r.prediction().eligibility() == Eligibility.Outcome.REVIEW_REQUIRED), arrived.size()) : null,
                Fraction.of(count(results, r -> r.entry().labels().needsReview()), results.size()),
                structured ? new Coverage(covered, coverage.size(), coverage.isEmpty() ? null : covered / coverage.size()) : null,
                bands, missed);
    }

    static long count(List<Result> results, Predicate<Result> predicate) {
        return results.stream().filter(predicate).count();
    }

    private OfflineMatchingEvaluation() {}
}
