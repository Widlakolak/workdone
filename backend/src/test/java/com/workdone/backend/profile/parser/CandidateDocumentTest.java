package com.workdone.backend.profile.parser;

import com.workdone.backend.profile.domain.CandidateDocuments.Format;
import com.workdone.backend.profile.domain.CandidateDocuments.SourceState;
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
        when(parser.extract(eq(Format.TXT), any())).thenAnswer(call -> new String(call.getArgument(1), StandardCharsets.UTF_8));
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
        verify(parser, times(1)).extract(eq(Format.TXT), any());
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
                    Education
                    Sample Institute | Computing | 2020 - 2021 | incomplete
                    Języki
                    English
                    Candidate contact fixture@example.test
                    """.formatted(i % 2 == 0 ? "Postgres" : "PostgreSQL"));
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
        assertThat(merged).anyMatch(entry -> entry.fact() instanceof Project project && project.technologies().equals(List.of("postgresql")));
        assertThat(merged).anyMatch(entry -> entry.fact() instanceof Education school && school.completion() == Completion.INCOMPLETE);
        assertThat(merged).anyMatch(entry -> entry.fact() instanceof Language language && language.proficiency() == Proficiency.UNKNOWN);
        assertThat(CandidateReview.conflicts(merged)).singleElement()
                .extracting(Conflict::type).isEqualTo(ConflictType.EMPLOYMENT_PERIOD);
        assertThatThrownBy(() -> CandidateReview.approved(merged)).isInstanceOf(IllegalArgumentException.class);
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
