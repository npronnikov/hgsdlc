package ru.hgd.sdlc.application.serverstate.service;

import ru.hgd.sdlc.application.execution.port.in.RuntimeMonitoringQuery;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceCleanupQueue;
import ru.hgd.sdlc.application.execution.result.WorkspaceCleanupQueueStatus;
import ru.hgd.sdlc.application.execution.service.WorkspaceCleanupLogViews;
import ru.hgd.sdlc.application.execution.result.WorkspaceCleanupLogView;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;

public class RuntimeMonitoringService implements RuntimeMonitoringQuery {
    private final WorkerLiveObservability live;
    private final WorkspaceCleanupLogViews cleanupLog;

    private final WorkspaceCleanupQueue cleanupQueue;

    public RuntimeMonitoringService(WorkerLiveObservability live, WorkspaceCleanupLogViews cleanupLog,
            WorkspaceCleanupQueue cleanupQueue) {
        this.live = live;
        this.cleanupLog = cleanupLog;
        this.cleanupQueue = cleanupQueue;
    }

    @Override
    public AcpStatus acp(String workerId, String authorization) {
        var measured = live.acp(workerId, authorization);
        return new AcpStatus(measured.value(), measured);
    }

    @Override
    public WorkspaceCleanup workspaceCleanup(String workerId, String authorization) {
        var log = cleanupLog.recent();
        if (workerId == null) {
            return new WorkspaceCleanup(log, null, null);
        }
        var measured = live.disk(workerId, authorization);
        return new WorkspaceCleanup(log, measured.value(), measured);
    }

    @Override
    public List<WorkspaceCleanupQueueStatus> workspaceCleanupQueue() {
        return cleanupQueue.diagnostics();
    }

    @Override
    public List<WorkspaceCleanupLogView> workspaceCleanupLog(String workerId) {
        if (workerId != null && (workerId.isBlank() || workerId.length() > 160)) {
            throw new ValidationException("worker_id must contain between 1 and 160 characters");
        }
        return cleanupLog.recentWithOwners(workerId);
    }
}
