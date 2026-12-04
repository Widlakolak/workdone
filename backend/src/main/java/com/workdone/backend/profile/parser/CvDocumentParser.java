package com.workdone.backend.profile.parser;

import com.workdone.backend.profile.domain.CandidateDocuments.Format;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.stereotype.Component;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.Writer;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.ReentrantLock;
import java.util.zip.ZipInputStream;

import static com.workdone.backend.profile.domain.CandidateDocuments.MAX_CHARACTERS;
import static com.workdone.backend.profile.domain.CandidateDocuments.MAX_FILE_BYTES;

@Component
public class CvDocumentParser {
    static final int TIMEOUT_SECONDS = 7;
    private static final int ZIP_BYTES = 12 * 1024 * 1024;
    private static final int ZIP_ENTRIES = 128;
    private static final int PDF_PAGES = 30;
    private static final int OUTPUT_BYTES = MAX_CHARACTERS * 4;
    private static final String WORD_NS = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    private final ReentrantLock extractionSlot = new ReentrantLock();
    private Process worker;

    public static final class Limit extends IOException {}

    public String extract(Format format, byte[] input) throws IOException, InterruptedException {
        if (!extractionSlot.tryLock()) throw new Limit();
        try {
            return extractInWorker(format, input);
        } finally {
            extractionSlot.unlock();
        }
    }

    private String extractInWorker(Format format, byte[] input) throws IOException, InterruptedException {
        if (input.length > MAX_FILE_BYTES || (worker != null && worker.isAlive())) throw new Limit();
        Path scratch = Files.createTempFile("workdone-document-", ".tmp");
        try {
            Files.write(scratch, input);
            worker = new ProcessBuilder(workerCommand(format, scratch)).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            var process = worker;
            var output = new FutureTask<>(() -> {
                try (var stream = process.getInputStream()) {
                    return stream.readNBytes(OUTPUT_BYTES + 1);
                }
            });
            Thread.ofPlatform().daemon().name("candidate-parser-output").start(output);
            if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) throw new Limit();
            if (process.exitValue() == 2) throw new Limit();
            if (process.exitValue() != 0) throw new IOException("Document extraction failed");
            byte[] result;
            try {
                result = output.get(1, TimeUnit.SECONDS);
            } catch (ExecutionException e) {
                throw new IOException("Document extraction failed");
            } catch (TimeoutException e) {
                throw new Limit();
            }
            if (result.length > OUTPUT_BYTES) throw new Limit();
            return new String(result, StandardCharsets.UTF_8);
        } finally {
            if (worker != null && worker.isAlive()) worker.destroyForcibly();
            Files.deleteIfExists(scratch);
        }
    }

    private static List<String> workerCommand(Format format, Path path) {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = System.getProperty("java.class.path");
        String main = CvDocumentParser.class.getName();
        var command = new ArrayList<>(List.of(java, "-Xmx64m", "-XX:MaxDirectMemorySize=16m", "-XX:ActiveProcessorCount=1"));
        try {
            Class.forName("org.springframework.boot.loader.launch.PropertiesLauncher", false, ClassLoader.getSystemClassLoader());
            command.addAll(List.of("-Dloader.main=" + main, "-cp", classpath, "org.springframework.boot.loader.launch.PropertiesLauncher"));
        } catch (ClassNotFoundException e) {
            command.addAll(List.of("-cp", classpath, main));
        }
        command.addAll(List.of(format.name(), path.toString()));
        return command;
    }

    public static void main(String[] args) {
        try {
            try (var input = Files.newInputStream(Path.of(args[1]))) {
                byte[] bytes = input.readNBytes(MAX_FILE_BYTES + 1);
                System.out.write(parse(Format.valueOf(args[0]), bytes).getBytes(StandardCharsets.UTF_8));
            }
        } catch (Limit | OutOfMemoryError e) {
            System.exit(2);
        } catch (Exception e) {
            System.exit(1);
        }
    }

    static String parse(Format format, byte[] bytes) throws IOException {
        if (bytes.length > MAX_FILE_BYTES) throw new Limit();
        return switch (format) {
            case TXT, MARKDOWN -> {
                String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
                if (text.indexOf(0) >= 0) throw new IOException("Expected UTF-8 text");
                if (text.length() > MAX_CHARACTERS) throw new Limit();
                yield text;
            }
            case DOCX -> docx(bytes);
            case PDF -> pdf(bytes);
        };
    }

    private static String docx(byte[] bytes) throws IOException {
        if (!completeZip(bytes)) throw new IOException("Incomplete DOCX archive");
        byte[] document = null;
        int entries = 0;
        int expanded = 0;
        byte[] buffer = new byte[8192];
        try (var zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                if (++entries > ZIP_ENTRIES) throw new Limit();
                var xml = "word/document.xml".equals(entry.getName()) ? new java.io.ByteArrayOutputStream() : null;
                if (xml != null && document != null) throw new IOException("Duplicate document part");
                for (int count; (count = zip.read(buffer)) != -1; ) {
                    expanded += count;
                    if (expanded > ZIP_BYTES) throw new Limit();
                    if (xml != null) xml.write(buffer, 0, count);
                }
                if (xml != null) document = xml.toByteArray();
            }
        }
        if (document == null) throw new IOException("Missing document part");
        var factory = XMLInputFactory.newFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        factory.setXMLResolver((a, b, c, d) -> { throw new XMLStreamException("External input denied"); });
        var text = new BoundedText();
        try {
            var xml = factory.createXMLStreamReader(new ByteArrayInputStream(document));
            try {
                boolean collecting = false;
                while (xml.hasNext()) {
                    int event = xml.next();
                    if (event == XMLStreamConstants.DTD || event == XMLStreamConstants.ENTITY_REFERENCE)
                        throw new IOException("Unsupported XML construct");
                    if (event == XMLStreamConstants.START_ELEMENT && WORD_NS.equals(xml.getNamespaceURI())) {
                        if ("t".equals(xml.getLocalName())) collecting = true;
                        if ("tab".equals(xml.getLocalName())) text.write(" ");
                        if ("br".equals(xml.getLocalName())) text.write("\n");
                    } else if (event == XMLStreamConstants.END_ELEMENT && WORD_NS.equals(xml.getNamespaceURI())) {
                        if ("t".equals(xml.getLocalName())) collecting = false;
                        if ("p".equals(xml.getLocalName())) text.write("\n");
                    } else if (collecting && (event == XMLStreamConstants.CHARACTERS || event == XMLStreamConstants.CDATA)) {
                        text.write(xml.getTextCharacters(), xml.getTextStart(), xml.getTextLength());
                    }
                }
            } finally {
                xml.close();
            }
        } catch (XMLStreamException e) {
            throw new IOException("Invalid document XML");
        }
        return text.toString();
    }

    private static boolean completeZip(byte[] bytes) {
        int minimum = Math.max(0, bytes.length - 22 - 65535);
        for (int end = bytes.length - 22; end >= minimum; end--) {
            if (bytes[end] == 'P' && bytes[end + 1] == 'K' && bytes[end + 2] == 5 && bytes[end + 3] == 6) {
                int comment = Byte.toUnsignedInt(bytes[end + 20]) + 256 * Byte.toUnsignedInt(bytes[end + 21]);
                if (end + 22 + comment == bytes.length) return true;
            }
        }
        return false;
    }

    private static String pdf(byte[] bytes) throws IOException {
        if (bytes.length < 5 || !new String(bytes, 0, 5, StandardCharsets.US_ASCII).equals("%PDF-"))
            throw new IOException("Invalid PDF signature");
        try (var document = Loader.loadPDF(bytes)) {
            if (document.isEncrypted() || document.getNumberOfPages() > PDF_PAGES) throw new Limit();
            var text = new BoundedText();
            var stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            stripper.writeText(document, text);
            return text.toString();
        }
    }

    private static final class BoundedText extends Writer {
        private final StringBuilder content = new StringBuilder();

        @Override public void write(char[] chars, int offset, int length) throws Limit {
            if (content.length() + length > MAX_CHARACTERS) throw new Limit();
            content.append(chars, offset, length);
        }

        @Override public void write(String value, int offset, int length) throws Limit {
            if (content.length() + length > MAX_CHARACTERS) throw new Limit();
            content.append(value, offset, offset + length);
        }

        @Override public void flush() {}
        @Override public void close() {}
        @Override public String toString() { return content.toString(); }
    }
}
