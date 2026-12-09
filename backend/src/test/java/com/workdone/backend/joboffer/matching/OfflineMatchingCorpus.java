package com.workdone.backend.joboffer.matching;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.model.Opportunity;
import com.workdone.backend.common.model.SourceMetadata;
import com.workdone.backend.joboffer.ingestion.SearchContext;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;

final class OfflineMatchingCorpus {
    static final String SCHEMA = "matching-quality-v1";
    private static final int MAX_BYTES = 1_000_000;
    static final JsonMapper JSON = JsonMapper.builder()
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
            .build();

    enum Language { PL, EN }
    enum Kind { EMPLOYMENT, FREELANCE_PROJECT }
    enum Role { JAVA, ALTERNATIVE, FREELANCE }
    enum Completeness { COMPLETE, PARTIAL }
    enum EligibilityLabel { ELIGIBLE, INELIGIBLE, REVIEW }
    enum Usefulness { RELEVANT, IRRELEVANT, REVIEW }
    enum Reason {
        CORE_MATCH, ROLE_TRANSFER, PROJECT_MATCH, GEO_OUTSIDE, OFFICE_LIMIT, MISSING_DETAILS, SCOPE_CONFLICT,
        CONTRACT_MISMATCH, PAY_BELOW_MINIMUM, PAY_CROSSES_MINIMUM, FX_UNAVAILABLE, REQUIRED_SKILL_UNVERIFIED,
        PROJECT_EXPERIENCE, COMMERCIAL_EXPERIENCE_MISSING, LANGUAGE_MISMATCH, ROLE_MISMATCH, PREFERENCE_MISMATCH,
        PROJECT_SCOPE_MISMATCH, LISTING_UNAVAILABLE, OTHER, INSUFFICIENT_EVIDENCE
    }

    enum Query {
        JAVA("java"), INTEGRATION("integration"), QA("tester"), PROJECT("project"), AI("evaluation");

        final String keyword;
        Query(String keyword) { this.keyword = keyword; }
    }

    record Labels(EligibilityLabel eligibility, Usefulness usefulness, Reason reason) {
        Labels {
            require(eligibility != null && usefulness != null && reason != null);
        }

        boolean relevant() { return eligibility == EligibilityLabel.ELIGIBLE && usefulness == Usefulness.RELEVANT; }
        boolean needsReview() { return eligibility == EligibilityLabel.REVIEW || usefulness == Usefulness.REVIEW; }
        boolean judged() {
            return eligibility == EligibilityLabel.INELIGIBLE || usefulness == Usefulness.IRRELEVANT || relevant();
        }
    }

    record Entry(String id, Language language, Kind kind, Role role, Completeness completeness, Labels labels,
                 String title, String body, String scope, String location, String mode, String contract, String salary,
                 List<Query> queryHits) {
        Entry {
            require(language != null && kind != null && role != null && completeness != null && labels != null);
            require(id != null && id.length() <= 48 && title != null && bounded(title, 240) && !title.isBlank() && bounded(body, 4_000)
                    && bounded(scope, 160) && bounded(location, 160) && bounded(mode, 24) && bounded(contract, 40)
                    && bounded(salary, 240) && queryHits != null);
            queryHits = List.copyOf(queryHits);
        }

        JobOfferRecord offer() {
            var opportunity = new Opportunity(Opportunity.Type.valueOf(kind.name()),
                    Opportunity.Origin.OWNER_DECLARED, null);
            var metadata = new SourceMetadata(scope, null, mode, contract == null ? null : List.of(contract),
                    null, null, null, null, null, opportunity);
            return JobOfferRecord.builder().id(id).title(title).rawDescription(body).location(location)
                    .sourceMetadata(metadata).salaryRange(salary).provenance(JobOfferRecord.Provenance.PROVIDER).build();
        }

        boolean matches(SearchContext search) {
            boolean employment = kind == Kind.EMPLOYMENT;
            return switch (search.target()) {
                case LEGACY, EMPLOYMENT -> employment && hits(search);
                case FREELANCE -> !employment && hits(search);
                case BOTH -> hits(search);
            };
        }

        private boolean hits(SearchContext search) {
            return (!search.remoteOnly() || "REMOTE".equals(mode))
                    && queryHits.stream().anyMatch(query -> search.keywords().contains(query.keyword));
        }
    }

    record Corpus(String schema, boolean approvedAnonymized, List<Entry> entries) {}

    static List<Entry> fixture() throws IOException {
        try (var stream = OfflineMatchingCorpus.class.getResourceAsStream("/matching/quality-v1.json")) {
            return parse(stream.readNBytes(MAX_BYTES + 1), false);
        }
    }

    static List<Entry> local(Path file, Path checkout) throws IOException {
        Path resolved = file.toRealPath();
        require(!resolved.startsWith(checkout.toRealPath()) && Files.isRegularFile(resolved));
        try (var stream = Files.newInputStream(resolved)) {
            return parse(stream.readNBytes(MAX_BYTES + 1), true);
        }
    }

    static List<Entry> parse(byte[] bytes, boolean local) throws IOException {
        require(bytes.length <= MAX_BYTES);
        var corpus = JSON.readValue(bytes, Corpus.class);
        require(corpus != null && SCHEMA.equals(corpus.schema()) && corpus.entries() != null
                && (!local || corpus.approvedAnonymized()) && corpus.entries().size() <= 500);
        var ids = new HashSet<String>();
        for (var entry : corpus.entries()) {
            require(entry != null && entry.id() != null && entry.id().matches(local ? "obs-[0-9]{4}" : "syn-[a-z0-9-]{1,40}")
                    && ids.add(entry.id()));
        }
        return List.copyOf(corpus.entries());
    }

    private static boolean bounded(String value, int limit) { return value == null || value.length() <= limit; }

    private static void require(boolean valid) {
        if (!valid) throw new IllegalArgumentException("INVALID_CORPUS");
    }

    private OfflineMatchingCorpus() {}
}
