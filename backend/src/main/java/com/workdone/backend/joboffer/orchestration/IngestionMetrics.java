package com.workdone.backend.joboffer.orchestration;

import lombok.Data;

@Data
public class IngestionMetrics {
    int totalFetched = 0;
    int alreadyExists = 0;
    int failedMustHave = 0;
    int processedPreAI = 0;
    int writeFailures = 0;
    int aiAttempts = 0;
    int aiSuccesses = 0;
    int aiFailures = 0;
    int localOnly = 0;
    int aiSkips = 0;
    int instantFound = 0;

    @Override
    public String toString() {
        return String.format(
                "\n📊 --- LEJEK INGESTII ---" +
                        "\n📥 Pobrano: %d" +
                        "\n⏭️ Już istniejące: %d" +
                        "\n❌ Odrzucone (Must-Have): %d" +
                        "\n⚙️ Do procesowania: %d" +
                        "\nBłędy zapisu: %d" +
                        "\nAI: %d prób, %d ocen ofert, %d niepowodzeń, %d pominięć, %d tylko lokalnie" +
                        "\n🏆 INSTANT: %d",
                totalFetched, alreadyExists, failedMustHave, processedPreAI, writeFailures,
                aiAttempts, aiSuccesses, aiFailures, aiSkips, localOnly, instantFound
        );
    }
}
