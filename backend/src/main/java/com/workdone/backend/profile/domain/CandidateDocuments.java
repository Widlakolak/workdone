package com.workdone.backend.profile.domain;

import com.workdone.backend.joboffer.matching.MatchingVocabulary;
import com.workdone.backend.joboffer.matching.MatchingVocabulary.Role;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

public final class CandidateDocuments {
    public static final int PARSER_VERSION = 3;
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
    public enum Classification { CV, OTHER }

    public enum TextLanguage {
        PL, EN, UNKNOWN;

        private static final Pattern POLISH = Pattern.compile(
                "\\b(?:oraz|jezyk|wymagania|obowiazki|doswiadczeni\\p{L}*|umiejetnosci|wyksztalcenie|mile widziane|oferujemy|nasze|stanowisk\\p{L}*|praca|szukamy|z naszej)\\b");
        private static final Pattern ENGLISH = Pattern.compile(
                "\\b(?:the|with|your|you will|requirements|responsibilities|experience|skills|education|preferred|we are|what we offer|nice to have)\\b");

        public static TextLanguage detect(String text) {
            String folded = MatchingVocabulary.fold(text);
            long pl = POLISH.matcher(folded).results().limit(100).count();
            long en = ENGLISH.matcher(folded).results().limit(100).count();
            if (pl >= 2 && pl >= en * 2) return PL;
            if (en >= 2 && en >= pl * 2) return EN;
            return UNKNOWN;
        }
    }

    public record ApplicationMetadata(TextLanguage language, List<Role> focus) {
        public ApplicationMetadata { focus = List.copyOf(focus); }
    }

    public enum Diagnostic {
        FACTS_RECOGNIZED, NO_RECOGNIZED_FACTS, PARTIAL_EXTRACTION, UNRECOGNIZED_SECTIONS,
        NO_EXTRACTABLE_TEXT, UNSUPPORTED_LAYOUT, MALFORMED_DOCUMENT, CACHED_REVISION,
        SOURCE_NOT_READY, FILE_SIZE, SCAN_BYTES, SCAN_TIME, SCAN_TEXT,
        ZIP_ENTRIES, ZIP_EXPANSION, PDF_PAGES, PDF_ENCRYPTED, OUTPUT_LIMIT, PROPOSAL_LIMIT,
        WORKER_TIMEOUT, WORKER_MEMORY, WORKER_DIRECT_MEMORY, WORKER_UNAVAILABLE
    }

    public record Key(String sha256, Format format) {}

    public record Extraction(DocumentType type, ExtractionState state, List<CandidateFact> proposals,
                             List<Diagnostic> diagnostics, ApplicationMetadata application) {
        public Extraction {
            proposals = List.copyOf(proposals);
            diagnostics = List.copyOf(diagnostics);
        }

        public Extraction(DocumentType type, ExtractionState state, List<CandidateFact> proposals) {
            this(type, state, proposals, List.of());
        }

        public Extraction(DocumentType type, ExtractionState state, List<CandidateFact> proposals,
                          List<Diagnostic> diagnostics) {
            this(type, state, proposals, diagnostics, null);
        }
    }

    public record Observation(String relativeRef, SourceState state, Key key, int byteCount, Extraction extraction, Diagnostic diagnostic) {
        public Observation(String relativeRef, SourceState state, Key key, int byteCount, Extraction extraction) {
            this(relativeRef, state, key, byteCount, extraction, null);
        }
    }

    public record Revision(UUID id, UUID documentId, String contentSha256, int byteCount, Instant detectedAt, Format format,
                           DocumentType documentType, ExtractionState extractionState, int parserVersion, String firstRelativeRef) {}

    public record Source(String relativeRef, SourceState state, Instant detectedAt, Revision revision) {}

    public record ApplicationDocument(String relativeRef, Revision revision, ApplicationMetadata metadata,
                                      Classification confirmation, List<CandidateFact> proposals) {
        public ApplicationDocument { proposals = List.copyOf(proposals); }

        public boolean needsClassification() {
            return confirmation == null && (metadata == null || revision.documentType() == DocumentType.UNKNOWN);
        }

        public boolean isCv() {
            return metadata != null && (confirmation == Classification.CV
                    || confirmation == null && revision.documentType() == DocumentType.CV);
        }
    }

    public record DocumentSummary(String relativeRef, Format format, SourceState sourceState, UUID revisionId,
                                  ExtractionState extractionState, int proposedFacts, List<Diagnostic> diagnostics) {}

    public record ScanResult(int discovered, int changed, int extracted, int reviewRequired, int failed,
                             int omittedDraftEntries, int omittedEvidence, List<DocumentSummary> documents) {}
}
