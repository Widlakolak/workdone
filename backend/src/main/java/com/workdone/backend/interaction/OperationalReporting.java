package com.workdone.backend.interaction;

import com.workdone.backend.ai.model.OfferAiDiagnostics;
import com.workdone.backend.common.util.ProviderErrorMetrics;
import com.workdone.backend.common.util.ProviderErrorType;
import com.workdone.backend.joboffer.notification.NotificationReporting;
import com.workdone.backend.joboffer.orchestration.IngestionMetrics;
import com.workdone.backend.joboffer.orchestration.OfferIngestionOrchestrator;
import com.workdone.backend.joboffer.orchestration.OfferIngestionOrchestrator.DigestReport;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;

@Service
@RequiredArgsConstructor
public class OperationalReporting {
    private final OfferIngestionOrchestrator ingestion;
    private final ProviderErrorMetrics providerErrors;
    private final NotificationReporting notifications;
    private final OfferAiDiagnostics ai;

    @Schema(name = "WorkDoneStatus")
    public record Report(IngestionMetrics.Report lastScan, DigestReport lastGlobalDigest,
                         Map<String, Map<ProviderErrorType, Long>> providerErrorsSinceRestart,
                         NotificationReporting.Report outbox, OfferAiDiagnostics.Overview ai) {}

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, timeout = 2)
    public Report snapshot() {
        return new Report(ingestion.lastReport(), ingestion.lastGlobalDigest(), providerErrors.snapshot(),
                notifications.snapshot(), ai.overview());
    }
}
