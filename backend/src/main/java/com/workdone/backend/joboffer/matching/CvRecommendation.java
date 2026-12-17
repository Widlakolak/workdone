package com.workdone.backend.joboffer.matching;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.joboffer.eligibility.OfferText;
import com.workdone.backend.joboffer.eligibility.RequirementEvidence.Strength;
import com.workdone.backend.profile.domain.CandidateDocuments.ApplicationDocument;
import com.workdone.backend.profile.domain.CandidateDocuments.DocumentType;
import com.workdone.backend.profile.domain.CandidateDocuments.TextLanguage;
import com.workdone.backend.profile.domain.CandidateFact;
import com.workdone.backend.profile.domain.CandidateReview;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

import static com.workdone.backend.joboffer.eligibility.RequirementEvidence.Strength.*;
import static com.workdone.backend.joboffer.matching.MatchingVocabulary.*;
import static com.workdone.backend.profile.domain.CandidateReview.Decision.ACCEPTED;
import static com.workdone.backend.profile.domain.CandidateReview.Origin.DOCUMENT;

public final class CvRecommendation {
    private CvRecommendation() {}

    public enum Status { RECOMMENDED, UPDATE_CV }
    public record Document(UUID documentId, UUID revisionId, String name, TextLanguage language) {}
    public record Finding(String requirement, Strength importance, String reason) {}
    public record Attachment(Document document, List<String> relevantSkills) {}
    public record Result(Status status, TextLanguage offerLanguage, Document cv, String explanation,
                         List<Finding> matches, List<Finding> gaps, List<Attachment> attachments,
                         List<Document> classificationReview) {}

    private record Check(Finding detail, boolean matched, boolean demonstrated, boolean titleSkill) {}
    private record Fit(ApplicationDocument document, boolean languageMatch, int focus, int experience, boolean missingTitleStack,
                       boolean requiredTechnicalEvidence,
                       List<Check> checks) {
        long matches(Strength strength) {
            return checks.stream().filter(check -> check.matched() && check.detail().importance() == strength).count();
        }

        long demonstrated() {
            return checks.stream().filter(Check::demonstrated).count();
        }
    }

    private static final Comparator<Fit> FIT = Comparator.comparing(Fit::languageMatch)
            .thenComparingLong(fit -> fit.matches(REQUIRED))
            .thenComparingInt(Fit::focus).thenComparingInt(Fit::experience)
            .thenComparingLong(Fit::demonstrated).thenComparingLong(fit -> fit.matches(PREFERRED))
            .thenComparingLong(fit -> fit.matches(UNSPECIFIED)).reversed()
            .thenComparing(fit -> fit.document().relativeRef()).thenComparing(fit -> fit.document().revision().id());

    static Result recommend(JobOfferRecord offer, List<ApplicationDocument> documents,
                            List<CandidateReview.Entry> approved, LocalDate evaluatedOn) {
        var requirements = OfferRequirements.extract(offer);
        var description = OfferText.requirements(offer.rawDescription());
        var language = TextLanguage.detect(offer.title() + "\n" + description.lines().stream()
                .filter(line -> !line.omitted()).map(OfferText.Line::text).collect(Collectors.joining("\n")));
        var review = documents.stream().filter(ApplicationDocument::needsClassification).map(CvRecommendation::reference)
                .sorted(Comparator.comparing(Document::name)).toList();
        var titleStack = RoleRecognition.alternativeBackendTechnologies(offer.title());
        var titleSkills = MatchingVocabulary.skills(offer.title());
        var fits = documents.stream().filter(ApplicationDocument::isCv)
                .map(document -> fit(document, requirements, language, titleSkills, titleStack, evaluatedOn)).sorted(FIT).toList();
        var chosen = fits.stream().filter(fit -> suitable(fit, language)).findFirst().orElse(null);
        if (chosen == null) {
            var nearest = fits.stream().filter(fit -> fit.focus() > 0 || fit.experience() > 0).findFirst();
            var explanation = nearest.isEmpty() ? "Zaktualizuj CV, aby pokazywało profil zawodowy pasujący do stanowiska."
                    : language != TextLanguage.UNKNOWN && !nearest.orElseThrow().languageMatch()
                    ? "Przygotuj CV w języku oferty." : "Uzupełnij CV o dowody spełnienia wymagań oferty.";
            return new Result(Status.UPDATE_CV, language, null, explanation, List.of(),
                    nearest.map(CvRecommendation::gaps).orElse(List.of()), List.of(), review);
        }
        String explanation = chosen.focus() == 2 ? "Profil CV bezpośrednio odpowiada stanowisku."
                : chosen.experience() > 0 ? "CV przedstawia doświadczenie związane ze stanowiskiem."
                : "CV przedstawia profil pokrewny do stanowiska i pasujące kompetencje.";
        if (chosen.languageMatch()) explanation += " Język CV jest zgodny z językiem oferty.";
        if (language == TextLanguage.UNKNOWN) explanation += " Sprawdź wymagany język aplikacji.";
        if (chosen.checks().stream().allMatch(Check::titleSkill) || !requirements.ambiguous().isEmpty() || !description.limits().isEmpty())
            explanation += " Opis oferty pozwala zweryfikować tylko część wymagań.";
        var matched = chosen.checks().stream().filter(Check::matched).map(Check::detail).toList();
        return new Result(Status.RECOMMENDED, language, reference(chosen.document()), explanation, matched, gaps(chosen),
                attachments(documents, approved, requirements, chosen), review);
    }

    private static boolean suitable(Fit fit, TextLanguage language) {
        if (fit.missingTitleStack() || !fit.requiredTechnicalEvidence()) return false;
        if (language != TextLanguage.UNKNOWN && !fit.languageMatch()) return false;
        if (fit.focus() < 2 && fit.experience() < 2 && fit.demonstrated() == 0
                && fit.matches(REQUIRED) + fit.matches(PREFERRED) == 0) return false;
        if (fit.focus() == 0 && fit.experience() == 0) return false;
        return fit.checks().stream().noneMatch(check -> check.detail().importance() == REQUIRED) || fit.matches(REQUIRED) > 0;
    }

    private static Fit fit(ApplicationDocument document, OfferRequirements requirements, TextLanguage language,
                           List<String> titleSkills, List<String> titleStack, LocalDate evaluatedOn) {
        // The extraction is evidence of what this document states. The approved profile can merge
        // facts from several sources, so its entries cannot establish the contents of a CV.
        var evidence = new ApprovedEvidence(document.proposals().stream().map(fact -> new CandidateReview.Entry(fact,
                List.of(new CandidateReview.Evidence(DOCUMENT, document.revision().id())), ACCEPTED)).toList());
        int focus = relation(requirements.roles(), document.metadata().focus());
        int experience = relation(requirements.roles(), evidence.roles().stream()
                .filter(role -> role.source() != ApprovedEvidence.RoleSource.TRANSFER)
                .map(ApprovedEvidence.RoleEvidence::role).toList());
        var checks = new ArrayList<Check>();
        for (var skill : requirements.skills()) {
            var result = Qualification.matchSkill(skill, evidence);
            boolean listed = skill.demands().isEmpty() && !skill.commercial() && result.reason().equals("SKILL_SELF_REPORTED");
            checks.add(check(String.join(" / ", skill.alternatives()), skill.strength(), result, listed));
        }
        for (var item : requirements.experience()) {
            String subject = item.skills().isEmpty() ? "Doświadczenie na stanowisku"
                    : String.join(Boolean.TRUE.equals(item.alternative()) ? " / " : ", ", item.skills());
            checks.add(check(subject + " (" + item.requirement().minimumMonths() + " mies.)", item.requirement().strength(),
                    Qualification.experience(item, evidence, requirements.roles(), evaluatedOn, null), false));
        }
        var mandatoryTechnical = checks.stream().filter(check -> check.detail().importance() == REQUIRED).toList();
        boolean requiredTechnicalEvidence = mandatoryTechnical.isEmpty() || mandatoryTechnical.stream().anyMatch(Check::matched);
        for (var item : requirements.languages())
            checks.add(check(item.language() + " " + item.minimum(), item.strength(), Qualification.language(item, evidence), false));
        for (var item : requirements.degrees())
            checks.add(check("Wykształcenie", item.requirement().strength(),
                    Qualification.degree(item, evidence, requirements.roles(), null, evaluatedOn), false));
        boolean titleMatch = titleSkills.isEmpty();
        for (String technology : titleSkills) {
            var title = new OfferRequirements.Skill("title", List.of(technology), UNSPECIFIED, false, List.of());
            var finding = Qualification.matchSkill(title, evidence);
            boolean shown = finding.state() == Qualification.State.SUPPORTED;
            titleMatch |= shown;
            if (checks.stream().noneMatch(check -> check.detail().requirement().equals(technology)))
                checks.add(new Check(new Finding(technology, UNSPECIFIED,
                        shown ? finding.reason() : "TITLE_SKILL_NOT_SHOWN"), shown, false, true));
        }
        var missingStack = titleStack.stream().filter(technology -> document.proposals().stream()
                .noneMatch(fact -> hasStack(fact, technology))).toList();
        missingStack.forEach(technology -> checks.add(new Check(
                new Finding(technology, UNSPECIFIED, "TITLE_STACK_NOT_SHOWN"), false, false, true)));
        return new Fit(document, language != TextLanguage.UNKNOWN && language == document.metadata().language(),
                focus, experience, !titleMatch || !missingStack.isEmpty(), requiredTechnicalEvidence, checks);
    }

    private static boolean hasStack(CandidateFact fact, String technology) {
        String expected = technology.replace(".", "");
        var names = switch (fact) {
            case CandidateFact.Skill skill when skill.context() != CandidateFact.Context.COURSE
                    && skill.context() != CandidateFact.Context.EDUCATION -> List.of(skill.name());
            case CandidateFact.Employment employment -> employment.skills();
            case CandidateFact.Project project -> project.technologies();
            default -> List.<String>of();
        };
        return names.stream().map(MatchingVocabulary::fold).map(name -> name.replace(".", ""))
                .anyMatch(name -> contains(name, expected) || contains(expected, name));
    }

    private static Check check(String label, Strength strength, Qualification.Finding result, boolean listed) {
        boolean supported = result.state() == Qualification.State.SUPPORTED;
        boolean demonstrated = supported && !List.of("SKILL_COURSE", "SKILL_EDUCATIONAL", "SKILL_SELF_REPORTED")
                .contains(result.reason());
        return new Check(new Finding(label, strength, result.reason()), supported || listed, demonstrated, false);
    }

    private static int relation(List<Role> requested, List<Role> observed) {
        if (requested.stream().anyMatch(observed::contains)) return 2;
        return requested.stream().anyMatch(role -> observed.stream().anyMatch(other -> relatedRole(role, other))) ? 1 : 0;
    }

    private static List<Finding> gaps(Fit fit) {
        return fit.checks().stream().filter(check -> !check.matched() && (check.titleSkill() || check.detail().importance() != UNSPECIFIED))
                .map(Check::detail).toList();
    }

    private static List<Attachment> attachments(List<ApplicationDocument> documents, List<CandidateReview.Entry> approved,
                                                OfferRequirements requirements, Fit chosen) {
        var missing = requirements.skills().stream().filter(skill -> skill.strength() != UNSPECIFIED)
                .filter(skill -> chosen.checks().stream().anyMatch(check -> !check.matched()
                        && check.detail().requirement().equals(String.join(" / ", skill.alternatives())))).toList();
        return documents.stream().filter(document -> !document.isCv() && !document.needsClassification())
                .filter(document -> document.revision().documentType() != DocumentType.CV)
                .sorted(Comparator.<ApplicationDocument>comparingInt(d -> d.revision().documentType() == DocumentType.CERTIFICATE ? 0 : 1)
                        .thenComparing(ApplicationDocument::relativeRef))
                .map(document -> attachment(document, approved, missing)).filter(attachment -> !attachment.relevantSkills().isEmpty())
                .limit(3).toList();
    }

    private static Attachment attachment(ApplicationDocument document, List<CandidateReview.Entry> approved,
                                         List<OfferRequirements.Skill> missing) {
        var source = new CandidateReview.Evidence(DOCUMENT, document.revision().id());
        var facts = approved.stream().filter(entry -> entry.decision() == ACCEPTED && entry.evidence().contains(source))
                .map(CandidateReview.Entry::fact).filter(document.proposals()::contains)
                .flatMap(fact -> switch (fact) {
                    case CandidateFact.Skill skill -> MatchingVocabulary.skills(skill.name()).stream();
                    case CandidateFact.Course course -> MatchingVocabulary.skills(course.name()).stream();
                    default -> java.util.stream.Stream.<String>empty();
                }).distinct().toList();
        var relevant = missing.stream().flatMap(skill -> skill.alternatives().stream())
                .filter(needed -> facts.stream().anyMatch(observed -> exactSkill(needed, observed))).distinct().toList();
        return new Attachment(reference(document), relevant);
    }

    private static Document reference(ApplicationDocument document) {
        return new Document(document.revision().documentId(), document.revision().id(), document.relativeRef(),
                document.metadata() == null ? TextLanguage.UNKNOWN : document.metadata().language());
    }
}
