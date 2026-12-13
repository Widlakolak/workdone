package com.workdone.backend.joboffer.analysis;

import com.workdone.backend.ai.model.OfferAiProperties;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class AiExecutionPolicyTest {

    @Test
    void eachRunHasItsOwnAtomicAttemptLimit() throws Exception {
        var environment = new MockEnvironment();
        environment.setActiveProfiles("offer-ai-experiment");
        var policy = new AiExecutionPolicy(new OfferAiProperties(List.of(), "3", null, null, null, null), environment);
        var budget = policy.startRun();
        var start = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var results = IntStream.range(0, 64).mapToObj(index -> workers.submit(() -> {
                start.await();
                return budget.tryReserve();
            })).toList();
            start.countDown();
            int accepted = 0;
            for (var result : results) {
                if (result.get()) accepted++;
            }
            assertThat(accepted).isEqualTo(3);
            assertThat(budget.attempts()).isEqualTo(3);
            assertThat(policy.startRun().tryReserve()).isTrue();
            assertThat(budget.tryReserve()).isFalse();
        }
    }
}
