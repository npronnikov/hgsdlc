package ru.hgd.sdlc.application.execution.service;

import org.springframework.context.annotation.Conditional;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.in.AssistantRunWorkspaceContext;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.*;
import ru.hgd.sdlc.application.execution.port.in.ExecutionQueryUseCase;
import ru.hgd.sdlc.application.execution.port.in.GateReadUseCase;
import ru.hgd.sdlc.application.execution.port.in.RunWorkspaceQueryUseCase;
import ru.hgd.sdlc.application.execution.result.*;
import ru.hgd.sdlc.application.execution.result.DiskSpaceInfo;
import ru.hgd.sdlc.application.serverstate.port.in.LegacyRuntimeMonitoring;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.application.shared.port.out.DiskSpacePort;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.*;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;


@Conditional(WorkerExecutionMode.PreviousSchema.class)
@Service
@RequiredArgsConstructor
public class RuntimeQueryService implements ExecutionQueryUseCase, AssistantRunWorkspaceContext, LegacyRuntimeMonitoring {
    private final ExecutionRunRepository runRepository;
    private final RunReadQueryService runReads;
    private final GateReadUseCase gateReads;
    private final RunOwnerDataQueryService ownerData;
    private final AcpRuntimeStatusPort acpRuntimeStatusPort;
    private final SystemSettingStore settingStore;
    private final DiskSpacePort diskSpacePort;
    private final FailureSnapshotService failureSnapshotService;
    private final GateCommandStatusReader gateCommandStatus;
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
        return failureSnapshotService.isAvailable(RuntimeViewMapper.run(run),
                repositories == null ? null : repositories.stream().map(RuntimeViewMapper::repository).toList(), authorization);
    }

    @Override
    public Boolean failureSnapshotAvailabilityForResponse(RunEntity run, List<RunRepositoryEntity> repositories,
                                                          String authorization, boolean includeLiveAvailability) {
        return failureSnapshotService.failureSnapshotAvailabilityForResponse(RuntimeViewMapper.run(run),
                repositories == null ? null : repositories.stream().map(RuntimeViewMapper::repository).toList(), authorization,
                includeLiveAvailability);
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
        return gateReads.findCurrentGate(runId);
    }

    @Override
    public Map<UUID, GateInstanceEntity> findCurrentGates(Collection<UUID> runIds) {
        return runReads.findCurrentGates(runIds);
    }

    @Override
    public List<GateInstanceEntity> findGateInbox(User user) {
        return gateReads.findGateInbox(user);
    }

    @Override
    public InputGatePermissionsResult findInputGatePermissions(UUID gateId, User user) {
        return gateReads.findInputGatePermissions(gateId, user);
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
        return gateCommandStatus.find(gateId, commandId, user);
    }

    @Override
    public List<GateWithChatResult> findGatesWithChatByRunId(UUID runId) {
        return gateReads.findGatesWithChatByRunId(runId);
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
