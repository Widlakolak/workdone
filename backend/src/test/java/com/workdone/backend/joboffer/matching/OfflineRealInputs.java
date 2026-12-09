package com.workdone.backend.joboffer.matching;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.common.model.Opportunity;
import com.workdone.backend.common.model.SourceMetadata;
import com.workdone.backend.configuration.ConfigurationStore;
import com.workdone.backend.configuration.SearchProfile;
import com.workdone.backend.configuration.SettingsSnapshot.MatchingMode;
import com.workdone.backend.profile.domain.CandidateReview;
import com.workdone.backend.profile.storage.CandidateStore;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

import static com.workdone.backend.joboffer.matching.OfflineMatchingCorpus.*;

final class OfflineRealInputs {
    private static final int MAX_BYTES = 8 * 1024 * 1024;
    private static final JsonMapper INPUT = JSON.rebuild().addModule(new JavaTimeModule())
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES).build();

    enum Selection { ACTIVE_STRUCTURED, SAVED_STRUCTURED, LOCAL_STRUCTURED }
    enum Stratum { JAVA_BACKEND_FULL_STACK, AI_AUTOMATION_INTEGRATION, SUPPORT_QA_PROJECT_SUPPORT, FREELANCE, PROBLEMATIC, OTHER }
    enum Acquisition { STORED, INDEPENDENT }
    enum Subset { ALL, CALIBRATION, HOLDOUT }

    record ActiveConfiguration(int revision, long activationVersion, MatchingMode mode) {}

    record ContextFile(String schema, boolean approvedContext, Instant evaluatedAt, Selection selection,
                       ActiveConfiguration activeConfiguration, ConfigurationStore.Revision configuration,
                       List<SearchProfile.Revision> profiles, CandidateStore.Version candidate, Long candidateActivationVersion) {
        AssessmentEngine.Context assessmentContext() {
            require("real-matching-context-v1".equals(schema) && approvedContext && evaluatedAt != null && selection != null
                    && activeConfiguration != null && activeConfiguration.revision() > 0
                    && activeConfiguration.activationVersion() > 0 && activeConfiguration.mode() != null
                    && configuration != null && configuration.revision() > 0 && configuration.createdAt() != null
                    && !configuration.createdAt().isAfter(evaluatedAt) && configuration.configuration() != null
                    && profiles != null && profiles.size() == SearchProfile.Key.values().length
                    && candidate != null && candidate.version() > 0 && candidate.schemaVersion() == CandidateReview.SCHEMA_VERSION
                    && candidate.representationVersion() > 0 && candidate.createdAt() != null && !candidate.createdAt().isAfter(evaluatedAt)
                    && candidate.entries() != null && !candidate.entries().isEmpty()
                    && candidate.entries().size() <= CandidateReview.MAX_ENTRIES
                    && (candidateActivationVersion == null || candidateActivationVersion > 0));
            require(candidate.entries().stream().allMatch(entry -> entry != null && entry.decision() == CandidateReview.Decision.ACCEPTED)
                    && CandidateReview.approved(candidate.entries()).equals(CandidateReview.normalize(candidate.entries())));
            var selected = configuration.configuration();
            require(selected.settings().effectiveMatchingMode() == MatchingMode.STRUCTURED_V1);
            if (selection == Selection.ACTIVE_STRUCTURED) {
                require(activeConfiguration.revision() == configuration.revision()
                        && activeConfiguration.mode() == MatchingMode.STRUCTURED_V1);
            } else if (selection == Selection.SAVED_STRUCTURED && activeConfiguration.revision() == configuration.revision()) {
                require(activeConfiguration.mode() == MatchingMode.STRUCTURED_V1);
            }
            var keys = new HashSet<SearchProfile.Key>();
            for (var profile : profiles) {
                require(profile != null && profile.key() != null && profile.id() != null && profile.settings() != null
                        && profile.createdAt() != null && !profile.createdAt().isAfter(evaluatedAt)
                        && keys.add(profile.key()) && Objects.equals(selected.profiles().get(profile.key()), profile.revision()));
            }
            var effective = profiles.stream().sorted(Comparator.comparing(SearchProfile.Revision::key))
                    .filter(profile -> profile.settings().enabled())
                    .map(profile -> new AssessmentEngine.Profile(profile, profile.effective(selected.settings()))).toList();
            require(!effective.isEmpty());
            for (var profile : effective) {
                var policy = profile.settings().preferences();
                require(policy.location() != null && policy.location().workModes() != null
                        && !policy.location().workModes().isEmpty() && policy.remuneration() != null);
            }
            Long activation = selection == Selection.ACTIVE_STRUCTURED ? activeConfiguration.activationVersion() : null;
            return new AssessmentEngine.Context(configuration.revision(), activation, candidate,
                    candidateActivationVersion, evaluatedAt, effective, null);
        }
    }

    record Observations(String schema, boolean approvedAnonymized, boolean approvedLabels, List<Observation> entries) {}
    record Observation(String id, Language language, Stratum stratum, Completeness completeness, Labels labels,
                       Acquisition acquisition, List<String> historicalQueryRefs, String duplicateGroup, Offer offer) {}
    record Offer(String title, String description, String location, String salary, Map<String, String> rawSalary,
                 List<String> techStack, Instant publishedAt, String sourceDate, Instant observedAt,
                 JobOfferRecord.Provenance provenance, SourceMetadata sourceMetadata) {
        JobOfferRecord toOffer(String sampleId) {
            return JobOfferRecord.builder().id(sampleId).title(title).rawDescription(description).location(location)
                    .salaryRange(salary).rawSalary(rawSalary).techStack(techStack).publishedAt(publishedAt)
                    .sourceDate(sourceDate).sourceMetadata(sourceMetadata).provenance(provenance).build();
        }
    }

    static ContextFile context(Path path, Path checkout) throws IOException {
        return read(path, checkout, ContextFile.class);
    }

    static List<Observation> observations(Path path, Path checkout, Instant evaluatedAt) throws IOException {
        return validate(read(path, checkout, Observations.class), evaluatedAt);
    }

    static List<Observation> validate(Observations input, Instant evaluatedAt) {
        require(input != null && "real-matching-observations-v1".equals(input.schema())
                && input.approvedAnonymized() && input.approvedLabels()
                && input.entries() != null && !input.entries().isEmpty() && input.entries().size() <= 150);
        var ids = new HashSet<String>();
        var content = new HashSet<List<String>>();
        for (var entry : input.entries()) {
            require(entry != null && entry.id() != null && entry.id().matches("obs-[0-9]{4}") && ids.add(entry.id())
                    && entry.language() != null && entry.stratum() != null && entry.completeness() != null
                    && entry.labels() != null && entry.acquisition() != null
                    && (entry.duplicateGroup() == null || entry.duplicateGroup().matches("group-[0-9]{4}"))
                    && entry.offer() != null);
            var offer = entry.offer();
            require(offer.title() != null && !offer.title().isBlank() && offer.title().length() <= 500
                    && (offer.description() == null || offer.description().length() <= 100_000)
                    && (offer.observedAt() == null || !offer.observedAt().isAfter(evaluatedAt))
                    && (entry.acquisition() != Acquisition.STORED || offer.provenance() != null)
                    && (entry.acquisition() != Acquisition.INDEPENDENT || offer.provenance() == null));
            require(content.add(List.of(normalized(offer.title()), normalized(offer.description()),
                    normalized(offer.location()))));
            var queries = entry.historicalQueryRefs();
            if (queries != null) {
                require(entry.acquisition() == Acquisition.STORED && offer.provenance() == JobOfferRecord.Provenance.PROVIDER
                        && !queries.isEmpty() && queries.size() <= 32 && new HashSet<>(queries).size() == queries.size()
                        && queries.stream().allMatch(q -> q != null && q.matches("qry-[0-9]{4}")));
            }
            var metadata = offer.sourceMetadata();
            if (metadata != null) {
                var employer = metadata.employerPosting();
                var opportunity = metadata.opportunity();
                require(employer == null || employer.boardKey() == null && employer.identityNamespace() == null);
                require(opportunity == null || opportunity.project() == null || opportunity.project().statusId() == null);
            }
        }
        return input.entries().stream().sorted(Comparator.comparing(Observation::id)).toList();
    }

    static Map<String, Subset> split(List<Observation> entries) {
        var groups = entries.stream().collect(Collectors.groupingBy(e -> e.duplicateGroup() == null ? e.id() : e.duplicateGroup()));
        var strata = new EnumMap<Stratum, List<String>>(Stratum.class);
        // Use the lowest sample ID to assign a group that crosses strata.
        groups.forEach((group, members) -> strata.computeIfAbsent(members.stream().min(Comparator.comparing(Observation::id))
                .orElseThrow().stratum(), ignored -> new ArrayList<>()).add(group));
        var holdout = new HashSet<String>();
        for (var stratum : strata.values()) {
            stratum.sort(Comparator.comparing(OfflineRealInputs::splitHash).thenComparing(Comparator.naturalOrder()));
            int size = stratum.size();
            int quota = size < 2 ? 0 : Math.max(1, (int) Math.round(size * .30));
            holdout.addAll(stratum.subList(0, quota));
        }
        return entries.stream().collect(Collectors.toMap(Observation::id,
                e -> holdout.contains(e.duplicateGroup() == null ? e.id() : e.duplicateGroup()) ? Subset.HOLDOUT : Subset.CALIBRATION));
    }

    private static String splitHash(String group) {
        try {
            var bytes = ("workdone-05d3-split-v1:" + group).getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String normalized(String text) {
        return text == null ? "" : Normalizer.normalize(text, Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT).replaceAll("(?U)\\s+", " ").strip();
    }

    static Path externalOutput(Path path, Path checkout) throws IOException {
        var absolute = path.toAbsolutePath().normalize();
        var output = absolute.getParent().toRealPath().resolve(absolute.getFileName());
        require(!output.startsWith(checkout.toRealPath()));
        return output;
    }

    private static <T> T read(Path path, Path checkout, Class<T> target) throws IOException {
        var resolved = path.toRealPath();
        require(!resolved.startsWith(checkout.toRealPath()) && Files.isRegularFile(resolved));
        try (var stream = Files.newInputStream(resolved)) {
            var bytes = stream.readNBytes(MAX_BYTES + 1);
            require(bytes.length <= MAX_BYTES);
            T value = INPUT.readValue(bytes, target);
            require(value != null);
            return value;
        }
    }

    private static void require(boolean valid) {
        if (!valid) throw new IllegalArgumentException("INVALID_REAL_MATCHING_INPUT");
    }

    private OfflineRealInputs() {}
}
