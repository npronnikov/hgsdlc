package ru.hgd.sdlc.application.dashboard;

import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.dashboard.port.in.OverviewQueryUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.in.ExecutionListUseCase;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.catalog.workflow.port.in.FlowQueryUseCase;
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
    private static final List<RunStatus> ACTIVE_RUN_STATUSES = List.of(
            RunStatus.CREATED,
            RunStatus.RUNNING,
            RunStatus.WAITING_GATE,
            RunStatus.WAITING_PUBLISH,
            RunStatus.PUBLISH_FAILED
    );
    private static final List<RunStatus> FAILED_RUN_STATUSES = List.of(
            RunStatus.FAILED,
            RunStatus.PUBLISH_FAILED
    );
    private static final long BLOCKED_GATE_WAIT_THRESHOLD_MINUTES = 120;

    private final ExecutionRunRepository runRepository;
    private final ExecutionAuditEventRepository auditEventRepository;
    private final ProjectRepository projectRepository;
    private final FlowQueryUseCase flowQueryUseCase;
    private final ExecutionListUseCase executionListUseCase;

    public OverviewService(
            ExecutionRunRepository runRepository,
            ExecutionAuditEventRepository auditEventRepository,
            ProjectRepository projectRepository,
            FlowQueryUseCase flowQueryUseCase,
            ExecutionListUseCase executionListUseCase
    ) {
        this.runRepository = runRepository;
        this.auditEventRepository = auditEventRepository;
        this.projectRepository = projectRepository;
        this.flowQueryUseCase = flowQueryUseCase;
        this.executionListUseCase = executionListUseCase;
    }

    @Override
    @Transactional(readOnly = true)
    public OverviewData getOverview(User user) {
        Instant now = Instant.now();
        List<FlowVersion> latestFlows = flowQueryUseCase.listLatest();
        List<GateInstanceEntity> scopedGateInbox = executionListUseCase.findGateInbox(user);

        long activeRuns = runRepository.countByStatusIn(ACTIVE_RUN_STATUSES);
        long waitingGates = scopedGateInbox.size();
        long awaitingDecisionGates = scopedGateInbox.stream()
                .filter((gate) -> gate.getStatus() == GateStatus.AWAITING_DECISION)
                .count();
        long publishedFlows = latestFlows.stream().filter((flow) -> flow.getStatus() == FlowStatus.PUBLISHED).count();
        long draftFlows = latestFlows.stream().filter((flow) -> flow.getStatus() == FlowStatus.DRAFT).count();
        long auditEvents24h = auditEventRepository.countByEventTimeGreaterThanEqual(now.minus(24, ChronoUnit.HOURS));
        long failedRuns24h = runRepository.countByStatusInAndCreatedAtGreaterThanEqual(
                FAILED_RUN_STATUSES,
                now.minus(24, ChronoUnit.HOURS)
        );
        long medianGateWaitMinutes = medianGateWaitMinutes(scopedGateInbox, now);
        long oldestAwaitingDecisionGateMinutes = scopedGateInbox.stream()
                .filter((gate) -> gate.getStatus() == GateStatus.AWAITING_DECISION)
                .mapToLong((gate) -> minutesSince(gate.getOpenedAt(), now))
                .max()
                .orElse(0L);

        List<RunEntity> latestRuns = runRepository.findAllByOrderByCreatedAtDesc(PageRequest.of(0, OVERVIEW_LIST_LIMIT));
        Map<UUID, Project> projectsById = projectRepository.findAllById(extractProjectIds(latestRuns)).stream()
                .collect(Collectors.toMap(Project::getId, Function.identity()));

        List<RecentRunItem> recentRuns = latestRuns.stream()
                .map((run) -> new RecentRunItem(
                        run.getId(),
                        resolveProjectName(run.getProjectId(), projectsById),
                        run.getFlowCanonicalName(),
                        run.getStatus().name().toLowerCase(),
                        run.getCreatedAt()
                ))
                .toList();

        List<GateInboxItem> gateInbox = scopedGateInbox.stream()
                .sorted(
                        Comparator
                                .comparingInt(this::gatePriority)
                                .thenComparing(GateInstanceEntity::getOpenedAt, Comparator.nullsLast(Comparator.naturalOrder()))
                )
                .limit(OVERVIEW_LIST_LIMIT)
                .map((gate) -> new GateInboxItem(
                        gate.getId(),
                        gate.getRunId(),
                        gate.getNodeId(),
                        gate.getGateKind().name().toLowerCase(),
                        gate.getStatus().name().toLowerCase(),
                        gate.getAssigneeRole(),
                        gate.getOpenedAt()
                ))
                .toList();

        Metrics metrics = new Metrics(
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
        return new OverviewData(metrics, resolveHealth(metrics, now), recentRuns, gateInbox);
    }

    private String resolveProjectName(UUID projectId, Map<UUID, Project> projectsById) {
        Project project = projectsById.get(projectId);
        return project == null ? projectId.toString() : project.getName();
    }

    private Set<UUID> extractProjectIds(List<RunEntity> runs) {
        return runs.stream().map(RunEntity::getProjectId).collect(Collectors.toSet());
    }

    private int gatePriority(GateInstanceEntity gate) {
        if (gate.getStatus() == GateStatus.AWAITING_DECISION) {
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

    private Health resolveHealth(Metrics metrics, Instant observedAt) {
        if (metrics.oldestAwaitingDecisionGateMinutes() >= BLOCKED_GATE_WAIT_THRESHOLD_MINUTES) {
            return new Health(
                    "blocked",
                    "Decision gate is waiting more than 2h",
                    observedAt
            );
        }
        if (metrics.failedRuns24h() > 0) {
            return new Health(
                    "degraded",
                    "There are failed runs in the last 24h",
                    observedAt
            );
        }
        if (metrics.awaitingDecisionGates() > 0) {
            return new Health(
                    "degraded",
                    "Some gates are waiting for human decision",
                    observedAt
            );
        }
        return new Health(
                "healthy",
                "No blocking signals detected",
                observedAt
        );
    }

    public record OverviewData(
            Metrics metrics,
            Health health,
            List<RecentRunItem> recentRuns,
            List<GateInboxItem> gateInbox
    ) {
    }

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
