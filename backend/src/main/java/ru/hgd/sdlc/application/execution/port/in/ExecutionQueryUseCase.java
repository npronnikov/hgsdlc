package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.port.in.ExecutionAuditUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionFindUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionListUseCase;
import ru.hgd.sdlc.application.execution.result.AcpRuntimeStatusSnapshot;
import ru.hgd.sdlc.application.execution.result.DiskSpaceInfo;
import ru.hgd.sdlc.application.execution.result.RunLaunchParams;
import ru.hgd.sdlc.application.execution.result.RunPrStateView;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.execution.RunWorkspaceCleanupLogEntity;

import java.util.List;
import java.util.UUID;

public interface ExecutionQueryUseCase extends ExecutionFindUseCase, ExecutionListUseCase, ExecutionAuditUseCase {
    ru.hgd.sdlc.application.execution.result.InputGatePermissionsResult findInputGatePermissions(
            UUID gateId, ru.hgd.sdlc.domain.auth.User user);

    List<RunRepositoryEntity> findRunRepositories(UUID runId);

    List<RunPrStateView> findRunPrStates(UUID runId);

    List<String> retryableNodeErrorCodes();

    boolean isForcePublishAvailable(RunEntity run);

    AcpRuntimeStatusSnapshot getAcpProcessesStatus();

    List<RunWorkspaceCleanupLogEntity> findWorkspaceCleanupLog();

    DiskSpaceInfo getWorkspaceDiskSpace();

    RunLaunchParams findRunLaunchParams(UUID runId);
}
