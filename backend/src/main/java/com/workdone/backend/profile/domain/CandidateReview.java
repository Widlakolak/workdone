package com.workdone.backend.profile.domain;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Stream;

import static com.workdone.backend.profile.domain.CandidateFact.*;

public final class CandidateReview {
    public static final int SCHEMA_VERSION = 1;
    public static final int MAX_ENTRIES = 64;
    private static final int MAX_EVIDENCE = 12;

    private CandidateReview() {}

    public enum Origin { DOCUMENT, OWNER }
    public enum Decision { PROPOSED, ACCEPTED, REJECTED }
    public enum ConflictType { EMPLOYMENT_PERIOD, EDUCATION_COMPLETION, SKILL_QUALIFICATION, LANGUAGE_PROFICIENCY }

    public record Evidence(Origin origin, UUID documentRevision) {
        public Evidence {
            if (origin == null || (origin == Origin.DOCUMENT) != (documentRevision != null)) throw invalid();
        }
    }

    public record Entry(CandidateFact fact, List<Evidence> evidence, Decision decision) {
        public Entry {
            if (fact == null || decision == null || evidence == null || evidence.isEmpty() || evidence.size() > MAX_EVIDENCE
                    || evidence.stream().anyMatch(Objects::isNull)) throw invalid();
            evidence = evidence.stream().distinct().sorted(java.util.Comparator.comparing(Evidence::origin)
                    .thenComparing(Evidence::documentRevision, java.util.Comparator.nullsFirst(java.util.Comparator.naturalOrder()))).toList();
        }
    }

    public record Conflict(ConflictType type, int firstEntry, int secondEntry) {}

    public static List<Entry> normalize(List<Entry> entries) {
        return merge(entries, List.of());
    }

    public record ScanMerge(List<Entry> entries, int omittedEntries, int omittedEvidence) {}

    public static List<Entry> merge(List<Entry> reviewed, List<Entry> discovered) {
        var result = mergeScan(reviewed, discovered);
        if (result.omittedEntries() != 0 || result.omittedEvidence() != 0) throw invalid();
        return result.entries();
    }

    public static ScanMerge mergeScan(List<Entry> reviewed, List<Entry> discovered) {
        if (reviewed == null || reviewed.size() > MAX_ENTRIES || reviewed.stream().anyMatch(Objects::isNull)) throw invalid();
        var byIdentity = new LinkedHashMap<List<?>, Entry>();
        for (Entry entry : reviewed) {
            byIdentity.merge(identity(entry.fact()), entry, (a, b) -> {
                if (a.decision() != b.decision()) throw invalid();
                return combine(a, b);
            });
        }
        var omitted = new java.util.HashSet<List<?>>();
        var omittedEvidence = new java.util.HashSet<java.util.Map.Entry<List<?>, Evidence>>();
        // Keep reviewed entries in place. Structured facts get available slots before skill mentions.
        var ordered = discovered.stream().sorted(java.util.Comparator.comparing(entry -> entry.fact() instanceof Skill)).toList();
        for (Entry incoming : ordered) {
            var key = identity(incoming.fact());
            var previous = byIdentity.get(key);
            if (previous == null) {
                if (byIdentity.size() == MAX_ENTRIES) omitted.add(key);
                else byIdentity.put(key, incoming);
                continue;
            }
            var added = incoming.evidence().stream().filter(e -> !previous.evidence().contains(e)).toList();
            if (previous.evidence().size() + added.size() > MAX_EVIDENCE) {
                added.forEach(e -> omittedEvidence.add(java.util.Map.entry(key, e)));
                continue;
            }
            var combined = combine(previous, incoming);
            byIdentity.put(key, previous.decision() == Decision.ACCEPTED && !combined.equals(previous)
                    ? new Entry(combined.fact(), combined.evidence(), Decision.PROPOSED) : combined);
        }
        return new ScanMerge(List.copyOf(byIdentity.values()), omitted.size(), omittedEvidence.size());
    }

    private static Entry combine(Entry previous, Entry addition) {
        CandidateFact fact = previous.fact();
        if (fact instanceof Skill from && addition.fact() instanceof Skill to) {
            var labels = Stream.concat(from.sourceLabels().stream(), to.sourceLabels().stream()).distinct().sorted().limit(8).toList();
            fact = new Skill(from.name(), labels, from.category(), from.context(), from.documentedMonths(), from.documentedProficiency());
        } else if (fact instanceof Employment from && addition.fact() instanceof Employment to) {
            fact = new Employment(from.organization(), from.position(), from.collaboration(), from.start(), from.end(), from.ongoing(),
                    union(from.responsibilities(), to.responsibilities(), 5), union(from.skills(), to.skills(), 10));
        }
        var evidence = Stream.concat(previous.evidence().stream(), addition.evidence().stream()).distinct().toList();
        if (evidence.size() > MAX_EVIDENCE) throw invalid();
        return new Entry(fact, evidence, previous.decision());
    }

    private static List<String> union(List<String> first, List<String> second, int maximum) {
        return Stream.concat(first.stream(), second.stream()).distinct().sorted().limit(maximum).toList();
    }

    private static List<?> identity(CandidateFact fact) {
        return switch (fact) {
            case Skill skill -> List.of("skill", skill.name(), skill.context(), known(skill.documentedMonths()), known(skill.documentedProficiency()));
            case Employment job when job.start() != null && (job.end() != null || Boolean.TRUE.equals(job.ongoing())) ->
                    List.of("employment", normalized(job.organization()), normalized(job.position()), job.collaboration(),
                            job.start(), known(job.end()), known(job.ongoing()));
            case Employment job -> List.of("employment", normalized(job.organization()), normalized(job.position()), job.collaboration(),
                    known(job.start()), known(job.end()), known(job.ongoing()), job.responsibilities(), job.skills());
            case Project project -> List.of("project", normalized(project.name()), known(project.description()),
                    project.responsibilities(), project.technologies(), known(project.repositoryReference()));
            case Education school -> List.of("education", normalized(school.institution()), known(school.field()), known(school.start()),
                    known(school.end()), school.completion(), known(school.degree()));
            case Course course -> List.of("course", normalized(course.name()), known(course.issuer()), known(course.completionDate()), known(course.credential()));
            case Language language -> List.of("language", language.name(), language.proficiency());
        };
    }

    private static Object known(Object value) { return value == null ? "" : value; }

    public static List<Conflict> conflicts(List<Entry> entries) {
        var result = new ArrayList<Conflict>();
        for (int first = 0; first < entries.size(); first++) {
            if (entries.get(first).decision() == Decision.REJECTED) continue;
            for (int second = first + 1; second < entries.size(); second++) {
                if (entries.get(second).decision() == Decision.REJECTED) continue;
                var type = conflict(entries.get(first).fact(), entries.get(second).fact());
                if (type != null) {
                    result.add(new Conflict(type, first, second));
                    if (result.size() == MAX_ENTRIES) return List.copyOf(result);
                }
            }
        }
        return List.copyOf(result);
    }

    private static ConflictType conflict(CandidateFact first, CandidateFact second) {
        if (first instanceof Employment a && second instanceof Employment b
                && normalized(a.organization()).equals(normalized(b.organization()))
                && normalized(a.position()).equals(normalized(b.position()))
                && overlaps(a, b)) return ConflictType.EMPLOYMENT_PERIOD;
        if (first instanceof Skill a && second instanceof Skill b && a.name().equals(b.name()) && a.context() == b.context()
                && (different(a.documentedMonths(), b.documentedMonths()) || different(a.documentedProficiency(), b.documentedProficiency())))
            return ConflictType.SKILL_QUALIFICATION;
        if (first instanceof Education a && second instanceof Education b
                && normalized(a.institution()).equals(normalized(b.institution())) && Objects.equals(a.field(), b.field())
                && Objects.equals(a.start(), b.start()) && a.completion() != b.completion()
                && a.completion() != Completion.UNKNOWN && b.completion() != Completion.UNKNOWN)
            return ConflictType.EDUCATION_COMPLETION;
        if (first instanceof Language a && second instanceof Language b && a.name().equals(b.name()) && a.proficiency() != b.proficiency()
                && a.proficiency() != Proficiency.UNKNOWN && b.proficiency() != Proficiency.UNKNOWN)
            return ConflictType.LANGUAGE_PROFICIENCY;
        return null;
    }

    private static boolean overlaps(Employment a, Employment b) {
        return !(endsBefore(a.end(), b.start()) || endsBefore(b.end(), a.start()));
    }

    private static boolean endsBefore(DateValue end, DateValue start) {
        return end != null && start != null && end.lastDay().isBefore(start.firstDay());
    }

    private static boolean different(Object first, Object second) {
        return first != null && second != null && !first.equals(second);
    }

    public static List<Entry> approved(List<Entry> draft) {
        if (!conflicts(draft).isEmpty() || draft.stream().anyMatch(entry -> entry.decision() == Decision.PROPOSED)) throw invalid();
        var accepted = draft.stream().filter(entry -> entry.decision() == Decision.ACCEPTED).toList();
        if (accepted.isEmpty()) throw invalid();
        return accepted;
    }

    public static String matchingText(List<Entry> entries) {
        var sections = new TreeSet<String>();
        for (Entry entry : approved(entries)) {
            var value = switch (entry.fact()) {
                case Employment job -> line("employment", job.position(), job.collaboration(), job.responsibilities(), job.skills());
                case Skill skill -> line("skill", skill.name(), skill.context(), skill.documentedProficiency());
                case Project project -> line("project", project.name(), project.description(), project.responsibilities(), project.technologies());
                case Education education -> line("education", education.field(), education.completion());
                case Course course -> line("course", course.name());
                case Language language -> line("language", language.name(), language.proficiency());
            };
            sections.add(value);
        }
        return String.join("\n", sections);
    }

    private static String line(Object... values) {
        return Stream.of(values).filter(Objects::nonNull).map(Object::toString).map(CandidateFact::normalized)
                .reduce((a, b) -> a + " " + b).orElseThrow();
    }
}
