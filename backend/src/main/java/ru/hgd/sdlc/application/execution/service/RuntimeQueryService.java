package ru.hgd.sdlc.application.execution.service;

import ru.hgd.sdlc.application.execution.support.HumanApprovalContract;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.support.GateReviewPolicyService;
import ru.hgd.sdlc.application.execution.config.RuntimeRetryProperties;
import ru.hgd.sdlc.application.execution.port.out.*;
import ru.hgd.sdlc.application.execution.port.in.ExecutionAuditUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionQueryUseCase;
import ru.hgd.sdlc.application.execution.result.*;
import ru.hgd.sdlc.application.execution.port.in.ExecutionFindUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionListUseCase;
import ru.hgd.sdlc.application.execution.port.out.RunWorkspaceCleanupLogRepository;
import ru.hgd.sdlc.application.execution.result.DiskSpaceInfo;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.application.shared.port.out.DiskSpacePort;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.*;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.file.Path;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class RuntimeQueryService implements ExecutionQueryUseCase, ExecutionFindUseCase, ExecutionListUseCase, ExecutionAuditUseCase {
    private static final List<GateStatus> OPEN_GATE_STATUSES = List.of(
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
    private final GitReviewService gitReviewService;
    private final NodeLogService nodeLogService;
    private final WorkspacePort workspacePort;
    private final RunCodeViewService runCodeViewService;
    private final AuthorizationService authorizationService;
    private final AcpRuntimeStatusPort acpRuntimeStatusPort;
    private final RuntimeRetryProperties runtimeRetryProperties;
    private final RunWorkspaceCleanupLogRepository runWorkspaceCleanupLogRepository;
    private final SystemSettingStore settingStore;
    private final DiskSpacePort diskSpacePort;
    private final RunLaunchParamsService runLaunchParamsService;
    private final GateChatStore gateChatStore;
    private final FailureSnapshotService failureSnapshotService;
    private final RunPrStateService runPrStateService;
    private final GateReviewCycleRepository gateReviewCycleRepository;
    private final GateReviewSlotRepository gateReviewSlotRepository;
    private final GateReviewPolicyService reviewPolicy;
    private final HumanApprovalContract approvalContract;

    @Override
    @Transactional(readOnly = true)
    public RunLaunchParams findRunLaunchParams(UUID runId) {
        return runLaunchParamsService.buildLaunchParams(runId);
    }

    @Override
    @Transactional(readOnly = true)
    public AcpRuntimeStatusSnapshot getAcpProcessesStatus() {
        return acpRuntimeStatusPort.snapshot();
    }

    @Override
    @Transactional(readOnly = true)
    public List<RunWorkspaceCleanupLogEntity> findWorkspaceCleanupLog() {
        return runWorkspaceCleanupLogRepository.findTop100ByOrderByCleanedAtDescIdDesc();
    }

    @Override
    @Transactional(readOnly = true)
    public DiskSpaceInfo getWorkspaceDiskSpace() {
        DiskSpacePort.DiskSpace space = diskSpacePort.of(Path.of(settingStore.getWorkspaceRoot()));
        return new DiskSpaceInfo(space.usableBytes(), space.totalBytes());
    }

    @Override
    public List<String> retryableNodeErrorCodes() {
        return runtimeRetryProperties == null ? List.of() : runtimeRetryProperties.getRetryableNodeErrorCodes();
    }

    @Override
    public boolean isFailureSnapshotAvailable(RunEntity run, List<RunRepositoryEntity> repositories) {
        return failureSnapshotService.isAvailable(run, repositories);
    }

    @Override
    public Optional<FailureSnapshotResult> findLatestFailureSnapshot(UUID runId) {
        return failureSnapshotService.findLatest(runId);
    }

    @Override
    public Optional<FailureSnapshotResult> findFailureSnapshotByRequest(UUID runId, String requestKey) {
        return failureSnapshotService.findByRequest(runId, requestKey);
    }

    @Transactional(readOnly = true)
    public RunEntity findRun(UUID runId) {
        return getRunEntity(runId);
    }

    @Transactional(readOnly = true)
    public List<RunEntity> findRuns(int limit) {
        return runRepository.findAllByOrderByCreatedAtDesc(PageRequest.of(0, Math.max(limit, 1)));
    }

    @Transactional(readOnly = true)
    public List<RunEntity> findDebugRuns(String canonicalName, int limit, User user) {
        return authorizationService.listAccessibleDebugRuns(user, canonicalName, limit);
    }

    @Transactional(readOnly = true)
    public List<RunEntity> findRunsByProject(UUID projectId, int limit) {
        return runRepository.findByProjectIdOrderByCreatedAtDesc(projectId, PageRequest.of(0, Math.max(limit, 1)));
    }

    @Override
    @Transactional(readOnly = true)
    public List<RunRepositoryEntity> findRunRepositories(UUID runId) {
        getRunEntity(runId);
        return runRepositoryRepository.findByRunIdOrderBySelectionOrderAscAliasAsc(runId);
    }

    @Override
    public List<RunPrStateView> findRunPrStates(UUID runId) {
        getRunEntity(runId);
        // без @Transactional(readOnly): под капотом SCM-HTTP-вызовы, read-tx на их время не нужен
        return runPrStateService.fetchPrStates(runId);
    }

    @Transactional(readOnly = true)
    public Optional<GateInstanceEntity> findCurrentGate(UUID runId) {
        getRunEntity(runId);
        return gateInstanceRepository.findFirstByRunIdAndStatusInOrderByOpenedAtDesc(
                runId,
                OPEN_GATE_STATUSES
        );
    }

    @Transactional(readOnly = true)
    public Map<UUID, GateInstanceEntity> findCurrentGates(Collection<UUID> runIds) {
        if (runIds == null || runIds.isEmpty()) {
            return Map.of();
        }
        Map<UUID, GateInstanceEntity> currentByRunId = new HashMap<>();
        for (GateInstanceEntity gate : gateInstanceRepository.findByRunIdInOrderByOpenedAtDesc(runIds)) {
            if (OPEN_GATE_STATUSES.contains(gate.getStatus())) {
                currentByRunId.putIfAbsent(gate.getRunId(), gate);
            }
        }
        return currentByRunId;
    }

    @Transactional(readOnly = true)
    public List<GateInstanceEntity> findGateInbox(User user) {
        if (user != null && !user.isEnabled()) return List.of();
        List<GateInstanceEntity> all = authorizationService.listAccessibleOpenGates(user, OPEN_GATE_STATUSES);
        if (user == null) {
            return all;
        }
        return all.stream()
                .filter(gate -> gate.getGateKind() != GateKind.HUMAN_APPROVAL || approvalInboxTask(gate, user))
                .filter((gate) -> {
                    if (gate.getGateKind() == GateKind.HUMAN_APPROVAL) return true;
                    if (gate.getGateKind() == GateKind.HUMAN_INPUT) return inputInboxTask(gate, user);
                    String role = gate.getAssigneeRole();
                    if (role == null || role.isBlank()) {
                        role = ru.hgd.sdlc.domain.auth.RoleAssignments.DEFAULT_INPUT_ROLES.getFirst();
                    }
                    return user.hasRoleName(role);
                })
                .toList();
    }

    private boolean inputInboxTask(GateInstanceEntity gate, User user) {
        try {
            return reviewPolicy.inputPermissions(gate, user).permissions().canSubmit();
        } catch (ForbiddenException | NotFoundException | ConflictException | ValidationException ex) {
            return false;
        }
    }

    private boolean approvalInboxTask(GateInstanceEntity gate, User user) {
        try {
            RunEntity run = reviewPolicy.requireReadAccess(gate.getRunId(), user);
            if (gate.getStatus() == GateStatus.REVIEW_IN_PROGRESS) {
                return gateReviewCycleRepository.findByGateId(gate.getId())
                        .filter(cycle -> cycle.getStatus() == GateReviewCycleStatus.IN_PROGRESS)
                        .map(cycle -> gateReviewSlotRepository.findByCycleId(cycle.getId()).stream()
                                .filter(slot -> slot.getStatus() == GateReviewSlotStatus.PENDING
                                        || slot.getStatus() == GateReviewSlotStatus.IN_PROGRESS)
                                .anyMatch(slot -> reviewerInboxTask(gate, run, slot, user)))
                        .orElse(false);
            }
            reviewPolicy.requireTakeoverAction(gate, run, user);
            return true;
        } catch (ForbiddenException | NotFoundException | ConflictException | ValidationException ex) {
            return false;
        }
    }

    private boolean reviewerInboxTask(GateInstanceEntity gate, RunEntity run, GateReviewSlotEntity slot, User user) {
        try {
            reviewPolicy.requireReviewerAction(gate, run, slot, user);
            return true;
        } catch (ForbiddenException | ConflictException ex) {
            return false;
        }
    }

    @Override
    @Transactional(readOnly = true)
    public InputGatePermissionsResult findInputGatePermissions(UUID gateId, User user) {
        var gate = gateInstanceRepository.findById(gateId)
                .orElseThrow(() -> new NotFoundException("Gate not found: " + gateId));
        return reviewPolicy.inputPermissions(gate, user);
    }

    @Transactional(readOnly = true)
    public GateChangesResult findGateChanges(UUID gateId, User user) {
        requireGateView(gateId, user);
        return gitReviewService.collectGateChanges(gateId, user);
    }

    @Transactional(readOnly = true)
    public GateDiffResult findGateDiff(UUID gateId, String path, String reviewHeadSha, User user) {
        requireGateView(gateId, user);
        return gitReviewService.buildGateDiff(gateId, path, reviewHeadSha, user);
    }

    private void requireGateView(UUID gateId, User user) {
        var gate = gateInstanceRepository.findById(gateId)
                .orElseThrow(() -> new ru.hgd.sdlc.domain.shared.NotFoundException("Gate not found: " + gateId));
        var run = authorizationService.requireRunView(gate.getRunId(), user);
        if (gate.getGateKind() == ru.hgd.sdlc.domain.execution.GateKind.HUMAN_APPROVAL) {
            approvalContract.requireRun(run);
            approvalContract.requireGate(gate);
        }
    }

    @Override
    @Transactional(readOnly = true)
    public List<GateWithChatResult> findGatesWithChatByRunId(UUID runId) {
        List<GateInstanceEntity> gates = gateInstanceRepository.findByRunIdOrderByOpenedAtDesc(runId);
        Map<UUID, GateChatInfoView> chatByGateId = gateChatStore.findChatInfoByGateIds(
                gates.stream().map(GateInstanceEntity::getId).toList());
        return gates.stream()
                .map(gate -> {
                    GateChatInfoView chat = chatByGateId.get(gate.getId());
                    return new GateWithChatResult(
                            gate,
                            chat == null ? null : chat.conversationId(),
                            chat == null ? null : chat.title());
                })
                .toList();
    }

    @Transactional(readOnly = true)
    public List<NodeExecutionEntity> findNodeExecutions(UUID runId) {
        getRunEntity(runId);
        return nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(runId);
    }

    @Transactional(readOnly = true)
    public List<ArtifactVersionEntity> findArtifacts(UUID runId) {
        getRunEntity(runId);
        return artifactVersionRepository.findByRunIdOrderByCreatedAtDesc(runId);
    }

    @Transactional(readOnly = true)
    public ArtifactContentResult findArtifactContent(UUID runId, UUID artifactVersionId) {
        getRunEntity(runId);
        ArtifactVersionEntity artifact = artifactVersionRepository.findById(artifactVersionId)
                .orElseThrow(() -> new NotFoundException("Artifact version not found: " + artifactVersionId));
        if (!artifact.getRunId().equals(runId)) {
            throw new NotFoundException("Artifact version not found in run: " + artifactVersionId);
        }
        String content = readFileContent(Path.of(artifact.getPath()));
        if (content == null) {
            throw new NotFoundException("Artifact content not available: " + artifactVersionId);
        }
        return new ArtifactContentResult(artifact, content);
    }

    @Transactional(readOnly = true)
    public AuditEventEntity findAuditEvent(UUID runId, UUID eventId) {
        getRunEntity(runId);
        return auditEventRepository.findByIdAndRunId(eventId, runId)
                .orElseThrow(() -> new NotFoundException("Audit event not found: " + eventId));
    }

    @Transactional(readOnly = true)
    public List<AuditEventEntity> findAuditEvents(UUID runId) {
        getRunEntity(runId);
        return auditEventRepository.findByRunIdOrderBySequenceNoAsc(runId);
    }

    @Transactional(readOnly = true)
    public long countAuditEvents(UUID runId) {
        getRunEntity(runId);
        return auditEventRepository.countByRunId(runId);
    }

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

    @Transactional(readOnly = true)
    public NodeLogResult findNodeLog(UUID runId, UUID nodeExecutionId, long offset) {
        return nodeLogService.readNodeLog(runId, nodeExecutionId, offset);
    }

    @Override
    public NodeLogResult findNodeLog(UUID runId, UUID nodeExecutionId, long offset, NodeLogSource source) {
        return nodeLogService.readNodeLog(runId, nodeExecutionId, offset, source);
    }

    @Override
    @Transactional(readOnly = true)
    public RunCodeTreeResult findRunCodeTree(UUID runId, String path, User user) {
        authorizationService.requireRunView(runId, user);
        return runCodeViewService.listTree(runId, path);
    }

    @Override
    @Transactional(readOnly = true)
    public RunCodeChangesResult findRunCodeChanges(UUID runId, User user) {
        authorizationService.requireRunView(runId, user);
        return runCodeViewService.listChanges(runId);
    }

    @Override
    @Transactional(readOnly = true)
    public RunFileDiffResult findRunFileDiff(UUID runId, String path, User user) {
        authorizationService.requireRunView(runId, user);
        return runCodeViewService.buildFileDiff(runId, path);
    }

    @Override
    @Transactional(readOnly = true)
    public RunFileContentResult findRunFileContent(UUID runId, String path, User user) {
        authorizationService.requireRunView(runId, user);
        return runCodeViewService.readFile(runId, path);
    }

    @Override
    @Transactional(readOnly = true)
    public RunRawFileResult findRunRawFile(UUID runId, String path, User user) {
        authorizationService.requireRunView(runId, user);
        return runCodeViewService.readRawFile(runId, path);
    }

    private void enforceRunCodeViewAccess(User user) {
        if (user == null) {
            throw new ForbiddenException("Actor is not allowed to view run code");
        }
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

    private String readFileContent(Path path) {
        if (path == null || !workspacePort.exists(path) || workspacePort.isDirectory(path)) {
            return null;
        }
        try {
            long size = workspacePort.size(path);
            if (size > 512_000) {
                return null;
            }
            return workspacePort.readString(path, java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception ex) {
            return null;
        }
    }
}
