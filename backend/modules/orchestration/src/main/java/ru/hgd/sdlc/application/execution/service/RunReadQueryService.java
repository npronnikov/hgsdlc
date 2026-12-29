package ru.hgd.sdlc.application.execution.service;

import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.authz.GateVisibility;
import ru.hgd.sdlc.application.authz.port.in.RunAccess;
import ru.hgd.sdlc.application.execution.config.RuntimeRetryProperties;
import ru.hgd.sdlc.application.execution.port.in.ExecutionRunReadUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionArtifactVersionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.GateReviewSlotRepository.PendingReviewer;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.result.AuditQueryResult;
import ru.hgd.sdlc.application.execution.result.RunLaunchParams;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.GateView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.RunView;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.ArtifactVersionEntity;
import ru.hgd.sdlc.domain.execution.AuditEventEntity;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class RunReadQueryService implements ExecutionRunReadUseCase {
    public static final List<GateStatus> OPEN_GATE_STATUSES = List.of(
            GateStatus.AWAITING_INPUT,
            GateStatus.AWAITING_ASSIGNEE_DECISION,
            GateStatus.REVIEW_IN_PROGRESS,
            GateStatus.AWAITING_FINAL_ASSIGNEE_DECISION,
            GateStatus.TAKEOVER_IN_PROGRESS,
            GateStatus.FAILED_VALIDATION
    );

    private final ExecutionRunRepository runRepository;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final ExecutionGateInstanceRepository gateInstanceRepository;
    private final ExecutionArtifactVersionRepository artifactVersionRepository;
    private final ExecutionAuditEventRepository auditEventRepository;
    private final RunRepositoryRepository runRepositoryRepository;
    private final RunWorkerQueueRepository workerQueue;
    private final RunAccess authorizationService;
    private final GateVisibility gateVisibility;
    private final RuntimeRetryProperties runtimeRetryProperties;
    private final RunLaunchParamsService runLaunchParamsService;

    @Override
    @Transactional(readOnly = true)
    public Optional<String> findRunWorkerId(UUID runId) {
        return workerQueue.findOwner(runId);
    }

    @Override
    @Transactional(readOnly = true)
    public RunLaunchParams findRunLaunchParams(UUID runId) {
        return runLaunchParamsService.buildLaunchParams(runId);
    }

    @Override
    public List<String> retryableNodeErrorCodes() {
        return runtimeRetryProperties.getRetryableNodeErrorCodes();
    }

    @Override
    @Transactional(readOnly = true)
    public RunEntity findRun(UUID runId) {
        return getRunEntity(runId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<RunEntity> findDebugRuns(String canonicalName, int limit, User user) {
        return authorizationService.listAccessibleDebugRuns(user, canonicalName, limit);
    }

    @Override
    @Transactional(readOnly = true)
    public List<RunRepositoryEntity> findRunRepositories(UUID runId) {
        getRunEntity(runId);
        return runRepositoryRepository.findByRunIdOrderBySelectionOrderAscAliasAsc(runId);
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, List<RunRepositoryEntity>> findRunRepositoriesByRunIds(Collection<UUID> runIds) {
        if (runIds == null || runIds.isEmpty()) {
            return Map.of();
        }
        return runRepositoryRepository.findByRunIdInOrderByRunIdAscSelectionOrderAscAliasAsc(runIds).stream()
                .collect(Collectors.groupingBy(RunRepositoryEntity::getRunId));
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<GateInstanceEntity> findCurrentGate(UUID runId) {
        getRunEntity(runId);
        return gateInstanceRepository.findFirstByRunIdAndStatusInOrderByOpenedAtDesc(
                runId,
                OPEN_GATE_STATUSES
        );
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, GateInstanceEntity> findCurrentGates(Collection<UUID> runIds) {
        if (runIds == null || runIds.isEmpty()) {
            return Map.of();
        }
        return gateInstanceRepository.findLatestByRunIdInAndStatusIn(runIds, OPEN_GATE_STATUSES).stream()
                .collect(Collectors.toMap(GateInstanceEntity::getRunId, gate -> gate));
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, GateView> findCurrentGateViews(List<RunView> runs, User user) {
        if (runs.isEmpty()) return Map.of();
        var runIds = runs.stream().map(RunView::id).toList();
        var views = new LinkedHashMap<UUID, GateView>();
        if (!GateVisibility.requiresFiltering(user)) {
            findCurrentGates(runIds).forEach((id, gate) -> views.put(id, RuntimeViewMapper.gate(gate)));
            return views;
        }

        var rowsByRun = gateInstanceRepository.findLatestWithPendingReviewers(runIds, OPEN_GATE_STATUSES)
                .stream().collect(Collectors.groupingBy(row -> row.gate().getRunId()));
        for (var run : runs) {
            var rows = rowsByRun.get(run.id());
            if (rows == null) continue;
            var gate = RuntimeViewMapper.gate(rows.getFirst().gate());
            var pending = rows.stream().filter(row -> row.reviewerRole() != null)
                    .map(row -> new PendingReviewer(row.reviewerRole(), row.reviewerUserId())).toList();
            views.put(run.id(), gateVisibility.forProductOwner(gate, run, user, pending));
        }
        return views;
    }

    @Override
    @Transactional(readOnly = true)
    public List<NodeExecutionEntity> findNodeExecutions(UUID runId) {
        getRunEntity(runId);
        return nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(runId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<ArtifactVersionEntity> findArtifacts(UUID runId) {
        getRunEntity(runId);
        return artifactVersionRepository.findByRunIdOrderByCreatedAtDesc(runId);
    }

    @Override
    @Transactional(readOnly = true)
    public AuditEventEntity findAuditEvent(UUID runId, UUID eventId) {
        getRunEntity(runId);
        return auditEventRepository.findByIdAndRunId(eventId, runId)
                .orElseThrow(() -> new NotFoundException("Audit event not found: " + eventId));
    }

    @Override
    @Transactional(readOnly = true)
    public List<AuditEventEntity> findAuditEvents(UUID runId) {
        getRunEntity(runId);
        return auditEventRepository.findByRunIdOrderBySequenceNoAsc(runId);
    }

    @Override
    @Transactional(readOnly = true)
    public long countAuditEvents(UUID runId) {
        getRunEntity(runId);
        return auditEventRepository.countByRunId(runId);
    }

    @Override
    @Transactional(readOnly = true)
    public AuditQueryResult findAuditEvents(
            UUID runId,
            UUID nodeExecutionId,
            String eventType,
            String actorType,
            Long cursor,
            int limit
    ) {
        getRunEntity(runId);
        int effectiveLimit = Math.min(Math.max(limit, 1), 500);
        ActorType parsedActorType = parseActorType(actorType);
        List<AuditEventEntity> events = auditEventRepository.queryFiltered(
                runId,
                nodeExecutionId,
                eventType != null && eventType.isBlank() ? null : eventType,
                parsedActorType,
                cursor,
                PageRequest.of(0, effectiveLimit + 1)
        );
        boolean hasMore = events.size() > effectiveLimit;
        List<AuditEventEntity> page = hasMore ? events.subList(0, effectiveLimit) : events;
        Long nextCursor = hasMore ? page.get(page.size() - 1).getSequenceNo() : null;
        return new AuditQueryResult(page, nextCursor, hasMore);
    }

    private RunEntity getRunEntity(UUID runId) {
        return runRepository.findById(runId)
                .orElseThrow(() -> new NotFoundException("Run not found: " + runId));
    }

    private ActorType parseActorType(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return ActorType.valueOf(raw.toUpperCase());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
