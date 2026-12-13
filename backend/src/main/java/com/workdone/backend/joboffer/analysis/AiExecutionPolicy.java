package com.workdone.backend.joboffer.analysis;

import com.workdone.backend.ai.model.OfferAiProperties;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicInteger;

@Component
public class AiExecutionPolicy {

    private final int maxAttempts;

    public AiExecutionPolicy(OfferAiProperties properties, Environment environment) {
        this.maxAttempts = environment.matchesProfiles("offer-ai-experiment")
                ? parseLimit(properties.maxAttempts()) : 0;
    }

    private static int parseLimit(String configured) {
        try {
            int value = Integer.parseInt(configured);
            return value >= 1 && value <= 10 ? value : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    public int maxAttempts() {
        return maxAttempts;
    }

    public enum ScanType { AUTOMATIC, MANUAL }

    public RunBudget startRun() {
        return new RunBudget(maxAttempts, false);
    }

    public RunBudget startManualRun() {
        return new RunBudget(maxAttempts, true);
    }

    public static final class RunBudget {
        private final AtomicInteger used = new AtomicInteger();
        private final int limit;

        private final boolean manual;

        public boolean manual() {
            return manual;
        }

        private RunBudget(int limit, boolean manual) {
            this.manual = manual;
            this.limit = limit;
        }

        public boolean enabled() {
            return limit > 0;
        }

        public boolean exhausted() {
            return used.get() >= limit;
        }

        public boolean tryReserve() {
            return used.getAndUpdate(current -> current < limit ? current + 1 : current) < limit;
        }

        public int attempts() {
            return used.get();
        }
    }
}
