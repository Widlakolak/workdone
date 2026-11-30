package com.workdone.backend.joboffer.analysis;

public record ScoreThresholds(double semantic, double instant, double digest, double archive) {

    public static final ScoreThresholds DEFAULTS = new ScoreThresholds(70, 90, 60, 40);
    public static final String VALIDATION_MESSAGE =
            "Podaj progi w punktach 0–100, np. 80 zamiast 0.8. Wymagane: instant > digest > archive.";

    public ScoreThresholds {
        if (!valid(semantic) || !valid(instant) || !valid(digest) || !valid(archive)
                || instant <= digest || digest <= archive) {
            throw new IllegalArgumentException(VALIDATION_MESSAGE);
        }
    }

    private static boolean valid(double score) {
        return Double.isFinite(score) && score <= 100 && (score == 0 || score >= 1);
    }
}
