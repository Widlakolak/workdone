package com.workdone.backend.joboffer.matching;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.joboffer.storage.AssessmentHistory;
import com.workdone.backend.joboffer.storage.OfferStore;
import com.workdone.backend.profile.domain.CandidateDocuments.*;
import com.workdone.backend.profile.domain.CandidateFact;
import com.workdone.backend.profile.domain.CandidateReview;
import com.workdone.backend.profile.storage.CandidateStore;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.workdone.backend.joboffer.matching.MatchingVocabulary.Role.*;
import static com.workdone.backend.profile.domain.CandidateFact.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class CvRecommendationTest {
    private static final LocalDate DATE = LocalDate.of(2026, 12, 17);

    @Test
    void selectsTheSameLanguageAndFocusAndKeepsEvidenceWithinTheExactRevision() {
        var old = doc("old.pdf", DocumentType.CV, TextLanguage.PL, List.of(QA_TESTER),
                List.of(skill("selenium"), skill("kafka")));
        var qa = doc("qa.pdf", DocumentType.CV, TextLanguage.PL, List.of(QA_TESTER), List.of(skill("selenium")));
        qa = new ApplicationDocument(qa.relativeRef(), new Revision(qa.revision().id(), old.revision().documentId(), "new", 1,
                Instant.EPOCH, Format.PDF, DocumentType.CV, ExtractionState.EXTRACTED, 3, qa.relativeRef()),
                qa.metadata(), null, qa.proposals());
        var java = doc("java.pdf", DocumentType.CV, TextLanguage.PL, List.of(BACKEND_DEVELOPER), List.of(skill("selenium"), skill("kafka")));
        var english = doc("qa-en.pdf", DocumentType.CV, TextLanguage.EN, List.of(QA_TESTER), List.of(skill("selenium"), skill("kafka")));
        var result = CvRecommendation.recommend(JobOfferRecord.builder().title("Tester oprogramowania")
                .rawDescription("Nasze wymagania\n- Selenium\n- Kafka\nMile widziane\n- Docker").build(),
                List.of(java, english, qa), List.of(approved(old, skill("kafka"))), DATE);

        assertThat(result.cv().revisionId()).isEqualTo(qa.revision().id());
        assertThat(result.cv().documentId()).isEqualTo(old.revision().documentId());
        assertThat(result.offerLanguage()).isEqualTo(TextLanguage.PL);
        assertThat(result.matches()).extracting(CvRecommendation.Finding::requirement).contains("SELENIUM");
        assertThat(result.gaps()).extracting(CvRecommendation.Finding::requirement).contains("KAFKA", "DOCKER");
    }

    @Test
    void matchesOneExactJavaVersionWithoutInferringCompatibility() {
        var cv = doc("backend.pdf", DocumentType.CV, TextLanguage.EN, List.of(BACKEND_DEVELOPER),
                List.of(skill("JDK 17"), skill("Angular")));
        var offer = JobOfferRecord.builder().title("Backend Developer")
                .rawDescription("Requirements: Java 8 or 17. Angular. JDK 21.").build();
        var result = CvRecommendation.recommend(offer, List.of(cv), List.of(), DATE);
        assertThat(result.matches()).extracting(CvRecommendation.Finding::requirement)
                .contains("JAVA_17 / JAVA_8", "ANGULAR");
        assertThat(result.gaps()).extracting(CvRecommendation.Finding::requirement).contains("JAVA_21");
    }

    @Test
    void allowsAnAttachmentWithExactApprovedEvidenceButNeverRanksItAsACv() {
        var java = doc("java.pdf", DocumentType.CV, TextLanguage.EN, List.of(BACKEND_DEVELOPER), List.of(skill("java")));
        var cert = doc("certificate.pdf", DocumentType.CERTIFICATE, TextLanguage.EN, List.of(BACKEND_DEVELOPER), List.of(skill("kafka")));
        var profile = doc("profile.pdf", DocumentType.UNKNOWN, TextLanguage.EN, List.of(BACKEND_DEVELOPER), List.of(skill("kafka")));
        var offer = JobOfferRecord.builder().title("Backend Developer")
                .rawDescription("Requirements\n- Java\nNice to have\n- Kafka\nYou will work with our team.").build();
        var result = CvRecommendation.recommend(offer, List.of(cert, profile, java),
                List.of(approved(cert, skill("kafka")), approved(profile, skill("kafka"))), DATE);

        assertThat(result.cv().revisionId()).isEqualTo(java.revision().id());
        assertThat(result.attachments()).singleElement().satisfies(attachment -> {
            assertThat(attachment.document().revisionId()).isEqualTo(cert.revision().id());
            assertThat(attachment.relevantSkills()).containsExactly("KAFKA");
        });
        assertThat(result.classificationReview()).extracting(CvRecommendation.Document::revisionId)
                .containsExactly(profile.revision().id());
        assertThat(CvRecommendation.recommend(offer, List.of(cert, profile), List.of(), DATE).status())
                .isEqualTo(CvRecommendation.Status.UPDATE_CV);
    }

    @Test
    void handlesSparseOffersAndDoesNotRecommendAnUnsuitableCv() {
        var analyst = doc("a.pdf", DocumentType.CV, TextLanguage.EN, List.of(DATA_ANALYST),
                List.of(skill("sql"), new Language("English", Proficiency.C1)));
        var duplicate = doc("b.pdf", DocumentType.CV, TextLanguage.EN, List.of(DATA_ANALYST), List.of(skill("sql")));
        var sparse = JobOfferRecord.builder().title("Data Analyst").build();
        var fit = CvRecommendation.recommend(sparse, List.of(duplicate, analyst), List.of(), DATE);
        assertThat(fit.cv().revisionId()).isEqualTo(analyst.revision().id());
        assertThat(fit.explanation()).contains("Sprawdź wymagany język", "tylko część");
        var mismatched = sparse.withRawDescription("Nasze wymagania\n- SQL\nMile widziane doświadczenie.");
        var missing = sparse.withRawDescription("Requirements\n- Kafka\n- English C1\nYou will work with our team.");
        assertThat(CvRecommendation.recommend(mismatched, List.of(analyst), List.of(), DATE).cv()).isNull();
        assertThat(CvRecommendation.recommend(missing, List.of(analyst), List.of(), DATE).cv()).isNull();
    }

    @Test
    void prefersFrontendCvOverRelatedFullStackExperience() {
        var full = doc("full.pdf", DocumentType.CV, TextLanguage.EN, List.of(FULL_STACK_DEVELOPER), List.of(skill("react")));
        var front = doc("front.pdf", DocumentType.CV, TextLanguage.EN, List.of(FRONTEND_DEVELOPER), List.of(skill("react")));
        var offer = JobOfferRecord.builder().title("Frontend Developer")
                .rawDescription("Requirements: React. You will work with our team.").build();
        var result = CvRecommendation.recommend(offer, List.of(full, front), List.of(), DATE);
        assertThat(result.cv().revisionId()).isEqualTo(front.revision().id());
    }

    @Test
    void requiresTheBackendStackNamedInTheTitleEvenWhenOtherRequirementsMatch() {
        var java = doc("java.pdf", DocumentType.CV, TextLanguage.EN, List.of(FULL_STACK_DEVELOPER),
                List.of(skill("react"), skill("docker")));
        var offer = JobOfferRecord.builder().title("Full Stack Developer (Node.js / React)")
                .rawDescription("Requirements\n- React\n- Docker\nYou will work with our team.").build();
        var result = CvRecommendation.recommend(offer, List.of(java), List.of(), DATE);
        assertThat(result.status()).isEqualTo(CvRecommendation.Status.UPDATE_CV);
        assertThat(result.gaps()).extracting(CvRecommendation.Finding::reason).contains("TITLE_STACK_NOT_SHOWN");
    }

    @Test
    void usesTheExactSavedSelectionAndDoesNotEvaluateOrWriteAnOffer() {
        var id = UUID.randomUUID();
        var offers = mock(OfferStore.class);
        var matching = mock(StructuredMatching.class);
        var history = mock(AssessmentHistory.class);
        var candidates = mock(CandidateStore.class);
        var controller = new AssessmentController(offers, matching, history, candidates);
        when(offers.findRevision(id, 4)).thenReturn(Optional.of(JobOfferRecord.builder().title("Data Analyst").build()));
        when(history.selection(id, 4, 6)).thenReturn(Optional.of(
                new AssessmentHistory.Selection(6, 2, Instant.EPOCH, AssessmentBatch.Status.RECOMMENDATION)));
        when(history.selection(id, 4, 1)).thenReturn(Optional.of(
                new AssessmentHistory.Selection(1, 2, Instant.EPOCH, AssessmentBatch.Status.EXCLUDED)));
        when(candidates.version(2)).thenReturn(new CandidateStore.Version(2, 1, 1, Instant.EPOCH, List.of()));
        when(candidates.applicationDocuments()).thenReturn(List.of(doc("analyst.pdf", DocumentType.CV, TextLanguage.EN,
                List.of(DATA_ANALYST), List.of(skill("sql")))));
        assertThat(controller.recommendCv(id, 4, 6).recommendation().status()).isEqualTo(CvRecommendation.Status.RECOMMENDED);
        assertThatThrownBy(() -> controller.recommendCv(id, 4, 1)).isInstanceOfSatisfying(ResponseStatusException.class,
                error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        verify(offers, times(2)).findRevision(id, 4);
        verify(history).selection(id, 4, 6);
        verify(history).selection(id, 4, 1);
        verifyNoMoreInteractions(offers, history);
        verifyNoInteractions(matching);
    }

    private static ApplicationDocument doc(String name, DocumentType type, TextLanguage language,
                                           List<MatchingVocabulary.Role> focus, List<CandidateFact> facts) {
        return new ApplicationDocument(name, new Revision(UUID.randomUUID(), UUID.randomUUID(), "hash", 1, Instant.EPOCH,
                Format.PDF, type, ExtractionState.EXTRACTED, 3, name), new ApplicationMetadata(language, focus), null, facts);
    }

    private static CandidateFact.Skill skill(String name) {
        return new CandidateFact.Skill(name, List.of(name), SkillCategory.OTHER, Context.SELF_REPORTED, null, null);
    }

    private static CandidateReview.Entry approved(ApplicationDocument doc, CandidateFact fact) {
        return new CandidateReview.Entry(fact,
                List.of(new CandidateReview.Evidence(CandidateReview.Origin.DOCUMENT, doc.revision().id())),
                CandidateReview.Decision.ACCEPTED);
    }

    @Test
    void ranksTheRevisionWithOneConfirmedLanguageOptionAndKeepsFieldGap() {
        var plain = doc("plain.pdf", DocumentType.CV, TextLanguage.EN, List.of(BACKEND_DEVELOPER), List.of(skill("Java")));
        var german = doc("german.pdf", DocumentType.CV, TextLanguage.EN, List.of(BACKEND_DEVELOPER),
                List.of(skill("Java"), new Language("German", Proficiency.B2),
                        new Education("School", "Math", null, null, Completion.COMPLETED, Degree.MASTER)));
        var offer = JobOfferRecord.builder().title("Backend Developer")
                .rawDescription("Requirements: Java. English B2 or German B2. Computer Science degree.").build();
        var result = CvRecommendation.recommend(offer, List.of(plain, german), List.of(), DATE);
        assertThat(result.cv().revisionId()).isEqualTo(german.revision().id());
        assertThat(result.matches()).extracting(CvRecommendation.Finding::requirement).contains("angielski B2 / niemiecki B2");
        assertThat(result.gaps()).extracting(CvRecommendation.Finding::requirement).contains("Wykształcenie");
    }
}
