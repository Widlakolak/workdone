package com.workdone.backend.profile.parser;

import com.workdone.backend.joboffer.matching.MatchingVocabulary.Role;
import com.workdone.backend.profile.domain.CandidateDocuments.Diagnostic;
import com.workdone.backend.profile.domain.CandidateDocuments.DocumentType;
import com.workdone.backend.profile.domain.CandidateDocuments.ExtractionState;
import com.workdone.backend.profile.domain.CandidateDocuments.Format;
import com.workdone.backend.profile.domain.CandidateDocuments.SourceState;
import com.workdone.backend.profile.domain.CandidateDocuments.TextLanguage;
import com.workdone.backend.profile.domain.CandidateFact;
import com.workdone.backend.profile.domain.CandidateReview;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static com.workdone.backend.profile.domain.CandidateFact.*;
import static com.workdone.backend.profile.domain.CandidateReview.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class CandidateDocumentTest {
    @TempDir Path temp;

    @Test
    void parsesSyntheticDocxPdfUtf8AndMarkdown() throws Exception {
        byte[] docx = docx("""
                <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                <w:body><w:p><w:r><w:t>Umiejętności</w:t></w:r></w:p>
                <w:p><w:r><w:t>Java, Kotlin</w:t></w:r></w:p></w:body></w:document>
                """, 0);
        assertThat(CvDocumentParser.parse(Format.DOCX, docx)).isEqualTo("Umiejętności\nJava, Kotlin\n");
        assertThat(CvDocumentParser.parse(Format.PDF, pdf())).contains("Skills", "Java");
        for (var format : List.of(Format.TXT, Format.MARKDOWN)) {
            assertThat(CvDocumentParser.parse(format, utf8("## Języki\npolski"))).contains("Języki");
        }
        assertThat(Format.fromName("fixture.DoCx")).isEqualTo(Format.DOCX);
        assertThat(Format.fromName("fixture.html")).isNull();
    }

    @Test
    void enforcesFileXmlZipAndExtractedTextLimits() throws Exception {
        assertThatThrownBy(() -> CvDocumentParser.parse(Format.PDF, utf8("invalid"))).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> CvDocumentParser.parse(Format.DOCX, utf8("incomplete"))).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> CvDocumentParser.parse(Format.TXT, new byte[4 * 1024 * 1024 + 1]))
                .isInstanceOf(CvDocumentParser.Limit.class);
        assertThatThrownBy(() -> CvDocumentParser.parse(Format.MARKDOWN, utf8("x".repeat(32_001))))
                .isInstanceOf(CvDocumentParser.Limit.class);
        byte[] expanded = docx("<root/>", 12 * 1024 * 1024 + 1);
        assertThatThrownBy(() -> CvDocumentParser.parse(Format.DOCX, expanded)).isInstanceOf(CvDocumentParser.Limit.class);
        byte[] dtd = docx("<!DOCTYPE root [<!ENTITY inline 'local sample'>]><root>&inline;</root>", 0);
        assertThatThrownBy(() -> CvDocumentParser.parse(Format.DOCX, dtd)).isInstanceOf(IOException.class);
    }

    @Test
    void inventoryIgnoresLinksTempAndOutOfScopeFilesAndDetectsRevisions() throws Exception {
        var parser = mock(CvDocumentParser.class);
        when(parser.extract(eq(Format.TXT), any(), anyLong())).thenAnswer(call -> new String(call.getArgument(1), StandardCharsets.UTF_8));
        var inventory = new DocumentInventory(parser);
        var directory = Files.createDirectory(temp.resolve("input"));
        var initial = old(directory.resolve("first.TXT"), "Skills\nJava");
        old(directory.resolve("second.txt"), "Skills\nJava");
        old(directory.resolve(".hidden.txt"), "ignore");
        old(directory.resolve("~update.txt"), "ignore");
        old(directory.resolve("fixture.exe"), "ignore");
        Files.createSymbolicLink(directory.resolve("link.txt"), old(temp.resolve("outside.txt"), "ignore"));
        Files.createSymbolicLink(directory.resolve("dir"), temp);
        var deep = Files.createDirectories(directory.resolve("one/two/three"));
        old(deep.resolve("deep.txt"), "ignore");
        Files.writeString(directory.resolve("partial.txt"), "still writing");
        var first = inventory.scan(directory, ignored -> false);
        assertThat(first).hasSize(3);
        assertThat(first.getFirst().key().sha256()).isEqualTo(first.getLast().key().sha256());
        assertThat(first.get(1).state()).isEqualTo(SourceState.DEFERRED);
        verify(parser, times(1)).extract(eq(Format.TXT), any(), anyLong());
        String hash = first.getFirst().key().sha256();
        Files.move(initial, directory.resolve("renamed.txt"));
        var renamed = inventory.scan(directory, hash::equals);
        assertThat(renamed).noneMatch(file -> file.relativeRef().equals("first.TXT"));
        assertThat(renamed).anyMatch(file -> file.relativeRef().equals("renamed.txt") && file.key().sha256().equals(hash));
        old(directory.resolve("renamed.txt"), "Skills\nKotlin");
        Files.delete(directory.resolve("second.txt"));
        var modified = inventory.scan(directory, hash::equals);
        assertThat(modified).anyMatch(file -> file.relativeRef().equals("renamed.txt") && !file.key().sha256().equals(hash));
        assertThatThrownBy(() -> inventory.scan(directory.resolve("../input"), ignored -> false)).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> inventory.scan(directory.resolve("dir"), ignored -> false)).isInstanceOf(IOException.class);
        try (var channel = Files.newByteChannel(directory.resolve("oversize.txt"),
                java.nio.file.StandardOpenOption.CREATE_NEW, java.nio.file.StandardOpenOption.WRITE)) {
            channel.position(4 * 1024 * 1024L);
            channel.write(java.nio.ByteBuffer.wrap(new byte[1]));
        }
        assertThat(inventory.scan(directory, hash::equals)).anyMatch(file -> file.relativeRef().equals("oversize.txt")
                && file.state() == SourceState.LIMITED);
    }

    @Test
    void fiveCvProposalsMergeOnlyReliableIdentitiesAndKeepUnknowns() {
        var extractor = new CandidateFactExtractor();
        var entries = new ArrayList<Entry>();
        for (int i = 0; i < 5; i++) {
            var extraction = extractor.extract("""
                    Employment
                    Synthetic Studio | Developer | 2021-01 - 2022-05 | employment
                    Doświadczenie
                    Synthetic Studio | Developer | 2020 - 2022-05 | employment
                    Other Studio | Assistant
                    Skills
                    %s
                    Projects
                    Personal Fixture | Local project | Postgres
                    Unique Synthetic Project %s | Small local tool
                    Education
                    Sample Institute | Computing | 2020 - 2021 | incomplete
                    Języki
                    English
                    Candidate contact fixture@example.test
                    """.formatted(i % 2 == 0 ? "Postgres" : "PostgreSQL", i));
            var evidence = new Evidence(Origin.DOCUMENT, new UUID(0, i + 1));
            extraction.proposals().forEach(fact -> entries.add(new Entry(fact, List.of(evidence), Decision.PROPOSED)));
        }
        var merged = CandidateReview.merge(List.of(), entries);
        assertThat(merged.stream().filter(entry -> entry.fact() instanceof Employment)).hasSize(3);
        assertThat(merged.stream().filter(entry -> entry.fact() instanceof Employment job && job.position().equals("Assistant")))
                .allSatisfy(entry -> assertThat(((Employment) entry.fact()).start()).isNull());
        assertThat(merged.stream().filter(entry -> entry.fact() instanceof Skill)).singleElement().satisfies(entry -> {
            assertThat(entry.evidence()).hasSize(5);
            assertThat((Skill) entry.fact()).isEqualTo(new Skill("postgresql", List.of("Postgres", "PostgreSQL"),
                    SkillCategory.DATABASE, Context.SELF_REPORTED, null, null));
        });
        assertThat(merged.stream().filter(entry -> entry.fact() instanceof Project)).hasSize(6);
        assertThat(merged).anyMatch(entry -> entry.fact() instanceof Project project && project.technologies().equals(List.of("postgresql")));
        assertThat(merged).anyMatch(entry -> entry.fact() instanceof Education school && school.completion() == Completion.INCOMPLETE);
        assertThat(merged).anyMatch(entry -> entry.fact() instanceof Language language && language.proficiency() == Proficiency.UNKNOWN);
        assertThat(CandidateReview.conflicts(merged)).singleElement()
                .extracting(Conflict::type).isEqualTo(ConflictType.EMPLOYMENT_PERIOD);
        assertThatThrownBy(() -> CandidateReview.approved(merged)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void extractsFactsFromPolishTwoColumnWordDocument() throws Exception {
        String text = CvDocumentParser.parse(Format.DOCX, docxFixture("polish-two-columns"));
        assertThat(text).contains("Java 21, Spring Boot\tPostgreSQL", "Docker Compose\nJUnit 5",
                "Niemiecki\nDoświadczenie zawodowe", "Projekty własne").doesNotContain("Unique fallback text");

        var extraction = new CandidateFactExtractor().extract(text);
        assertThat(extraction.diagnostics()).contains(Diagnostic.FACTS_RECOGNIZED);
        assertThat(extraction.proposals()).contains(
                new Employment("Studio Koral sp. z o.o.", "Programista Java", Collaboration.EMPLOYMENT,
                        new DateValue("2020-03", Precision.MONTH), null, true, null, null),
                new Education("Uniwersytet Fikcyjny", "Informatyka", new DateValue("2018", Precision.YEAR),
                        new DateValue("2020", Precision.YEAR), Completion.INCOMPLETE),
                new Language("English", Proficiency.B2), new Language("German", Proficiency.UNKNOWN),
                new Skill("spring boot", List.of("Spring Boot"), SkillCategory.FRAMEWORK, Context.SELF_REPORTED, null, null),
                new Skill("react", List.of("React"), SkillCategory.FRAMEWORK, Context.PERSONAL_PROJECT, null, null),
                new Skill("kafka", List.of("Kafka"), SkillCategory.TOOL, Context.UNKNOWN, null, null));
        assertThat(extraction.proposals().toString()).doesNotContain("example.test", "000 111 222", "COMMERCIAL");
    }

    @Test
    void extractsEnglishMultilineEmploymentAndTableSkills() throws Exception {
        var extraction = new CandidateFactExtractor().extract(CvDocumentParser.parse(Format.DOCX,
                docxFixture("english-technical")));
        assertThat(extraction.proposals()).contains(
                new Employment("Paper Lantern Labs", "Backend Engineer", Collaboration.UNKNOWN,
                        new DateValue("2021-08", Precision.MONTH), new DateValue("2024-02", Precision.MONTH), false, null, null),
                new Employment("Synthetic Dune Ltd", "QA Engineer", Collaboration.UNKNOWN,
                        new DateValue("2024-04", Precision.MONTH), null, true, null, null),
                new Course("Synthetic Docker lab", null, null, null),
                new Language("English", Proficiency.NATIVE), new Language("French", Proficiency.UNKNOWN));
        assertThat(extraction.proposals().stream().filter(Skill.class::isInstance).map(Skill.class::cast).map(Skill::name))
                .contains("spring security", "rest", "xml", "json", "openapi", "selenium", "github actions",
                        "javascript", "html", "css", "excel", "power bi", "salesforce", "h2").doesNotContain("java", "git", "spring");
    }

    @Test
    void textPdfAndUnknownLayoutProduceDifferentReviewOutcomes() throws Exception {
        var extractor = new CandidateFactExtractor();
        assertThat(extractor.extract(CvDocumentParser.parse(Format.PDF, pdf())).proposals()).containsExactly(
                new Skill("java", List.of("Java"), SkillCategory.LANGUAGE, Context.SELF_REPORTED, null, null));
        var unknown = extractor.extract("## Other activities\nUnstructured synthetic text");
        assertThat(unknown.state()).isEqualTo(ExtractionState.REVIEW_REQUIRED);
        assertThat(unknown.diagnostics()).containsExactly(Diagnostic.NO_RECOGNIZED_FACTS, Diagnostic.UNRECOGNIZED_SECTIONS);
        assertThat(extractor.extract(" \n").diagnostics()).containsExactly(Diagnostic.NO_EXTRACTABLE_TEXT);
        assertThatThrownBy(() -> CvDocumentParser.parse(Format.DOCX, docx("<root/>", 0)))
                .isInstanceOfSatisfying(CvDocumentParser.Limit.class,
                        error -> assertThat(error.reason()).isEqualTo(Diagnostic.UNSUPPORTED_LAYOUT));
    }

    @Test
    void distinguishesApplicationMetadataFromSpokenLanguagesAndAmbiguousDocuments() {
        var extractor = new CandidateFactExtractor();
        var cv = extractor.extract("""
                Application Support & Integration Engineer
                Profil zawodowy
                Rozwijam oraz utrzymuję aplikacje.
                Doświadczenie zawodowe
                Fikcyjne Studio | Support Engineer 03.2020 – 05.2024
                Umiejętności techniczne
                SQL
                Wybrane projekty własne | 2026
                Git
                Wykształcenie, kursy i języki
                Języki: polski – ojczysty | angielski – zaawansowany (C1)
                """);
        assertThat(cv.type()).isEqualTo(DocumentType.CV);
        assertThat(cv.application().language()).isEqualTo(TextLanguage.PL);
        assertThat(cv.application().focus()).containsExactlyInAnyOrder(Role.TECHNICAL_SUPPORT, Role.INTEGRATION_SPECIALIST);
        assertThat(cv.proposals()).anyMatch(fact -> fact instanceof Employment job
                && new DateValue("2020-03", Precision.MONTH).equals(job.start()))
                .contains(new Language("English", Proficiency.C1), new Language("Polish", Proficiency.NATIVE));
        assertThat(extractor.extract("Certificate of Completion\nThis is to certify successful training in Java."
                + "\nTechnical Skills\nJava").type()).isEqualTo(DocumentType.CERTIFICATE);
        assertThat(extractor.extract("Experience\nEducation\nA copied profile without extractable work").type())
                .isEqualTo(DocumentType.UNKNOWN);
        assertThat(Format.fromName("profile.png")).isNull();
    }

    @Test
    void differentiatesPdfPageEncryptionAndScanLimits() throws Exception {
        var bytes = new ByteArrayOutputStream();
        try (var document = new PDDocument()) {
            for (int page = 0; page < 31; page++) document.addPage(new PDPage());
            document.save(bytes);
        }
        assertThatThrownBy(() -> CvDocumentParser.parse(Format.PDF, bytes.toByteArray()))
                .isInstanceOfSatisfying(CvDocumentParser.Limit.class,
                        error -> assertThat(error.reason()).isEqualTo(Diagnostic.PDF_PAGES));
        bytes.reset();
        try (var document = new PDDocument()) {
            document.addPage(new PDPage());
            document.protect(new org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy(
                    "synthetic-owner", "synthetic-reader", new org.apache.pdfbox.pdmodel.encryption.AccessPermission()));
            document.save(bytes);
        }
        assertThatThrownBy(() -> CvDocumentParser.parse(Format.PDF, bytes.toByteArray()))
                .isInstanceOfSatisfying(CvDocumentParser.Limit.class,
                        error -> assertThat(error.reason()).isEqualTo(Diagnostic.PDF_ENCRYPTED));
        assertThatThrownBy(() -> new CvDocumentParser(20).extract(Format.PDF, bytes.toByteArray(), System.nanoTime()))
                .isInstanceOfSatisfying(CvDocumentParser.Limit.class,
                        error -> assertThat(error.reason()).isEqualTo(Diagnostic.SCAN_TIME));
    }

    @Test
    void triesTransientParseOnlyOncePerScanAndAllowsOwnerRescan() throws Exception {
        var first = old(temp.resolve("first.txt"), "Skills\nJava");
        old(temp.resolve("copy.txt"), Files.readString(first));
        var parser = mock(CvDocumentParser.class);
        when(parser.extract(eq(Format.TXT), any(), anyLong()))
                .thenThrow(new CvDocumentParser.Limit(Diagnostic.WORKER_TIMEOUT)).thenReturn("Skills\nJava");
        var inventory = new DocumentInventory(parser);
        assertThat(inventory.scan(temp, ignored -> false)).allSatisfy(observation -> {
            assertThat(observation.state()).isEqualTo(SourceState.DEFERRED);
            assertThat(observation.diagnostic()).isEqualTo(Diagnostic.WORKER_TIMEOUT);
            assertThat(observation.extraction()).isNull();
        });
        verify(parser, times(1)).extract(eq(Format.TXT), any(), anyLong());
        assertThat(inventory.scan(temp, ignored -> false)).allSatisfy(observation -> {
            assertThat(observation.state()).isEqualTo(SourceState.AVAILABLE);
            assertThat(observation.extraction().proposals()).hasSize(1);
        });
        verify(parser, times(2)).extract(eq(Format.TXT), any(), anyLong());
    }

    @Test
    void draftCapacityKeepsReviewedEntriesAndPrioritizesStructuredFacts() {
        var owner = new Evidence(Origin.OWNER, null);
        var document = new Evidence(Origin.DOCUMENT, new UUID(0, 1));
        var reviewed = java.util.stream.IntStream.range(0, 63).mapToObj(index -> new Entry(
                new Course("Synthetic course " + index, null, null, null), List.of(owner), Decision.ACCEPTED)).toList();
        var job = new Entry(new Employment("Fixture", "Engineer", Collaboration.UNKNOWN, null, null, null, null, null),
                List.of(document), Decision.PROPOSED);
        var skill = new Entry(new Skill("Java", List.of("Java"), SkillCategory.LANGUAGE, Context.SELF_REPORTED, null, null),
                List.of(document), Decision.PROPOSED);
        var merged = CandidateReview.mergeScan(reviewed, List.of(skill, job, skill));
        assertThat(merged.entries()).containsExactlyElementsOf(java.util.stream.Stream.concat(reviewed.stream(),
                java.util.stream.Stream.of(job)).toList());
        assertThat(merged.omittedEntries()).isEqualTo(1);
        assertThat(merged.omittedEvidence()).isZero();
    }

    private static byte[] docxFixture(String name) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            for (String part : List.of("[Content_Types].xml", "_rels/.rels", "word/_rels/document.xml.rels", "word/numbering.xml")) {
                addFixturePart(zip, part, "/cv/package/" + part);
            }
            addFixturePart(zip, "word/document.xml", "/cv/" + name + ".xml");
        }
        return bytes.toByteArray();
    }

    private static void addFixturePart(ZipOutputStream zip, String part, String resource) throws IOException {
        zip.putNextEntry(new ZipEntry(part));
        try (var input = CandidateDocumentTest.class.getResourceAsStream(resource)) {
            java.util.Objects.requireNonNull(input).transferTo(zip);
        }
        zip.closeEntry();
    }

    private static Path old(Path path, String content) throws IOException {
        Files.writeString(path, content);
        return Files.setLastModifiedTime(path, FileTime.from(Instant.now().minusSeconds(10)));
    }

    private static byte[] utf8(String value) { return value.getBytes(StandardCharsets.UTF_8); }

    private static byte[] docx(String xml, int expansion) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("word/document.xml"));
            zip.write(utf8(xml));
            zip.closeEntry();
            if (expansion > 0) {
                zip.putNextEntry(new ZipEntry("word/embeddings/fixture.bin"));
                var buffer = new byte[8192];
                for (int remaining = expansion; remaining > 0; remaining -= buffer.length) {
                    zip.write(buffer, 0, Math.min(remaining, buffer.length));
                }
            }
        }
        return bytes.toByteArray();
    }

    private static byte[] pdf() throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var document = new PDDocument()) {
            var page = new PDPage();
            document.addPage(page);
            try (var stream = new PDPageContentStream(document, page)) {
                stream.beginText();
                stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                stream.newLineAtOffset(25, 700);
                stream.showText("Skills");
                stream.newLineAtOffset(0, -20);
                stream.showText("Java");
                stream.endText();
            }
            document.save(bytes);
        }
        return bytes.toByteArray();
    }
}
