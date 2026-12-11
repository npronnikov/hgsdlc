package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.JsonNode;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.support.GateReviewPolicyService;
import ru.hgd.sdlc.application.execution.port.out.*;
import ru.hgd.sdlc.application.execution.port.in.ExecutionQueryUseCase;
import ru.hgd.sdlc.application.execution.port.in.RunFailureSnapshotAvailability;
import ru.hgd.sdlc.application.execution.port.in.RunWorkspaceQueryUseCase;
import ru.hgd.sdlc.application.execution.result.*;
import ru.hgd.sdlc.application.execution.port.out.RunWorkspaceCleanupLogRepository;
import ru.hgd.sdlc.application.execution.result.DiskSpaceInfo;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.application.shared.port.out.DiskSpacePort;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.*;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static ru.hgd.sdlc.application.execution.service.RunReadQueryService.OPEN_GATE_STATUSES;

@Service
@RequiredArgsConstructor
public class RuntimeQueryService implements ExecutionQueryUseCase, RunFailureSnapshotAvailability {
    private final ExecutionRunRepository runRepository;
    private final RunReadQueryService runReads;
    private final ExecutionGateInstanceRepository gateInstanceRepository;
    private final RunOwnerDataQueryService ownerData;
    private final AuthorizationService authorizationService;
    private final AcpRuntimeStatusPort acpRuntimeStatusPort;
    private final RunWorkspaceCleanupLogRepository runWorkspaceCleanupLogRepository;
    private final SystemSettingStore settingStore;
    private final DiskSpacePort diskSpacePort;
    private final GateChatStore gateChatStore;
    private final FailureSnapshotService failureSnapshotService;
    private final GateReviewCycleRepository gateReviewCycleRepository;
    private final GateReviewSlotRepository gateReviewSlotRepository;
    private final GateReviewPolicyService reviewPolicy;
    private final AiClarificationGateService clarifications;
    private final JsonPayloads json;
    private final RunWorkspaceQueryUseCase workspaceQueries;
    @Value("${hgsdlc.application.role:standalone}")
    private String applicationRole = "standalone";

    @Override
    public Optional<String> findRunWorkerId(UUID runId) {
        return runReads.findRunWorkerId(runId);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Long> findExecutionSettingsRevision() {
        return settingStore.findExecutionRevision();
    }

    @Override
    public RunLaunchParams findRunLaunchParams(UUID runId) {
        return runReads.findRunLaunchParams(runId);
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
        requireLocalWorkspaceRead();
        DiskSpacePort.DiskSpace space = diskSpacePort.of(Path.of(settingStore.getWorkspaceRoot()));
        return new DiskSpaceInfo(space.usableBytes(), space.totalBytes());
    }

    @Override
    public List<String> retryableNodeErrorCodes() {
        return runReads.retryableNodeErrorCodes();
    }

    @Override
    public boolean isFailureSnapshotAvailable(RunEntity run, List<RunRepositoryEntity> repositories, String authorization) {
        return failureSnapshotService.isAvailable(run, repositories, authorization);
    }

    @Override
    public Boolean failureSnapshotAvailabilityForResponse(RunEntity run, List<RunRepositoryEntity> repositories,
                                                          String authorization, boolean includeLiveAvailability) {
        return failureSnapshotService.availabilityForResponse(run, repositories, authorization, includeLiveAvailability);
    }

    @Override
    public Optional<FailureSnapshotResult> findLatestFailureSnapshot(UUID runId) {
        return failureSnapshotService.findLatest(runId);
    }

    @Override
    public Optional<FailureSnapshotResult> findFailureSnapshotByRequest(UUID runId, String requestKey) {
        return failureSnapshotService.findByRequest(runId, requestKey);
    }

    @Override
    public RunEntity findRun(UUID runId) {
        return runReads.findRun(runId);
    }

    @Transactional(readOnly = true)
    public List<RunEntity> findRuns(int limit) {
        return runRepository.findAllByOrderByCreatedAtDesc(PageRequest.of(0, Math.max(limit, 1)));
    }

    @Override
    public List<RunEntity> findDebugRuns(String canonicalName, int limit, User user) {
        return runReads.findDebugRuns(canonicalName, limit, user);
    }

    @Transactional(readOnly = true)
    public List<RunEntity> findRunsByProject(UUID projectId, int limit) {
        return runRepository.findByProjectIdOrderByCreatedAtDesc(projectId, PageRequest.of(0, Math.max(limit, 1)));
    }

    @Override
    public List<RunRepositoryEntity> findRunRepositories(UUID runId) {
        return runReads.findRunRepositories(runId);
    }

    @Override
    public List<RunPrStateView> findRunPrStates(UUID runId, User user, String authorization) {
        return ownerData.findRunPrStates(runId, user, authorization);
    }

    @Override
    public Optional<GateInstanceEntity> findCurrentGate(UUID runId) {
        return runReads.findCurrentGate(runId);
    }

    @Override
    public Map<UUID, GateInstanceEntity> findCurrentGates(Collection<UUID> runIds) {
        return runReads.findCurrentGates(runIds);
    }

    @Transactional(readOnly = true)
    public List<GateInstanceEntity> findGateInbox(User user) {
        if (user != null && !user.isEnabled()) return List.of();
        List<GateInstanceEntity> all = authorizationService.listAccessibleOpenGates(user, OPEN_GATE_STATUSES);
        if (user == null) {
            return all;
        }
        return all.stream()
                .filter(gate -> switch (gate.getGateKind()) {
                    case HUMAN_APPROVAL -> approvalInboxTask(gate, user);
                    case HUMAN_INPUT -> inputInboxTask(gate, user);
                    case AI_CLARIFICATION -> clarifications.isInboxTask(gate, user);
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
        return ownerData.findGateChanges(gateId, user);
    }

    @Transactional(readOnly = true)
    public GateDiffResult findGateDiff(UUID gateId, String path, String reviewHeadSha, User user) {
        return ownerData.findGateDiff(gateId, path, reviewHeadSha, user);
    }

    @Override
    public GateChangesResult findGateChanges(UUID gateId, User user, String authorization) {
        return ownerData.findGateChanges(gateId, user, authorization);
    }

    @Override
    public GateDiffResult findGateDiff(UUID gateId, String path, String reviewHeadSha, User user, String authorization) {
        return ownerData.findGateDiff(gateId, path, reviewHeadSha, user, authorization);
    }

    @Override
    @Transactional(readOnly = true)
    public GateCommandStatusResult findGateCommandStatus(UUID gateId, UUID commandId, User user) {
        var gate = ownerData.requireGateView(gateId, user);
        if (gate.getPayloadJson() != null && !gate.getPayloadJson().isBlank()) {
            var payload = json.parse(gate.getPayloadJson(), JsonNode.class);
            if (payload != null) {
                for (var entry : payload.path("worker_commands")) {
                    if (commandId.toString().equals(entry.path("command_id").asText())) {
                        return new GateCommandStatusResult(gateId, gate.getRunId(), commandId,
                                entry.path("status").asText().toLowerCase(Locale.ROOT),
                                readCommandTime(entry, "accepted_at"), readCommandTime(entry, "finished_at"));
                    }
                }
            }
        }
        throw new NotFoundException("Gate command not found");
    }

    private Instant readCommandTime(JsonNode command, String field) {
        String value = command.path(field).asText(null);
        return value == null ? null : Instant.parse(value);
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

    @Override
    public List<NodeExecutionEntity> findNodeExecutions(UUID runId) {
        return runReads.findNodeExecutions(runId);
    }

    @Override
    public List<ArtifactVersionEntity> findArtifacts(UUID runId) {
        return runReads.findArtifacts(runId);
    }

    @Transactional(readOnly = true)
    public ArtifactContentResult findArtifactContent(UUID runId, UUID artifactVersionId) {
        return ownerData.findArtifactContent(runId, artifactVersionId);
    }

    @Override
    public ArtifactContentResult findArtifactContent(UUID runId, UUID artifactVersionId, User user, String authorization) {
        return ownerData.findArtifactContent(runId, artifactVersionId, user, authorization);
    }

    @Override
    public AuditEventEntity findAuditEvent(UUID runId, UUID eventId) {
        return runReads.findAuditEvent(runId, eventId);
    }

    @Override
    public List<AuditEventEntity> findAuditEvents(UUID runId) {
        return runReads.findAuditEvents(runId);
    }

    @Override
    public long countAuditEvents(UUID runId) {
        return runReads.countAuditEvents(runId);
    }

    @Override
    public AuditQueryResult findAuditEvents(
            UUID runId,
            UUID nodeExecutionId,
            String eventType,
            String actorType,
            Long cursor,
            int limit
    ) {
        return runReads.findAuditEvents(runId, nodeExecutionId, eventType, actorType, cursor, limit);
    }

    @Transactional(readOnly = true)
    public NodeLogResult findNodeLog(UUID runId, UUID nodeExecutionId, long offset) {
        return ownerData.findNodeLog(runId, nodeExecutionId, offset, NodeLogSource.STDOUT);
    }

    @Override
    public NodeLogResult findNodeLog(UUID runId, UUID nodeExecutionId, long offset, NodeLogSource source) {
        return ownerData.findNodeLog(runId, nodeExecutionId, offset, source);
    }

    @Override
    public NodeLogResult findNodeLog(UUID runId, UUID nodeExecutionId, long offset, NodeLogSource source, User user,
            String authorization) {
        return ownerData.findNodeLog(runId, nodeExecutionId, offset, source, user, authorization);
    }

    @Override
    public RunCodeTreeResult findRunCodeTree(UUID runId, String path, User user) {
        return workspaceQueries.findRunCodeTree(runId, path, user);
    }

    @Override
    public RunCodeTreeResult findRunCodeTree(UUID runId, String path, User user, String authorization) {
        return workspaceQueries.findRunCodeTree(runId, path, user, authorization);
    }

    @Override
    public RunCodeChangesResult findRunCodeChanges(UUID runId, User user) {
        return workspaceQueries.findRunCodeChanges(runId, user);
    }

    @Override
    public RunCodeChangesResult findRunCodeChanges(UUID runId, User user, String authorization) {
        return workspaceQueries.findRunCodeChanges(runId, user, authorization);
    }

    @Override
    public RunFileDiffResult findRunFileDiff(UUID runId, String path, User user) {
        return workspaceQueries.findRunFileDiff(runId, path, user);
    }

    @Override
    public RunFileDiffResult findRunFileDiff(UUID runId, String path, User user, String authorization) {
        return workspaceQueries.findRunFileDiff(runId, path, user, authorization);
    }

    @Override
    public RunFileContentResult findRunFileContent(UUID runId, String path, User user) {
        return workspaceQueries.findRunFileContent(runId, path, user);
    }

    @Override
    public RunFileContentResult findRunFileContent(UUID runId, String path, User user, String authorization) {
        return workspaceQueries.findRunFileContent(runId, path, user, authorization);
    }

    @Override
    public RunRawFileResult findRunRawFile(UUID runId, String path, User user) {
        return workspaceQueries.findRunRawFile(runId, path, user);
    }

    @Override
    public RunRawFileResult findRunRawFile(UUID runId, String path, User user, String authorization) {
        return workspaceQueries.findRunRawFile(runId, path, user, authorization);
    }

    private void requireLocalWorkspaceRead() {
        if ("api".equalsIgnoreCase(applicationRole.trim())) {
            throw new RunWorkerUnavailableException("Worker workspace is unavailable");
        }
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
}
