package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.port.in.ExecutionAuditUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionFindUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionListUseCase;
import ru.hgd.sdlc.application.execution.result.AcpRuntimeStatusSnapshot;
import ru.hgd.sdlc.application.execution.result.DiskSpaceInfo;
import ru.hgd.sdlc.application.execution.result.RunLaunchParams;
import ru.hgd.sdlc.application.execution.result.RunPrStateView;
import ru.hgd.sdlc.application.execution.result.FailureSnapshotResult;
import ru.hgd.sdlc.application.execution.result.GateCommandStatusResult;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.execution.RunWorkspaceCleanupLogEntity;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ExecutionQueryUseCase extends ExecutionFindUseCase, ExecutionListUseCase, ExecutionAuditUseCase {
    ru.hgd.sdlc.application.execution.result.InputGatePermissionsResult findInputGatePermissions(
            UUID gateId, ru.hgd.sdlc.domain.auth.User user);

    GateCommandStatusResult findGateCommandStatus(UUID gateId, UUID commandId, User user);

    List<RunRepositoryEntity> findRunRepositories(UUID runId);

    Optional<String> findRunWorkerId(UUID runId);

    Optional<Long> findExecutionSettingsRevision();

    List<RunPrStateView> findRunPrStates(UUID runId, User user, String authorization);

    List<String> retryableNodeErrorCodes();

    boolean isFailureSnapshotAvailable(RunEntity run, List<RunRepositoryEntity> repositories, String authorization);

    Boolean failureSnapshotAvailabilityForResponse(RunEntity run, List<RunRepositoryEntity> repositories,
                                                   String authorization, boolean includeLiveAvailability);

    Optional<FailureSnapshotResult> findLatestFailureSnapshot(UUID runId);

    Optional<FailureSnapshotResult> findFailureSnapshotByRequest(UUID runId, String requestKey);

    AcpRuntimeStatusSnapshot getAcpProcessesStatus();

    List<RunWorkspaceCleanupLogEntity> findWorkspaceCleanupLog();

    DiskSpaceInfo getWorkspaceDiskSpace();

    RunLaunchParams findRunLaunchParams(UUID runId);
}
