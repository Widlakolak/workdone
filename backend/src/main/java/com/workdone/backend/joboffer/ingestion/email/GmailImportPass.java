package com.workdone.backend.joboffer.ingestion.email;

import com.workdone.backend.joboffer.ingestion.email.GmailAlertImporter.Cursor;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;

import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.WRITE;

public final class GmailImportPass {
    private static final String CURSOR_VERSION = "v2\n";
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(GmailImportPass.class);
    private record Checkpoint(Cursor cursor, long startMs) {
        static Checkpoint fresh() { return new Checkpoint(Cursor.START, System.currentTimeMillis()); }
    }

    private static final int MAX_CURSOR_BYTES = 21 + CURSOR_VERSION.length() + 2048 + 1 + GmailAlertImporter.PAGE_SIZE * 65;

    private GmailImportPass() {}

    public static String namespace(String source) { return parser(source).providerNamespace(); }

    static EmailAlertParser parser(String source) {
        return switch (source) {
            case "indeed" -> new IndeedJobAlertParser();
            case "linkedin" -> new LinkedInJobAlertParser();
            case "nofluffjobs" -> new NoFluffJobsAlertParser();
            case "justjoinit" -> new JustJoinItAlertParser();
            case "jooble" -> new JoobleAlertParser();
            default -> throw new IllegalArgumentException();
        };
    }

    static GmailAlertImporter.Report importOnce(GmailAlertImporter importer, EmailAlertParser parser,
                                                Path tokenFile, String alias, Path cursorFile) throws IOException {
        Path cursor = cursorFile.toAbsolutePath().normalize();
        String scope = alias + ":";
        // Keep the paths and identity prefixes already used by Indeed and LinkedIn.
        if (!"indeed".equals(parser.providerNamespace())) {
            cursor = cursor.resolveSibling(cursor.getFileName() + "." + parser.providerNamespace());
            scope = parser.providerNamespace() + ":" + scope;
        }
        String prefix = scope + parser.version() + "\n";
        List<String> previousPrefixes = previousPrefixes(parser, scope);
        Path lockFile = cursor.resolveSibling(cursor.getFileName() + ".lock");
        try (var channel = FileChannel.open(lockFile, CREATE, WRITE); var lock = channel.tryLock()) {
            if (lock == null) throw new IOException("Import cursor is in use");
            var counts = new GmailAlertImporter.Counts();
            var start = readCursor(cursor, prefix, previousPrefixes);
            boolean success = false;
            try {
                var next = importer.run(parser, tokenFile, alias, start.cursor(), counts);
                long since = counts.incomplete() ? 0 : start.startMs();
                saveCursor(cursor, prefix, next, since);
                long now = System.currentTimeMillis();
                Long duration = next == null && since > 0 && now >= since && !counts.incomplete() ? now - since : null;
                success = true;
                return counts.report(parser, duration);
            } catch (GmailReadOnlyClient.Failure e) {
                if (start.cursor().pageToken() != null && e.savedTokenRejected()) {
                    saveCursor(cursor, prefix, Cursor.START, 0);
                }
                throw e;
            } finally {
                if (!success) LOG.warn("Gmail interrupted {}", counts.report(parser, null));
            }
        }
    }

    private static List<String> previousPrefixes(EmailAlertParser parser, String scope) {
        if ("linkedin".equals(parser.providerNamespace()) && parser.version() == 3) {
            return List.of(scope + "2\n", scope + "1\n");
        }
        if (parser.version() == 2
                && ("nofluffjobs".equals(parser.providerNamespace()) || "linkedin".equals(parser.providerNamespace()))) {
            return List.of(scope + "1\n");
        }
        return List.of();
    }

    private static Checkpoint readCursor(Path cursor, String prefix, List<String> previousPrefixes) throws IOException {
        try (var input = Files.newInputStream(cursor)) {
            int limit = prefix.length() + MAX_CURSOR_BYTES;
            byte[] data = input.readNBytes(limit + 1);
            if (data.length > limit) throw new IOException("Invalid import cursor");
            String contents = new String(data, StandardCharsets.UTF_8);
            boolean previous = previousPrefixes.stream().anyMatch(contents::startsWith);
            if (!previous && !contents.startsWith(prefix)) {
                throw new IOException("Cursor source, mailbox or parser version differs");
            }
            String payload = contents.substring(prefix.length());
            try {
                long since = 0;
                if (payload.startsWith("v3\n")) {
                    int end = payload.indexOf('\n', 3);
                    if (end < 0 || !payload.substring(3, end).matches("[0-9]{1,18}")) {
                        throw new IOException("Invalid import cursor");
                    }
                    since = Long.parseLong(payload.substring(3, end));
                    payload = CURSOR_VERSION + payload.substring(end + 1);
                }
                if (!payload.startsWith(CURSOR_VERSION)) {
                    GmailReadOnlyClient.checkedPageToken(payload);
                    // Legacy tokens came from maxResults=5. Start with a new 25-ID listing.
                    return Checkpoint.fresh();
                }
                String[] fields = payload.substring(CURSOR_VERSION.length()).split("\n", -1);
                String token = fields[0].isEmpty() ? null : GmailReadOnlyClient.checkedPageToken(fields[0]);
                if (fields.length > GmailAlertImporter.PAGE_SIZE + 1) throw new IOException("Invalid import cursor");
                var deferred = new HashSet<String>();
                for (int i = 1; i < fields.length; i++) {
                    if (!fields[i].matches("[0-9a-f]{64}") || !deferred.add(fields[i])) {
                        throw new IOException("Invalid import cursor");
                    }
                }
                // Replay with the new parser, including messages deferred by v1.
                return previous ? Checkpoint.fresh() : new Checkpoint(new Cursor(token, deferred), since);
            } catch (GmailReadOnlyClient.Failure e) {
                throw new IOException("Invalid import cursor");
            }
        } catch (NoSuchFileException e) {
            return Checkpoint.fresh();
        }
    }

    private static void saveCursor(Path cursor, String prefix, Cursor next, long since) throws IOException {
        if (next == null) {
            Files.deleteIfExists(cursor);
            return;
        }
        var contents = new StringBuilder(prefix).append("v3\n").append(since).append('\n');
        if (next.pageToken() != null) contents.append(next.pageToken());
        next.deferredIds().stream().sorted().forEach(id -> contents.append('\n').append(id));
        Path temporary = Files.createTempFile(cursor.getParent(), ".gmail-cursor-", ".tmp");
        try {
            Files.writeString(temporary, contents);
            Files.move(temporary, cursor, ATOMIC_MOVE, REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
