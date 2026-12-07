package com.workdone.backend.joboffer.matching.semantic;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

public record EmbeddingIdentity(String modelId, String representationVersion, String upstreamModel,
                                String conversionRepository, String revision, String modelSha256,
                                String quantization, int dimensions, String pooling, int maxTokens,
                                String textNormalization, String manifestSha256, String tokenizerSha256) {
    public static final String MODEL = "multilingual-e5-small-int8-v1";
    public static final String REPRESENTATION = "e5-mean-l2-128-v1";
    public static final int DIMENSIONS = 384;
    public static final int MAX_TOKENS = 128;

    static boolean digest(String value) {
        return value != null && value.matches("[0-9a-f]{64}");
    }

    public EmbeddingIdentity {
        if (!MODEL.equals(modelId) || !REPRESENTATION.equals(representationVersion)
                || !"intfloat/multilingual-e5-small".equals(upstreamModel)
                || !"Xenova/multilingual-e5-small".equals(conversionRepository)
                || !"761b726dd34fb83930e26aab4e9ac3899aa1fa78".equals(revision)
                || !"f80102d3f2a1229f387d3c81909990d8945513e347b0eab049f7de3c6f98c193".equals(modelSha256)
                || !"ONNX_INT8".equals(quantization) || dimensions != DIMENSIONS || maxTokens != MAX_TOKENS
                || !"attention-mask-mean-l2".equals(pooling) || !"nfc-whitespace-v1".equals(textNormalization)
                || !digest(manifestSha256) || !digest(tokenizerSha256)) throw new IllegalArgumentException("Invalid embedding identity");
    }

    public String key() {
        return sha256(String.join("\n", modelId, representationVersion, upstreamModel, conversionRepository, revision,
                modelSha256, quantization, Integer.toString(dimensions), pooling, Integer.toString(maxTokens),
                textNormalization, manifestSha256, tokenizerSha256));
    }

    static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
