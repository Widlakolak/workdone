package com.workdone.backend.joboffer.matching.semantic;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.workdone.backend.ai.embedding.LocalHashEmbeddingModel;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

public final class SemanticHashBenchmark {
    private static double cosine(float[] a, float[] b) {
        double product = 0, aa = 0, bb = 0;
        for (int i = 0; i < a.length; i++) {
            product += (double) a[i] * b[i];
            aa += (double) a[i] * a[i];
            bb += (double) b[i] * b[i];
        }
        return product / Math.sqrt(aa * bb);
    }

    public static void main(String[] args) throws Exception {
        var mapper = new ObjectMapper();
        var model = new LocalHashEmbeddingModel();
        var output = new LinkedHashMap<String, List<Double>>();
        try (var stream = SemanticHashBenchmark.class.getResourceAsStream("/matching/semantic-corpus-v1.json")) {
            for (var test : mapper.readTree(stream).path("cases")) {
                var query = model.embed(test.path("query").asText());
                var scores = new ArrayList<Double>();
                for (String label : List.of("relevant", "related", "unrelated"))
                    for (var input : test.path(label)) scores.add(cosine(query, model.embed(input.asText())));
                output.put(test.path("id").asText(), scores);
            }
        }
        var path = Path.of(args[0]);
        Files.createDirectories(path.getParent());
        mapper.writeValue(path.toFile(), output);
    }
}
