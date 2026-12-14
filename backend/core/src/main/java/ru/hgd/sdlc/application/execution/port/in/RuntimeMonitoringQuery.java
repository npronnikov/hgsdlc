package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.result.AcpRuntimeStatusSnapshot;
import ru.hgd.sdlc.application.execution.result.DiskSpaceInfo;
import ru.hgd.sdlc.domain.execution.RunWorkspaceCleanupLogEntity;
import ru.hgd.sdlc.domain.execution.RunWorkspaceCleanupLogEntity.WithOwner;
import ru.hgd.sdlc.domain.serverstate.WorkerObservation;

import java.util.List;

public interface RuntimeMonitoringQuery {
    AcpStatus acp(String workerId, String authorization);

    WorkspaceCleanup workspaceCleanup(String workerId, String authorization);

    List<WithOwner> workspaceCleanupLog(String workerId);

    record AcpStatus(AcpRuntimeStatusSnapshot value, WorkerObservation<AcpRuntimeStatusSnapshot> worker) {}

    record WorkspaceCleanup(List<RunWorkspaceCleanupLogEntity> log, DiskSpaceInfo disk,
                            WorkerObservation<DiskSpaceInfo> worker) {}
}
