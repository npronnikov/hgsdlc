package ru.hgd.sdlc.application.serverstate.service;

import org.springframework.beans.factory.ObjectProvider;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.in.RuntimeMonitoringQuery;
import ru.hgd.sdlc.application.execution.port.out.RunWorkspaceCleanupLogRepository;
import ru.hgd.sdlc.application.serverstate.port.in.LegacyRuntimeMonitoring;

public class RuntimeMonitoringService implements RuntimeMonitoringQuery {
    private final ObjectProvider<WorkerLiveObservability> live;
    private final ObjectProvider<LegacyRuntimeMonitoring> legacy;
    private final RunWorkspaceCleanupLogRepository cleanupLog;

    public RuntimeMonitoringService(ObjectProvider<WorkerLiveObservability> live,
            ObjectProvider<LegacyRuntimeMonitoring> legacy, RunWorkspaceCleanupLogRepository cleanupLog) {
        this.live = live;
        this.legacy = legacy;
        this.cleanupLog = cleanupLog;
    }

    @Override
    public AcpStatus acp(String workerId, String authorization) {
        var observability = live.getIfAvailable();
        if (observability == null) {
            return new AcpStatus(requireLegacy().getAcpProcessesStatus(), null);
        }
        var measured = observability.acp(workerId, authorization);
        return new AcpStatus(measured.value(), measured);
    }

    @Override
    public WorkspaceCleanup workspaceCleanup(String workerId, String authorization) {
        var log = cleanupLog.findTop100ByOrderByCleanedAtDescIdDesc();
        var observability = live.getIfAvailable();
        if (observability == null) {
            return new WorkspaceCleanup(log, requireLegacy().getWorkspaceDiskSpace(), null);
        }
        if (workerId == null) {
            return new WorkspaceCleanup(log, null, null);
        }
        var measured = observability.disk(workerId, authorization);
        return new WorkspaceCleanup(log, measured.value(), measured);
    }

    private LegacyRuntimeMonitoring requireLegacy() {
        var monitoring = legacy.getIfAvailable();
        if (monitoring == null) {
            throw new RunWorkerUnavailableException("The selected worker is unavailable");
        }
        return monitoring;
    }
}
