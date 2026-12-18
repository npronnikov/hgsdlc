package ru.hgd.sdlc.application.dashboard;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.dashboard.port.in.OverviewQueryUseCase;
import ru.hgd.sdlc.application.dashboard.port.in.OverviewActor;
import ru.hgd.sdlc.application.dashboard.result.OverviewResult;
import ru.hgd.sdlc.application.dashboard.port.out.OverviewReadModel;
import ru.hgd.sdlc.application.dashboard.port.out.OverviewReadModel.Gate;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

@Service
public class OverviewService implements OverviewQueryUseCase {
    private static final int OVERVIEW_LIST_LIMIT = 5;
    private static final long BLOCKED_GATE_WAIT_THRESHOLD_MINUTES = 120;

    private final OverviewReadModel model;

    public OverviewService(OverviewReadModel model) {
        this.model = model;
    }

    @Override
    @Transactional(readOnly = true)
    public OverviewResult getOverview(OverviewActor actor) {
        Instant now = Instant.now();
        var snapshot = model.read(actor, now.minus(24, ChronoUnit.HOURS), OVERVIEW_LIST_LIMIT);
        List<Gate> scopedGateInbox = snapshot.gates();
        long awaitingDecisionGates = scopedGateInbox.stream().filter(this::awaitsApprovalDecision).count();
        long medianGateWaitMinutes = medianGateWaitMinutes(scopedGateInbox, now);
        long oldestAwaitingDecisionGateMinutes = scopedGateInbox.stream()
                .filter(this::awaitsApprovalDecision).mapToLong(gate -> minutesSince(gate.openedAt(), now))
                .max().orElse(0L);

        List<OverviewResult.GateInboxItem> gateInbox = scopedGateInbox.stream()
                .sorted(
                        Comparator
                                .comparingInt(this::gatePriority)
                                .thenComparing(Gate::openedAt, Comparator.nullsLast(Comparator.naturalOrder()))
                )
                .limit(OVERVIEW_LIST_LIMIT)
                .map((gate) -> new OverviewResult.GateInboxItem(
                        gate.id(),
                        gate.runId(),
                        gate.nodeId(),
                        gate.kind().toLowerCase(),
                        gate.status().toLowerCase(),
                        gate.assigneeRole(),
                        gate.openedAt()
                ))
                .toList();

        OverviewResult.Metrics metrics = new OverviewResult.Metrics(
                snapshot.activeRuns(),
                scopedGateInbox.size(),
                awaitingDecisionGates,
                snapshot.publishedFlows(),
                snapshot.draftFlows(),
                snapshot.auditEvents(),
                snapshot.failedRuns(),
                medianGateWaitMinutes,
                oldestAwaitingDecisionGateMinutes
        );
        return new OverviewResult(metrics, resolveHealth(metrics, now), snapshot.recentRuns(), gateInbox);
    }

    private int gatePriority(Gate gate) {
        if (awaitsApprovalDecision(gate)) {
            return 0;
        }
        if ("FAILED_VALIDATION".equals(gate.status())) {
            return 1;
        }
        if ("AWAITING_INPUT".equals(gate.status())) {
            return 2;
        }
        return 3;
    }

    private boolean awaitsApprovalDecision(Gate gate) {
        return "AWAITING_ASSIGNEE_DECISION".equals(gate.status())
                || "REVIEW_IN_PROGRESS".equals(gate.status())
                || "AWAITING_FINAL_ASSIGNEE_DECISION".equals(gate.status());
    }

    private long minutesSince(Instant startedAt, Instant now) {
        if (startedAt == null || now == null || startedAt.isAfter(now)) {
            return 0L;
        }
        return ChronoUnit.MINUTES.between(startedAt, now);
    }

    private long medianGateWaitMinutes(List<Gate> gates, Instant now) {
        if (gates.isEmpty()) {
            return 0L;
        }
        List<Long> waits = gates.stream()
                .map((gate) -> minutesSince(gate.openedAt(), now))
                .sorted()
                .toList();
        int middle = waits.size() / 2;
        if (waits.size() % 2 == 1) {
            return waits.get(middle);
        }
        return Math.round((waits.get(middle - 1) + waits.get(middle)) / 2.0);
    }

    private OverviewResult.Health resolveHealth(OverviewResult.Metrics metrics, Instant observedAt) {
        if (metrics.oldestAwaitingDecisionGateMinutes() >= BLOCKED_GATE_WAIT_THRESHOLD_MINUTES) {
            return new OverviewResult.Health(
                    "blocked",
                    "Decision gate is waiting more than 2h",
                    observedAt
            );
        }
        if (metrics.failedRuns24h() > 0) {
            return new OverviewResult.Health(
                    "degraded",
                    "There are failed runs in the last 24h",
                    observedAt
            );
        }
        if (metrics.awaitingDecisionGates() > 0) {
            return new OverviewResult.Health(
                    "degraded",
                    "Some gates are waiting for human decision",
                    observedAt
            );
        }
        return new OverviewResult.Health(
                "healthy",
                "No blocking signals detected",
                observedAt
        );
    }
}
