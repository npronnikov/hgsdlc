package ru.hgd.sdlc.application.dashboard;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.catalog.workflow.port.in.FlowQueryUseCase;
import ru.hgd.sdlc.application.dashboard.port.in.OverviewQueryUseCase;
import ru.hgd.sdlc.application.dashboard.result.OverviewResult;
import ru.hgd.sdlc.application.execution.port.in.ExecutionListUseCase;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class OverviewService implements OverviewQueryUseCase {
    private static final int OVERVIEW_LIST_LIMIT = 5;
    private static final long BLOCKED_GATE_WAIT_THRESHOLD_MINUTES = 120;

    private final AuthorizationService authorizationService;
    private final ProjectRepository projectRepository;
    private final FlowQueryUseCase flowQueryUseCase;
    private final ExecutionListUseCase executionListUseCase;

    public OverviewService(
            AuthorizationService authorizationService,
            ProjectRepository projectRepository,
            FlowQueryUseCase flowQueryUseCase,
            ExecutionListUseCase executionListUseCase
    ) {
        this.authorizationService = authorizationService;
        this.projectRepository = projectRepository;
        this.flowQueryUseCase = flowQueryUseCase;
        this.executionListUseCase = executionListUseCase;
    }

    @Override
    @Transactional(readOnly = true)
    public OverviewResult getOverview(User user) {
        Instant now = Instant.now();
        List<FlowVersion> latestFlows = flowQueryUseCase.listLatest();
        List<GateInstanceEntity> scopedGateInbox = executionListUseCase.findGateInbox(user);

        long activeRuns = authorizationService.countAccessibleRunsByStatuses(user, RunStatus.activeStatuses());
        long waitingGates = scopedGateInbox.size();
        long awaitingDecisionGates = scopedGateInbox.stream()
                .filter(this::awaitsApprovalDecision)
                .count();
        long publishedFlows = latestFlows.stream().filter((flow) -> flow.getStatus() == FlowStatus.PUBLISHED).count();
        long draftFlows = latestFlows.stream().filter((flow) -> flow.getStatus() == FlowStatus.DRAFT).count();
        long auditEvents24h = authorizationService.countAccessibleAuditEventsSince(user, now.minus(24, ChronoUnit.HOURS));
        long failedRuns24h = authorizationService.countAccessibleRunsByStatusesSince(
                user,
                RunStatus.failedStatuses(),
                now.minus(24, ChronoUnit.HOURS)
        );
        long medianGateWaitMinutes = medianGateWaitMinutes(scopedGateInbox, now);
        long oldestAwaitingDecisionGateMinutes = scopedGateInbox.stream()
                .filter(this::awaitsApprovalDecision)
                .mapToLong((gate) -> minutesSince(gate.getOpenedAt(), now))
                .max()
                .orElse(0L);

        List<RunEntity> latestRuns = authorizationService.listAccessibleRuns(user, OVERVIEW_LIST_LIMIT);
        Map<UUID, Project> projectsById = projectRepository.findAllById(extractProjectIds(latestRuns)).stream()
                .collect(Collectors.toMap(Project::getId, Function.identity()));

        List<OverviewResult.RecentRunItem> recentRuns = latestRuns.stream()
                .map((run) -> new OverviewResult.RecentRunItem(
                        run.getId(),
                        resolveProjectName(run.getProjectId(), projectsById),
                        run.getFlowCanonicalName(),
                        run.getStatus().name().toLowerCase(),
                        run.getCreatedAt()
                ))
                .toList();

        List<OverviewResult.GateInboxItem> gateInbox = scopedGateInbox.stream()
                .sorted(
                        Comparator
                                .comparingInt(this::gatePriority)
                                .thenComparing(GateInstanceEntity::getOpenedAt, Comparator.nullsLast(Comparator.naturalOrder()))
                )
                .limit(OVERVIEW_LIST_LIMIT)
                .map((gate) -> new OverviewResult.GateInboxItem(
                        gate.getId(),
                        gate.getRunId(),
                        gate.getNodeId(),
                        gate.getGateKind().name().toLowerCase(),
                        gate.getStatus().name().toLowerCase(),
                        gate.getAssigneeRole(),
                        gate.getOpenedAt()
                ))
                .toList();

        OverviewResult.Metrics metrics = new OverviewResult.Metrics(
                activeRuns,
                waitingGates,
                awaitingDecisionGates,
                publishedFlows,
                draftFlows,
                auditEvents24h,
                failedRuns24h,
                medianGateWaitMinutes,
                oldestAwaitingDecisionGateMinutes
        );
        return new OverviewResult(metrics, resolveHealth(metrics, now), recentRuns, gateInbox);
    }

    private String resolveProjectName(UUID projectId, Map<UUID, Project> projectsById) {
        Project project = projectsById.get(projectId);
        return project == null ? projectId.toString() : project.getName();
    }

    private Set<UUID> extractProjectIds(List<RunEntity> runs) {
        return runs.stream().map(RunEntity::getProjectId).collect(Collectors.toSet());
    }

    private int gatePriority(GateInstanceEntity gate) {
        if (awaitsApprovalDecision(gate)) {
            return 0;
        }
        if (gate.getStatus() == GateStatus.FAILED_VALIDATION) {
            return 1;
        }
        if (gate.getStatus() == GateStatus.AWAITING_INPUT) {
            return 2;
        }
        return 3;
    }

    private boolean awaitsApprovalDecision(GateInstanceEntity gate) {
        return gate.getStatus() == GateStatus.AWAITING_ASSIGNEE_DECISION
                || gate.getStatus() == GateStatus.REVIEW_IN_PROGRESS
                || gate.getStatus() == GateStatus.AWAITING_FINAL_ASSIGNEE_DECISION;
    }

    private long minutesSince(Instant startedAt, Instant now) {
        if (startedAt == null || now == null || startedAt.isAfter(now)) {
            return 0L;
        }
        return ChronoUnit.MINUTES.between(startedAt, now);
    }

    private long medianGateWaitMinutes(List<GateInstanceEntity> gates, Instant now) {
        if (gates.isEmpty()) {
            return 0L;
        }
        List<Long> waits = gates.stream()
                .map((gate) -> minutesSince(gate.getOpenedAt(), now))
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
