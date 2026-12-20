package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.result.AcpRuntimeStatusSnapshot;
import ru.hgd.sdlc.application.execution.result.DiskSpaceInfo;
import ru.hgd.sdlc.application.execution.result.WorkspaceCleanupLogView;
import ru.hgd.sdlc.application.execution.result.WorkspaceCleanupQueueStatus;
import ru.hgd.sdlc.domain.serverstate.WorkerObservation;

import java.util.List;

public interface RuntimeMonitoringQuery {
    AcpStatus acp(String workerId, String authorization);

    WorkspaceCleanup workspaceCleanup(String workerId, String authorization);

    List<WorkspaceCleanupLogView> workspaceCleanupLog(String workerId);

    List<WorkspaceCleanupQueueStatus> workspaceCleanupQueue();

    record AcpStatus(AcpRuntimeStatusSnapshot value, WorkerObservation<AcpRuntimeStatusSnapshot> worker) {}

    record WorkspaceCleanup(List<WorkspaceCleanupLogView> log, DiskSpaceInfo disk,
                            WorkerObservation<DiskSpaceInfo> worker) {}
}
