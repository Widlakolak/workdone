package com.workdone.backend.profile.parser;

import com.workdone.backend.profile.domain.CandidateDocuments.*;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.channels.Channels;
import java.nio.file.Files;
import java.nio.file.DirectoryStream;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;

import static com.workdone.backend.profile.domain.CandidateDocuments.Diagnostic.*;
import static com.workdone.backend.profile.domain.CandidateDocuments.MAX_FILE_BYTES;
import static com.workdone.backend.profile.domain.CandidateDocuments.MAX_FILES;

@Component
public class DocumentInventory {
    static final int MAX_SCAN_BYTES = 20 * 1024 * 1024;
    static final int MAX_SCAN_CHARACTERS = 128_000;
    private static final int MAX_ENTRIES = 128;
    private static final int MAX_DEPTH = 2;
    private static final Duration SETTLE_TIME = Duration.ofSeconds(3);
    private static final Duration PARSER_BUDGET = Duration.ofSeconds(60);
    private final CvDocumentParser parser;
    private final CandidateFactExtractor extractor = new CandidateFactExtractor();

    public DocumentInventory(CvDocumentParser parser) { this.parser = parser; }

    public List<Observation> scan(Path directory, Predicate<String> hasRevision) throws IOException, InterruptedException {
        Path absolute = directory.toAbsolutePath();
        for (Path part : absolute) {
            if (part.toString().equals("..") || part.toString().equals(".")) throw new IOException("Invalid profile directory");
        }
        var scan = new Scan(hasRevision);
        try (var root = Files.newDirectoryStream(absolute.getRoot())) {
            if (root instanceof SecureDirectoryStream<Path> secure) {
                openDirectory(secure, absolute.iterator(), scan);
                return List.copyOf(scan.observations);
            }
        }
        // The Alpine JRE does not expose descriptor-relative directory access. A read-only
        // mount anchors the root in the container. Only direct children are safe in this mode.
        if (!isReadOnlyMount(absolute) || !absolute.toRealPath().equals(absolute))
            throw new IOException("Secure directory access requires a read-only mount");
        try (var mounted = Files.newDirectoryStream(absolute)) {
            visit(mounted, "", MAX_DEPTH, scan);
        }
        return List.copyOf(scan.observations);
    }

    private static boolean isReadOnlyMount(Path directory) throws IOException {
        String location = directory.toString().replace("\\", "\\134").replace(" ", "\\040")
                .replace("\t", "\\011").replace("\n", "\\012");
        try (var mounts = Files.lines(Path.of("/proc/self/mountinfo"))) {
            return mounts.map(line -> line.split(" ", 7))
                    .anyMatch(fields -> fields.length >= 6 && fields[4].equals(location)
                            && Set.of(fields[5].split(",")).contains("ro"));
        }
    }

    private void openDirectory(SecureDirectoryStream<Path> base, java.util.Iterator<Path> parts, Scan scan)
            throws IOException, InterruptedException {
        if (!parts.hasNext()) {
            visit(base, "", 0, scan);
            return;
        }
        try (var child = base.newDirectoryStream(parts.next(), LinkOption.NOFOLLOW_LINKS)) {
            openDirectory(child, parts, scan);
        }
    }

    private void visit(DirectoryStream<Path> base, String prefix, int depth, Scan scan)
            throws IOException, InterruptedException {
        var entries = new ArrayList<Path>();
        for (var entry : base) {
            if (++scan.entries > MAX_ENTRIES) throw new IOException("Profile inventory limit exceeded");
            entries.add(base instanceof SecureDirectoryStream<?> ? entry.getFileName() : entry);
        }
        entries.sort(Path::compareTo);
        for (Path entry : entries) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            String name = entry.getFileName().toString();
            if (name.startsWith(".") || name.startsWith("~") || name.startsWith("@")
                    || name.codePoints().anyMatch(Character::isISOControl)) continue;
            String relative = prefix + name;
            if (relative.length() > 240) continue;
            var attributes = attributes(base, entry);
            if (attributes.isDirectory() && depth < MAX_DEPTH && base instanceof SecureDirectoryStream<Path> secure) {
                try (var child = secure.newDirectoryStream(entry, LinkOption.NOFOLLOW_LINKS)) {
                    visit(child, relative + "/", depth + 1, scan);
                }
            } else if (attributes.isRegularFile()) {
                var format = Format.fromName(name);
                if (format != null) {
                    if (scan.observations.size() >= MAX_FILES) throw new IOException("Profile inventory limit exceeded");
                    scan.observations.add(observe(base, entry, relative, attributes, format, scan));
                }
            }
        }
    }

    private Observation observe(DirectoryStream<Path> base, Path entry, String relative, BasicFileAttributes before,
                                Format extension, Scan scan) throws InterruptedException {
        long size = before.size();
        if (size > MAX_FILE_BYTES) return unread(relative, SourceState.LIMITED, FILE_SIZE);
        if (size + 1 + scan.readBytes > MAX_SCAN_BYTES) return unread(relative, SourceState.LIMITED, SCAN_BYTES);
        if (size == 0 || before.lastModifiedTime().toInstant().isAfter(scan.settledBefore))
            return unread(relative, SourceState.DEFERRED, SOURCE_NOT_READY);

        byte[] bytes;
        var options = Set.<java.nio.file.OpenOption>of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
        try (var channel = base instanceof SecureDirectoryStream<Path> secure
                ? secure.newByteChannel(entry, options) : Files.newByteChannel(entry, options)) {
            bytes = Channels.newInputStream(channel).readNBytes((int) size + 1);
            scan.readBytes += bytes.length;
            BasicFileAttributes after = attributes(base, entry);
            if (bytes.length != size || !after.isRegularFile() || after.size() != size
                    || !before.lastModifiedTime().equals(after.lastModifiedTime()) || !Objects.equals(before.fileKey(), after.fileKey()))
                return unread(relative, SourceState.DEFERRED, SOURCE_NOT_READY);
        } catch (IOException e) {
            return unread(relative, SourceState.DEFERRED, SOURCE_NOT_READY);
        }

        String hash = sha256(bytes);
        Format format = sniff(extension, bytes);
        var key = new Key(hash, format);
        if (scan.hasRevision.test(hash)) return new Observation(relative, SourceState.AVAILABLE, key, bytes.length, null);
        var attempt = scan.extracted.get(hash);
        if (attempt == null) {
            attempt = extract(format, bytes, scan);
            scan.extracted.put(hash, attempt);
        }
        return new Observation(relative, attempt.state(), key, bytes.length, attempt.extraction(), attempt.diagnostic());
    }

    private static Observation unread(String relative, SourceState state, Diagnostic diagnostic) {
        return new Observation(relative, state, null, 0, null, diagnostic);
    }

    private record Attempt(SourceState state, Extraction extraction, Diagnostic diagnostic) {
        static Attempt available(Extraction extraction) { return new Attempt(SourceState.AVAILABLE, extraction, null); }
        static Attempt deferred(Diagnostic diagnostic) { return new Attempt(SourceState.DEFERRED, null, diagnostic); }
        static Attempt limited(Diagnostic diagnostic) { return new Attempt(SourceState.LIMITED, null, diagnostic); }
    }

    private Attempt extract(Format format, byte[] input, Scan scan) throws InterruptedException {
        if (System.nanoTime() >= scan.deadline) return Attempt.limited(SCAN_TIME);
        if (scan.characters >= MAX_SCAN_CHARACTERS) return Attempt.limited(SCAN_TEXT);
        try {
            String text = parser.extract(format, input, scan.deadline);
            if (scan.characters + text.length() > MAX_SCAN_CHARACTERS) return Attempt.limited(SCAN_TEXT);
            scan.characters += text.length();
            return Attempt.available(extractor.extract(text));
        } catch (CvDocumentParser.Limit e) {
            return switch (e.reason()) {
                case SCAN_TIME -> Attempt.limited(SCAN_TIME);
                case WORKER_TIMEOUT, WORKER_UNAVAILABLE -> Attempt.deferred(e.reason());
                case MALFORMED_DOCUMENT -> permanent(ExtractionState.FAILED, e.reason());
                case UNSUPPORTED_LAYOUT -> permanent(ExtractionState.REVIEW_REQUIRED, e.reason());
                default -> permanent(ExtractionState.LIMITED, e.reason());
            };
        } catch (IOException e) {
            return Attempt.deferred(WORKER_UNAVAILABLE);
        }
    }

    private static Attempt permanent(ExtractionState state, Diagnostic diagnostic) {
        return Attempt.available(new Extraction(DocumentType.UNKNOWN, state, List.of(), List.of(diagnostic)));
    }

    private static Format sniff(Format extension, byte[] bytes) {
        if (bytes.length >= 5 && bytes[0] == '%' && bytes[1] == 'P' && bytes[2] == 'D' && bytes[3] == 'F' && bytes[4] == '-')
            return Format.PDF;
        if (bytes.length >= 4 && bytes[0] == 'P' && bytes[1] == 'K' && bytes[2] == 3 && bytes[3] == 4) return Format.DOCX;
        return extension;
    }

    private static BasicFileAttributes attributes(DirectoryStream<Path> directory, Path path) throws IOException {
        return directory instanceof SecureDirectoryStream<Path> secure
                ? secure.getFileAttributeView(path, BasicFileAttributeView.class, LinkOption.NOFOLLOW_LINKS).readAttributes()
                : Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    }

    public static String sha256(byte[] input) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static final class Scan {
        final Predicate<String> hasRevision;
        final List<Observation> observations = new ArrayList<>();
        final HashMap<String, Attempt> extracted = new HashMap<>();
        final Instant settledBefore = Instant.now().minus(SETTLE_TIME);
        final long deadline = System.nanoTime() + PARSER_BUDGET.toNanos();
        int entries;
        int readBytes;
        int characters;

        Scan(Predicate<String> hasRevision) { this.hasRevision = hasRevision; }
    }
}
