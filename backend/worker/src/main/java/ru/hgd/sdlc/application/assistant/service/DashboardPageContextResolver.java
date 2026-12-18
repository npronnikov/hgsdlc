package ru.hgd.sdlc.application.assistant.service;

import ru.hgd.sdlc.application.dashboard.OverviewActors;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import ru.hgd.sdlc.application.assistant.model.AssistantScreen;
import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.dashboard.port.in.OverviewQueryUseCase;
import ru.hgd.sdlc.application.dashboard.result.OverviewResult;
import ru.hgd.sdlc.domain.auth.User;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * OVERVIEW screen: dashboard metrics + health + recent runs + gate inbox.
 */
@RequiredArgsConstructor
public class DashboardPageContextResolver implements PageContextResolver {

    private final OverviewQueryUseCase overviewQueryUseCase;
    private final ObjectMapper objectMapper;

    @Override
    public boolean supports(AssistantScreen screen) {
        return screen == AssistantScreen.OVERVIEW;
    }

    @Override
    public List<AssistantPageContextService.ContextBlock> resolve(AssistantScreen screen, ChatContext context, User user) {
        OverviewResult data = overviewQueryUseCase.getOverview(OverviewActors.from(user));
        Map<String, Object> root = new LinkedHashMap<>();
        OverviewResult.Metrics m = data.metrics();
        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("activeRuns", m.activeRuns());
        metrics.put("waitingGates", m.waitingGates());
        metrics.put("awaitingDecisionGates", m.awaitingDecisionGates());
        metrics.put("publishedFlows", m.publishedFlows());
        metrics.put("draftFlows", m.draftFlows());
        metrics.put("auditEvents24h", m.auditEvents24h());
        metrics.put("failedRuns24h", m.failedRuns24h());
        metrics.put("medianGateWaitMinutes", m.medianGateWaitMinutes());
        metrics.put("oldestAwaitingDecisionGateMinutes", m.oldestAwaitingDecisionGateMinutes());
        root.put("metrics", metrics);
        OverviewResult.Health h = data.health();
        if (h != null) {
            Map<String, Object> health = new LinkedHashMap<>();
            health.put("status", h.status());
            health.put("reason", AssistantContextRender.redact(h.reason()));
            health.put("observedAt", h.observedAt() == null ? null : h.observedAt().toString());
            root.put("health", health);
        }
        if (data.recentRuns() != null) {
            List<Map<String, Object>> runs = new ArrayList<>();
            for (OverviewResult.RecentRunItem r : data.recentRuns()) {
                Map<String, Object> rm = new LinkedHashMap<>();
                rm.put("runId", r.runId() == null ? null : r.runId().toString());
                rm.put("project", r.project());
                rm.put("flow", r.flow());
                rm.put("status", r.status());
                rm.put("createdAt", r.createdAt() == null ? null : r.createdAt().toString());
                runs.add(rm);
            }
            root.put("recentRuns", runs);
        }
        if (data.gateInbox() != null) {
            List<Map<String, Object>> gates = new ArrayList<>();
            for (OverviewResult.GateInboxItem g : data.gateInbox()) {
                Map<String, Object> gm = new LinkedHashMap<>();
                gm.put("gateId", g.gateId() == null ? null : g.gateId().toString());
                gm.put("runId", g.runId() == null ? null : g.runId().toString());
                gm.put("title", g.title());
                gm.put("gateKind", g.gateKind());
                gm.put("status", g.status());
                gm.put("role", g.role());
                gm.put("openedAt", g.openedAt() == null ? null : g.openedAt().toString());
                gates.add(gm);
            }
            root.put("gateInbox", gates);
        }
        return List.of(new AssistantPageContextService.ContextBlock("OVERVIEW", "overview", AssistantContextRender.json(objectMapper, root)));
    }
}
