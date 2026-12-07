package com.workdone.backend.joboffer.matching.semantic;

import java.util.Objects;

public record Embedding(EmbeddingIdentity identity, Purpose purpose, int tokenCount, boolean truncated, float[] vector) {
    public enum Purpose { QUERY, PASSAGE }

    public Embedding {
        Objects.requireNonNull(identity);
        Objects.requireNonNull(purpose);
        if (tokenCount < 1 || tokenCount > identity.maxTokens() || truncated && tokenCount != identity.maxTokens()
                || vector.length != identity.dimensions()) throw new IllegalArgumentException("Invalid embedding shape");
        vector = vector.clone();
        if (Math.abs(dot(vector, vector) - 1) > 0.002) throw new IllegalArgumentException("Invalid embedding norm");
    }

    @Override public float[] vector() { return vector.clone(); }

    public double cosine(Embedding other) {
        if (!identity.equals(other.identity) || purpose != other.purpose)
            throw new IllegalArgumentException("Incompatible embeddings");
        double cosine = dot(vector, other.vector) / Math.sqrt(dot(vector, vector) * dot(other.vector, other.vector));
        return Math.clamp(cosine, -1.0, 1.0);
    }

    private static double dot(float[] a, float[] b) {
        double sum = 0;
        for (int i = 0; i < a.length; i++) {
            if (!Float.isFinite(a[i]) || !Float.isFinite(b[i])) throw new IllegalArgumentException("Invalid vector value");
            sum += (double) a[i] * b[i];
        }
        return sum;
    }
}
