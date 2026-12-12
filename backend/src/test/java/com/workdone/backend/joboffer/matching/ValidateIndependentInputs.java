package com.workdone.backend.joboffer.matching;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static com.workdone.backend.joboffer.matching.OfflineRealInputs.*;

public final class ValidateIndependentInputs {
    public static void main(String[] args) {
        ((LoggerContext) LoggerFactory.getILoggerFactory()).getLogger(Logger.ROOT_LOGGER_NAME).setLevel(Level.OFF);
        try {
            check(Path.of(System.getenv("WORKDONE_VALIDATION_DIRECTORY")), Path.of(".."));
        } catch (IOException | RuntimeException e) {
            System.err.println("INVALID_INDEPENDENT_INPUTS");
            System.exit(2);
        }
    }

    static void check(Path directory, Path checkout) throws IOException {
        for (String file : List.of("context-approved.json", "context-enriched-approved.json")) {
            var context = context(directory.resolve(file), checkout).assessmentContext();
            var entries = observations(directory.resolve("observations-approved.json"), checkout, context.evaluatedAt());
            if (entries.stream().anyMatch(e -> e.acquisition() != Acquisition.INDEPENDENT
                    || e.offer().observedAt() == null || e.offer().description() == null || e.offer().description().isBlank())) {
                throw new IllegalArgumentException();
            }
        }
    }

    private ValidateIndependentInputs() {}
}
