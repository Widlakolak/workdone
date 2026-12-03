package com.workdone.backend.profile.domain;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

public final class CandidateDocuments {
    public static final int PARSER_VERSION = 1;
    public static final int MAX_FILE_BYTES = 4 * 1024 * 1024;
    public static final int MAX_FILES = 16;
    public static final int MAX_CHARACTERS = 32_000;

    private CandidateDocuments() {}

    public enum Format {
        DOCX, PDF, TXT, MARKDOWN;

        public static Format fromName(String name) {
            int dot = name.lastIndexOf('.');
            if (dot < 0) return null;
            return switch (name.substring(dot + 1).toLowerCase(Locale.ROOT)) {
                case "docx" -> DOCX;
                case "pdf" -> PDF;
                case "txt" -> TXT;
                case "md", "markdown" -> MARKDOWN;
                default -> null;
            };
        }
    }
    public enum DocumentType { CV, EMPLOYMENT, PROJECT, EDUCATION, CERTIFICATE, UNKNOWN }
    public enum ExtractionState { EXTRACTED, REVIEW_REQUIRED, FAILED, LIMITED }
    public enum SourceState { AVAILABLE, UNAVAILABLE, DEFERRED, LIMITED }

    public record Key(String sha256, Format format) {}

    public record Extraction(DocumentType type, ExtractionState state, List<CandidateFact> proposals) {
        public Extraction { proposals = List.copyOf(proposals); }
    }

    public record Observation(String relativeRef, SourceState state, Key key, int byteCount, Extraction extraction) {}

    public record Revision(UUID id, UUID documentId, String contentSha256, int byteCount, Instant detectedAt, Format format,
                           DocumentType documentType, ExtractionState extractionState, int parserVersion, String firstRelativeRef) {}

    public record Source(String relativeRef, SourceState state, Instant detectedAt, Revision revision) {}

    public record ScanResult(int discovered, int changed, int extracted, int reviewRequired, int failed) {}
}
