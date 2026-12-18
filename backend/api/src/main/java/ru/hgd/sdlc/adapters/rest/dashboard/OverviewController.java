package ru.hgd.sdlc.adapters.rest.dashboard;

import ru.hgd.sdlc.application.dashboard.OverviewActors;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.dashboard.port.in.OverviewQueryUseCase;
import ru.hgd.sdlc.domain.auth.User;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/overview")
public class OverviewController {
    private final OverviewQueryUseCase overviewQueryUseCase;
    private final OverviewRestMapper mapper;

    public OverviewController(OverviewQueryUseCase overviewQueryUseCase, OverviewRestMapper mapper) {
        this.overviewQueryUseCase = overviewQueryUseCase;
        this.mapper = mapper;
    }

    @GetMapping
    public OverviewResponse get(@AuthenticationPrincipal User user) {
        return mapper.toOverviewResponse(overviewQueryUseCase.getOverview(OverviewActors.from(user)));
    }

    public record OverviewResponse(
            @JsonProperty("metrics") MetricsResponse metrics,
            @JsonProperty("health") HealthResponse health,
            @JsonProperty("recent_runs") List<RecentRunResponse> recentRuns,
            @JsonProperty("gate_inbox") List<GateInboxResponse> gateInbox
    ) {
    }

    public record MetricsResponse(
            @JsonProperty("active_runs") long activeRuns,
            @JsonProperty("waiting_gates") long waitingGates,
            @JsonProperty("awaiting_decision_gates") long awaitingDecisionGates,
            @JsonProperty("published_flows") long publishedFlows,
            @JsonProperty("draft_flows") long draftFlows,
            @JsonProperty("audit_events_24h") long auditEvents24h,
            @JsonProperty("failed_runs_24h") long failedRuns24h,
            @JsonProperty("median_gate_wait_minutes") long medianGateWaitMinutes,
            @JsonProperty("oldest_awaiting_decision_gate_minutes") long oldestAwaitingDecisionGateMinutes
    ) {
    }

    public record HealthResponse(
            @JsonProperty("status") String status,
            @JsonProperty("reason") String reason,
            @JsonProperty("observed_at") Instant observedAt
    ) {
    }

    public record RecentRunResponse(
            @JsonProperty("run_id") UUID runId,
            @JsonProperty("project") String project,
            @JsonProperty("flow") String flow,
            @JsonProperty("status") String status,
            @JsonProperty("created_at") Instant createdAt
    ) {
    }

    public record GateInboxResponse(
            @JsonProperty("gate_id") UUID gateId,
            @JsonProperty("run_id") UUID runId,
            @JsonProperty("title") String title,
            @JsonProperty("gate_kind") String gateKind,
            @JsonProperty("status") String status,
            @JsonProperty("role") String role,
            @JsonProperty("opened_at") Instant openedAt
    ) {
    }
}
