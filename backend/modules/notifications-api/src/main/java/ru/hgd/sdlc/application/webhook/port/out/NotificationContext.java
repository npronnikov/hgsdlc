package ru.hgd.sdlc.application.webhook.port.out;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Read/mutation and workflow-unlock contracts implemented by the domains owning Runs and projects. */
public interface NotificationContext {
    Optional<RunSnapshot> findRun(UUID runId);
    Optional<ProjectSettings> findProject(UUID projectId);
    ProjectSettings updateOutboundEnabled(UUID projectId, boolean enabled);
    void afterWorkflowUnlock(Runnable action);

    record RunSnapshot(UUID id, UUID projectId, String status, String flow, String publishMode,
                       String targetBranch, String workBranch, Instant startedAt, Instant finishedAt, String createdBy) {}
    record ProjectSettings(UUID id, String name, boolean outboundEnabled) {}
}
