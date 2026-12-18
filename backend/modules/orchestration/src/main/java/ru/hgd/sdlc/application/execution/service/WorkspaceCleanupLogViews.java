package ru.hgd.sdlc.application.execution.service;

import ru.hgd.sdlc.application.execution.port.out.RunWorkspaceCleanupLogRepository;
import ru.hgd.sdlc.application.execution.result.WorkspaceCleanupLogView;
import ru.hgd.sdlc.domain.execution.RunWorkspaceCleanupLogEntity;

import java.util.List;

public class WorkspaceCleanupLogViews {
    private final RunWorkspaceCleanupLogRepository log;

    public WorkspaceCleanupLogViews(RunWorkspaceCleanupLogRepository log) {
        this.log = log;
    }

    public List<WorkspaceCleanupLogView> recent() {
        return log.findTop100ByOrderByCleanedAtDescIdDesc().stream().map(entry -> view(entry, null)).toList();
    }

    public List<WorkspaceCleanupLogView> recentWithOwners(String workerId) {
        return log.findRecentWithOwners(workerId).stream().map(entry -> view(entry.log(), entry.workerId())).toList();
    }

    public static WorkspaceCleanupLogView view(RunWorkspaceCleanupLogEntity entry, String workerId) {
        return new WorkspaceCleanupLogView(entry.getRunId(), entry.getRunStatus(), entry.getSizeBytes(),
                entry.getReason() == null ? null : entry.getReason().name(), entry.getCleanedAt(),
                entry.getTriggeredBy(), workerId);
    }
}
