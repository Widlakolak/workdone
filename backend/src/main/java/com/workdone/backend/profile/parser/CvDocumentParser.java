package com.workdone.backend.profile.parser;

import com.workdone.backend.profile.domain.CandidateDocuments.Diagnostic;
import com.workdone.backend.profile.domain.CandidateDocuments.Format;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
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
import java.time.Duration;
import java.util.ArrayDeque;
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
    private static final Duration OTHER_TIMEOUT = Duration.ofSeconds(7);
    private static final String COMPATIBILITY_NS = "http://schemas.openxmlformats.org/markup-compatibility/2006";
    private final Duration pdfTimeout;

    @Autowired
    public CvDocumentParser(@Value("${workdone.profile.pdf-timeout-seconds:20}") int pdfTimeoutSeconds) {
        if (pdfTimeoutSeconds < 15 || pdfTimeoutSeconds > 25) throw new IllegalArgumentException("Invalid PDF parser timeout");
        pdfTimeout = Duration.ofSeconds(pdfTimeoutSeconds);
    }
    private static final int ZIP_BYTES = 12 * 1024 * 1024;
    private static final int ZIP_ENTRIES = 128;
    private static final int PDF_PAGES = 30;
    private static final int OUTPUT_BYTES = MAX_CHARACTERS * 4;
    private static final java.util.regex.Pattern HEADING_STYLE =
            java.util.regex.Pattern.compile("(?iu)(?:heading|nagłówek|nagwek)[1-9]?");
    private static final String WORD_NS = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    private final ReentrantLock extractionSlot = new ReentrantLock();
    private Process worker;

    public static final class Limit extends IOException {
        private final Diagnostic reason;

        public Limit(Diagnostic reason) { this.reason = reason; }

        public Diagnostic reason() { return reason; }
    }

    private enum WorkerExit {
        MALFORMED(1, Diagnostic.MALFORMED_DOCUMENT),
        SIZE(2, Diagnostic.FILE_SIZE),
        ZIP_ENTRIES(3, Diagnostic.ZIP_ENTRIES),
        ZIP_EXPANSION(4, Diagnostic.ZIP_EXPANSION),
        PDF_PAGES(5, Diagnostic.PDF_PAGES),
        PDF_ENCRYPTED(6, Diagnostic.PDF_ENCRYPTED),
        OUTPUT(7, Diagnostic.OUTPUT_LIMIT),
        MEMORY(8, Diagnostic.WORKER_MEMORY),
        DIRECT_MEMORY(9, Diagnostic.WORKER_DIRECT_MEMORY),
        LAYOUT(10, Diagnostic.UNSUPPORTED_LAYOUT);

        private final int code;
        private final Diagnostic reason;
        WorkerExit(int code, Diagnostic reason) {
            this.code = code;
            this.reason = reason;
        }
    }

    public String extract(Format format, byte[] input, long deadline) throws IOException, InterruptedException {
        if (input.length > MAX_FILE_BYTES) throw new Limit(Diagnostic.FILE_SIZE);
        if (!extractionSlot.tryLock()) throw new Limit(Diagnostic.WORKER_UNAVAILABLE);
        try {
            if (worker != null && worker.isAlive()) throw new Limit(Diagnostic.WORKER_UNAVAILABLE);
            return extractInWorker(format, input, deadline);
        } finally {
            extractionSlot.unlock();
        }
    }

    private String extractInWorker(Format format, byte[] input, long deadline) throws IOException, InterruptedException {
        Duration timeout = format == Format.PDF ? pdfTimeout : OTHER_TIMEOUT;
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) throw new Limit(Diagnostic.SCAN_TIME);
        boolean scanBound = remaining < timeout.toNanos();
        long workerDeadline = scanBound ? deadline : System.nanoTime() + timeout.toNanos();
        var timeoutReason = scanBound ? Diagnostic.SCAN_TIME : Diagnostic.WORKER_TIMEOUT;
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
            if (!process.waitFor(Math.max(0, workerDeadline - System.nanoTime()), TimeUnit.NANOSECONDS))
                throw new Limit(timeoutReason);
            if (process.exitValue() != 0) {
                for (var exit : WorkerExit.values()) {
                    if (exit.code == process.exitValue()) throw new Limit(exit.reason);
                }
                throw new Limit(Diagnostic.WORKER_UNAVAILABLE);
            }
            byte[] result;
            try {
                result = output.get(Math.max(0, workerDeadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            } catch (ExecutionException e) {
                throw new Limit(Diagnostic.WORKER_UNAVAILABLE);
            } catch (TimeoutException e) {
                throw new Limit(timeoutReason);
            }
            if (result.length > OUTPUT_BYTES) throw new Limit(Diagnostic.OUTPUT_LIMIT);
            return new String(result, StandardCharsets.UTF_8);
        } finally {
            try {
                if (worker != null && worker.isAlive()) {
                    worker.destroyForcibly();
                    worker.waitFor(1, TimeUnit.SECONDS);
                }
            } finally {
                Files.deleteIfExists(scratch);
            }
        }
    }

    private static List<String> workerCommand(Format format, Path path) {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = System.getProperty("java.class.path");
        String main = CvDocumentParser.class.getName();
        var command = new ArrayList<>(List.of(java, "-Xmx64m", "-XX:MaxDirectMemorySize=16m", "-XX:ActiveProcessorCount=1", "-XX:+UseSerialGC", "-Djava.io.tmpdir=" + path.getParent()));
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
        } catch (Limit e) {
            for (var exit : WorkerExit.values()) {
                if (exit.reason == e.reason()) System.exit(exit.code);
            }
            System.exit(WorkerExit.MALFORMED.code);
        } catch (OutOfMemoryError e) {
            String message = e.getMessage();
            System.exit(message != null && message.contains("direct buffer")
                    ? WorkerExit.DIRECT_MEMORY.code : WorkerExit.MEMORY.code);
        } catch (Exception e) {
            System.exit(WorkerExit.MALFORMED.code);
        }
    }

    static String parse(Format format, byte[] bytes) throws IOException {
        if (bytes.length > MAX_FILE_BYTES) throw new Limit(Diagnostic.FILE_SIZE);
        return switch (format) {
            case TXT, MARKDOWN -> {
                String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
                if (text.indexOf(0) >= 0) throw new IOException("Expected UTF-8 text");
                if (text.length() > MAX_CHARACTERS) throw new Limit(Diagnostic.OUTPUT_LIMIT);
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
                if (++entries > ZIP_ENTRIES) throw new Limit(Diagnostic.ZIP_ENTRIES);
                var xml = "word/document.xml".equals(entry.getName()) ? new java.io.ByteArrayOutputStream() : null;
                if (xml != null && document != null) throw new IOException("Duplicate document part");
                for (int count; (count = zip.read(buffer)) != -1; ) {
                    expanded += count;
                    if (expanded > ZIP_BYTES) throw new Limit(Diagnostic.ZIP_EXPANSION);
                    if (xml != null) xml.write(buffer, 0, count);
                }
                if (xml != null) document = xml.toByteArray();
            }
        }
        if (document == null) throw new Limit(Diagnostic.UNSUPPORTED_LAYOUT);
        var factory = XMLInputFactory.newFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        factory.setXMLResolver((a, b, c, d) -> { throw new XMLStreamException("External input denied"); });
        var text = new BoundedText();
        try {
            var xml = factory.createXMLStreamReader(new ByteArrayInputStream(document));
            try {
                boolean collecting = false;
                boolean mainDocument = false;
                boolean hasDrawing = false;
                var alternatives = new ArrayDeque<Integer>();
                int ignored = 0;
                while (xml.hasNext()) {
                    int event = xml.next();
                    if (event == XMLStreamConstants.DTD || event == XMLStreamConstants.ENTITY_REFERENCE)
                        throw new IOException("Unsupported XML construct");
                    if (ignored > 0) {
                        if (event == XMLStreamConstants.START_ELEMENT) ignored++;
                        if (event == XMLStreamConstants.END_ELEMENT) ignored--;
                        continue;
                    }
                    if (event == XMLStreamConstants.START_ELEMENT || event == XMLStreamConstants.END_ELEMENT) {
                        boolean start = event == XMLStreamConstants.START_ELEMENT;
                        String element = xml.getLocalName();
                        String ns = xml.getNamespaceURI();
                        if (COMPATIBILITY_NS.equals(ns)) {
                            if ("AlternateContent".equals(element)) {
                                if (start) alternatives.push(text.length());
                                else if (!alternatives.isEmpty()) alternatives.pop();
                            } else if (start && !alternatives.isEmpty() && text.length() > alternatives.peek()
                                    && ("Choice".equals(element) || "Fallback".equals(element))) {
                                ignored = 1;
                            }
                        } else if (WORD_NS.equals(ns)) {
                            switch (element) {
                                case "document" -> mainDocument |= start;
                                case "t" -> collecting = start;
                                case "pStyle" -> {
                                    String style = start ? xml.getAttributeValue(WORD_NS, "val") : null;
                                    if (style != null && HEADING_STYLE.matcher(style).matches()) text.write("## ");
                                }
                                case "drawing", "pict", "object" -> hasDrawing |= start;
                                case "tab", "ptab" -> { if (start) text.write("\t"); }
                                case "br", "cr" -> { if (start) text.lineBreak(); }
                                case "txbxContent" -> text.lineBreak();
                                case "p", "tc" -> { if (!start) text.lineBreak(); }
                                case "sym" -> { if (start) text.write(" "); }
                                default -> { }
                            }
                        }
                    } else if (collecting && (event == XMLStreamConstants.CHARACTERS || event == XMLStreamConstants.CDATA)) {
                        text.write(xml.getTextCharacters(), xml.getTextStart(), xml.getTextLength());
                    }
                }
                if (!mainDocument || (hasDrawing && text.toString().isBlank()))
                    throw new Limit(Diagnostic.UNSUPPORTED_LAYOUT);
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
            if (document.isEncrypted()) throw new Limit(Diagnostic.PDF_ENCRYPTED);
            if (document.getNumberOfPages() > PDF_PAGES) throw new Limit(Diagnostic.PDF_PAGES);
            var text = new BoundedText();
            var stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            stripper.writeText(document, text);
            return text.toString();
        } catch (InvalidPasswordException e) {
            throw new Limit(Diagnostic.PDF_ENCRYPTED);
        }
    }

    private static final class BoundedText extends Writer {
        private final StringBuilder content = new StringBuilder();

        @Override public void write(char[] chars, int offset, int length) throws Limit {
            if (content.length() + length > MAX_CHARACTERS) throw new Limit(Diagnostic.OUTPUT_LIMIT);
            content.append(chars, offset, length);
        }

        @Override public void write(String value, int offset, int length) throws Limit {
            if (content.length() + length > MAX_CHARACTERS) throw new Limit(Diagnostic.OUTPUT_LIMIT);
            content.append(value, offset, offset + length);
        }

        int length() { return content.length(); }

        void lineBreak() throws IOException {
            if (!content.isEmpty() && content.charAt(content.length() - 1) != '\n') write("\n");
        }

        @Override public void flush() {}
        @Override public void close() {}
        @Override public String toString() { return content.toString(); }
    }
}
