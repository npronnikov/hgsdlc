package ru.hgd.sdlc.application.execution.event;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** The authorized, bounded Run view used by Web UI and IDE event consumers. */
public record RunProjection(
        int schemaVersion,
        UUID runId,
        UUID projectId,
        String projectName,
        long revision,
        String status,
        String currentNodeId,
        String queuedReason,
        UUID queuedGateId,
        Instant createdAt,
        Instant startedAt,
        Instant finishedAt,
        Instant clearedAt,
        String createdBy,
        String flowCanonicalName,
        String launchSource,
        boolean debugMode,
        String targetBranch,
        String workBranch,
        String publishMode,
        String publishStatus,
        String publishErrorStep,
        String errorCode,
        String workerId,
        String featureRequestPreview,
        long resourceVersion,
        @JsonInclude(JsonInclude.Include.NON_NULL) Long auditCount,
        Gate currentGate,
        @JsonInclude(JsonInclude.Include.NON_NULL) List<Attempt> attempts,
        @JsonInclude(JsonInclude.Include.NON_NULL) Boolean attemptsComplete,
        List<Repository> repositories,
        boolean repositoriesComplete,
        @JsonInclude(JsonInclude.Include.NON_NULL) SectionRevisions sectionRevisions,
        @JsonInclude(JsonInclude.Include.NON_NULL) Set<RunChangeKind> changes
) {
    public RunProjection withChildren(Gate gate, List<Attempt> nodes, Boolean nodesComplete,
                                      List<Repository> repos, boolean reposComplete, Long audit) {
        return new RunProjection(schemaVersion, runId, projectId, projectName, revision, status, currentNodeId,
                queuedReason, queuedGateId, createdAt, startedAt, finishedAt, clearedAt, createdBy, flowCanonicalName,
                launchSource, debugMode, targetBranch, workBranch, publishMode, publishStatus, publishErrorStep,
                errorCode, workerId, featureRequestPreview, resourceVersion, audit, gate, nodes, nodesComplete, repos,
                reposComplete, sectionRevisions, changes);
    }

    public RunProjection withChanges(Set<RunChangeKind> kinds) {
        return new RunProjection(schemaVersion, runId, projectId, projectName, revision, status, currentNodeId,
                queuedReason, queuedGateId, createdAt, startedAt, finishedAt, clearedAt, createdBy, flowCanonicalName,
                launchSource, debugMode, targetBranch, workBranch, publishMode, publishStatus, publishErrorStep,
                errorCode, workerId, featureRequestPreview, resourceVersion, auditCount, currentGate, attempts,
                attemptsComplete, repositories, repositoriesComplete, sectionRevisions, kinds);
    }

    public record SectionRevisions(int schemaVersion, long gate, long audit, long externalGate,
                                   long outboundHooks, long pullRequests) {}

    public record Gate(UUID gateId, UUID nodeExecutionId, String nodeId, String gateKind,
                       String status, String assigneeRole, Instant openedAt, Instant closedAt, long resourceVersion) {}

    public record Attempt(UUID nodeExecutionId, String nodeId, String nodeKind, int attemptNo,
                          String status, Boolean currentLine, Instant startedAt, Instant finishedAt,
                          String errorCode, String requestedModel, String effectiveModel, long resourceVersion) {}

    public record Repository(String alias, String publishStatus, String pushStatus, String prStatus,
                             String publishCommitSha, Integer prNumber, long resourceVersion) {}
}
