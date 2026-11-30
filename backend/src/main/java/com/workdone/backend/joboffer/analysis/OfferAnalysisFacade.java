package com.workdone.backend.joboffer.analysis;

import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.joboffer.notification.DiscordNotifier;
import com.workdone.backend.ai.storage.AiAnalysisCacheStore;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Optional;

@Slf4j
@Service
@RequiredArgsConstructor
public class OfferAnalysisFacade {

    private final Optional<OfferScoringService> scoringService;
    private final DiscordNotifier discordNotifier;
    private final AiExecutionPolicy aiPolicy;
    private final AiAnalysisCacheStore aiCache;

    public enum AnalysisSource { AI, CACHE, SKIPPED }
    public record AnalysisResponse(Double score, AnalysisSource source) {}

    public AnalysisResponse performDeepAnalysis(JobOfferRecord offer, double semanticScore) {
        if (scoringService.isEmpty()) {
            return new AnalysisResponse(null, AnalysisSource.SKIPPED);
        }

        // 1. DB Cache Lookup - trwała pamięć
        var cached = aiCache.get(offer.fingerprint());
        if (cached.isPresent()) {
            log.info("🎯 [DB CACHE HIT] {} -> {}%", offer.title(), cached.get().score());
            return new AnalysisResponse(cached.get().score(), AnalysisSource.CACHE);
        }

        // 2. Budget & Policy Check
        if (!aiPolicy.canExecute(semanticScore)) {
            log.info("⏭️ [SKIP AI] {} (Semantyka: {}%, Pozostały budżet: {})",
                    offer.title(), String.format("%.1f", semanticScore), aiPolicy.getRemainingBudget());
            return new AnalysisResponse(null, AnalysisSource.SKIPPED);
        }

        log.info("🧠 [AI START] Analiza deep dla: {} (Dopasowanie: {}%)", offer.title(), String.format("%.1f", semanticScore));

        try {
            var result = scoringService.orElseThrow().score(offer);
            if (result != null) {
                // Zapisujemy do DB, żeby nigdy więcej nie pytać o ten fingerprint
                aiCache.put(offer.fingerprint(), result.score(), result.reasoning(), "MultiModel-Aggregator");
                aiPolicy.recordExecution();
                log.info("✅ [AI SUCCESS] Wynik: {} dla {}", result.score(), offer.title());
                return new AnalysisResponse(result.score(), AnalysisSource.AI);
            }
        } catch (Exception e) {
            String error = "Offer analysis failed (" + e.getClass().getSimpleName() + ")";
            log.warn(error);
            discordNotifier.sendAiAlert(error);
        }

        return new AnalysisResponse(null, AnalysisSource.SKIPPED);
    }
}