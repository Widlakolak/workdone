package com.workdone.backend.joboffer.matching.semantic;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.joboffer.matching.OfferRequirements;
import com.workdone.backend.profile.domain.CandidateFact;
import com.workdone.backend.profile.domain.CandidateReview;
import com.workdone.backend.profile.storage.CandidateStore;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

record SemanticText(String input, String hash, boolean clipped) {
    private static final Pattern PRIVATE = Pattern.compile(
            "(?iu)(?:https?|ftp)://|mailto:|www\\.|@|\\b(?:pesel|ssn|api[ _-]?key|token|password|hasło|credential|secret|sekret|"
                    + "kontakt|contact|aplikuj|jak aplikować|wyślij cv|apply now|how to apply|curriculum vitae)\\b"
                    + "|(?<![\\p{L}\\d])(?:\\+?\\d[ .()-]*){9,}(?![\\p{L}\\d])");
    private static final Pattern WHITESPACE = Pattern.compile("(?U)\\s+");
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cc}\\p{Cs}]");

    static List<SemanticText> candidate(CandidateStore.Version version) {
        var roles = new TreeSet<String>();
        var skills = new TreeSet<String>();
        var projects = new TreeSet<String>();
        for (var entry : version.entries()) {
            if (entry.decision() != CandidateReview.Decision.ACCEPTED) continue;
            switch (entry.fact()) {
                case CandidateFact.Employment job -> {
                    var role = parts(Stream.of(job.position(), label(job.collaboration())), job.responsibilities().stream());
                    roles.add(role);
                    skills.addAll(job.skills());
                }
                case CandidateFact.Skill skill -> skills.add(parts(Stream.of(skill.name(), label(skill.context()))));
                case CandidateFact.Project project -> projects.add(parts(Stream.of(project.description()),
                        project.responsibilities().stream(), project.technologies().stream()));
                case CandidateFact.Education education -> projects.add(parts(Stream.of(education.field(), label(education.completion()))));
                default -> { }
            }
        }
        // Wersja zatwierdzonych faktów jest częścią klucza tekstu kandydata.
        String scope = "candidate-v1/" + version.version();
        return Stream.of(roles, skills, projects).map(section -> bounded(section.stream(), scope, 900))
                .filter(Objects::nonNull).toList();
    }

    static SemanticText offer(JobOfferRecord offer, OfferRequirements requirements) {
        var text = new ArrayList<String>();
        text.add(offer.title());
        text.addAll(OfferRequirements.semanticPhrases(offer));
        requirements.skills().forEach(skill -> skill.alternatives().stream()
                .map(value -> value.toLowerCase(Locale.ROOT).replace('_', ' ')).forEach(text::add));
        if (offer.techStack() != null) text.addAll(offer.techStack());
        return bounded(text.stream(), "offer-v1", 1500);
    }

    @SafeVarargs
    private static String parts(Stream<String>... fragments) {
        return Stream.of(fragments).flatMap(stream -> stream).map(SemanticText::clean)
                .filter(Objects::nonNull).collect(Collectors.joining(", "));
    }

    private static SemanticText bounded(Stream<String> fragments, String scope, int limit) {
        String joined = fragments.map(SemanticText::clean).filter(Objects::nonNull).distinct()
                .collect(Collectors.joining(". "));
        if (joined.isEmpty()) return null;
        boolean clipped = joined.codePointCount(0, joined.length()) > limit;
        String input = clipped ? joined.substring(0, joined.offsetByCodePoints(0, limit)).stripTrailing() : joined;
        return new SemanticText(input, EmbeddingIdentity.sha256(scope + "\n" + input), clipped);
    }

    private static String label(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT).replace('_', ' ');
    }

    private static String clean(String fragment) {
        if (fragment == null) return null;
        String value = Normalizer.normalize(fragment, Normalizer.Form.NFC);
        value = CONTROL.matcher(WHITESPACE.matcher(value).replaceAll(" ")).replaceAll("").strip();
        if (value.codePoints().noneMatch(Character::isLetterOrDigit) || PRIVATE.matcher(value).find()) return null;
        return value;
    }
}
