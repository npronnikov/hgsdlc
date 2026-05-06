package ru.hgd.sdlc.adapters.rest.dashboard;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.dashboard.OverviewService;

@Component
public class OverviewRestMapper {
    public OverviewController.OverviewResponse toOverviewResponse(OverviewService.OverviewData data) {
        return new OverviewController.OverviewResponse(
                new OverviewController.MetricsResponse(
                        data.metrics().activeRuns(),
                        data.metrics().waitingGates(),
                        data.metrics().awaitingDecisionGates(),
                        data.metrics().publishedFlows(),
                        data.metrics().draftFlows(),
                        data.metrics().auditEvents24h(),
                        data.metrics().failedRuns24h(),
                        data.metrics().medianGateWaitMinutes(),
                        data.metrics().oldestAwaitingDecisionGateMinutes()
                ),
                new OverviewController.HealthResponse(
                        data.health().status(),
                        data.health().reason(),
                        data.health().observedAt()
                ),
                data.recentRuns().stream()
                        .map((item) -> new OverviewController.RecentRunResponse(
                                item.runId(),
                                item.project(),
                                item.flow(),
                                item.status(),
                                item.createdAt()
                        ))
                        .toList(),
                data.gateInbox().stream()
                        .map((item) -> new OverviewController.GateInboxResponse(
                                item.gateId(),
                                item.runId(),
                                item.title(),
                                item.gateKind(),
                                item.status(),
                                item.role(),
                                item.openedAt()
                        ))
                        .toList()
        );
    }
}
