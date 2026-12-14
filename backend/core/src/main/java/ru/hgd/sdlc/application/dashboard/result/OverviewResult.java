package ru.hgd.sdlc.application.dashboard.result;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record OverviewResult(
        Metrics metrics,
        Health health,
        List<RecentRunItem> recentRuns,
        List<GateInboxItem> gateInbox
) {
    public record Metrics(
            long activeRuns,
            long waitingGates,
            long awaitingDecisionGates,
            long publishedFlows,
            long draftFlows,
            long auditEvents24h,
            long failedRuns24h,
            long medianGateWaitMinutes,
            long oldestAwaitingDecisionGateMinutes
    ) {
    }

    public record Health(
            String status,
            String reason,
            Instant observedAt
    ) {
    }

    public record RecentRunItem(
            UUID runId,
            String project,
            String flow,
            String status,
            Instant createdAt
    ) {
    }

    public record GateInboxItem(
            UUID gateId,
            UUID runId,
            String title,
            String gateKind,
            String status,
            String role,
            Instant openedAt
    ) {
    }
}
