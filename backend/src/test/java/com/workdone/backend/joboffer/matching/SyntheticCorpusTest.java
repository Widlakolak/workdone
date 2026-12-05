package com.workdone.backend.joboffer.matching;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.workdone.backend.common.model.Opportunity;
import com.workdone.backend.common.model.SourceMetadata;
import com.workdone.backend.configuration.Preferences;
import com.workdone.backend.configuration.SearchProfile;
import com.workdone.backend.joboffer.eligibility.RemunerationParser;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

import static com.workdone.backend.joboffer.matching.AssessmentEngineTest.*;
import static org.assertj.core.api.Assertions.assertThat;

class SyntheticCorpusTest {
    @TestFactory
    Stream<DynamicTest> exercisesPairedOffersAndDifficultNegatives() throws IOException {
        var corpus = new ObjectMapper().readTree(getClass().getResourceAsStream("/matching/corpus-v1.json"));
        assertThat(corpus.path("version").asText()).isEqualTo("structured-corpus-v1");
        return StreamSupport.stream(corpus.path("fixtures").spliterator(), false)
                .map(item -> DynamicTest.dynamicTest(item.path("id").asText(), () -> verify(item)));
    }

    private static void verify(JsonNode item) {
        String kind = item.path("kind").asText();
        String mode = kind.equals("hybrid") ? "HYBRID" : "REMOTE";
        String scope = item.path("scope").asText("Poland");
        boolean freelance = kind.equals("freelance") || kind.equals("restricted");
        var project = kind.equals("restricted") ? new Opportunity.Project(null, null, null, null, null, null,
                Opportunity.Availability.OPEN, null, null, null, true, false, true) : null;
        var opportunity = new Opportunity(freelance ? Opportunity.Type.FREELANCE_PROJECT : Opportunity.Type.EMPLOYMENT,
                kind.equals("restricted") ? Opportunity.Origin.MARKETPLACE_CLASSIFIED : Opportunity.Origin.OWNER_DECLARED, project);
        var offer = job(item.path("title").asText(), item.path("body").asText())
                .withSourceMetadata(new SourceMetadata(scope, null, mode, List.of(freelance ? "FREELANCE" : "B2B"),
                        null, null, null, null, null, opportunity))
                .withSalaryRange(item.path("salary").textValue());
        var profiles = Arrays.stream(SearchProfile.Key.values()).filter(key -> key != SearchProfile.Key.OTHER_INCOME)
                .map(key -> kind.equals("hybrid") ? hybrid(key) : profile(key, true, Preferences.Priority.MAIN, List.of(), null, null))
                .toList();
        var result = new AssessmentEngine().evaluate(offer, context(profiles, candidate()));
        assertThat(result.requirements().roles()).extracting(Enum::name).containsExactlyElementsOf(strings(item.path("roles")));
        assertThat(result.requirements().skills().stream().flatMap(req -> req.alternatives().stream()).distinct().toList())
                .containsExactlyInAnyOrderElementsOf(strings(item.path("skills")));
        assertThat(result.assessments()).extracting(value -> value.profile().name())
                .containsExactlyInAnyOrderElementsOf(strings(item.path("profiles")));
        if (item.has("period")) assertThat(RemunerationParser.parse(offer).alternatives()).anyMatch(range ->
                range.period() != null && range.period().name().equals(item.path("period").asText()));
        if (result.assessments().isEmpty()) {
            assertThat(result.status().name()).isEqualTo(item.path("eligibility").asText());
            assertThat(item.path("qualification").asText()).isEqualTo("NOT_EVALUATED");
        }
        for (var assessment : result.assessments()) {
            assertThat(assessment.eligibility().name()).isEqualTo(item.path("eligibility").asText());
            assertThat(assessment.restrictions().instant()).isEqualTo(item.path("allowsInstant").asBoolean());
            if (item.has("reason")) assertThat(assessment.findings()).anyMatch(f -> f.reason().name().equals(item.path("reason").asText()));
            if (item.path("matchingRange").isArray()) {
                var range = item.path("matchingRange");
                assertThat(assessment.matchingScore()).isBetween(range.get(0).asDouble(), range.get(1).asDouble());
                assertThat(assessment.qualification().findings()).anyMatch(f -> f.reason().equals(item.path("qualification").asText()));
            } else assertThat(assessment.matchingScore()).isNull();
        }
    }

    private static AssessmentEngine.Profile hybrid(SearchProfile.Key key) {
        var original = profile(key, true, Preferences.Priority.MAIN, List.of(), null, null);
        var settings = original.settings();
        var location = new Preferences.Location(List.of(Preferences.WorkMode.HYBRID), List.of("PL"), List.of("PL"), null,
                List.of(new Preferences.City("Warsaw", "PL", List.of(Preferences.WorkMode.HYBRID), 1, false)), 1,
                null, null, null, null, null, "PL", null);
        var hybrid = new SearchProfile.Settings(1, settings.displayName(), true, settings.priority(), settings.roles(),
                settings.criteria(), new Preferences(location, null, null, null));
        return new AssessmentEngine.Profile(original.revision(), hybrid);
    }

    private static List<String> strings(JsonNode array) {
        return StreamSupport.stream(array.spliterator(), false).map(JsonNode::asText).toList();
    }
}
