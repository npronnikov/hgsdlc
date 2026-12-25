package ru.hgd.sdlc.application.execution.result;

import ru.hgd.sdlc.domain.execution.AcpProcessStatus;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.ArtifactKind;
import ru.hgd.sdlc.domain.execution.ArtifactScope;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunGateMode;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;
import ru.hgd.sdlc.domain.execution.RunScheduleOverlapStrategy;
import ru.hgd.sdlc.domain.execution.RunScheduleStatus;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Detached read projections for the public runtime and owner-facing transports. */
public final class RuntimeViews {
    private RuntimeViews() {}

    public record RunView(UUID id, UUID projectId, String targetBranch, String flowCanonicalName,
                          String flowSnapshotJson, String modelResolutionJson, String mcpSnapshotJson,
                          RunLaunchSource launchSource, AiSessionMode aiSessionMode, String runSessionId,
                          AcpProcessStatus acpProcessStatus, Instant acpProcessStartedAt,
                          Instant acpProcessLastSeenAt, String acpProcessCommand, Long acpProcessPid,
                          RunPublishMode publishMode, String workBranch, RunPublishStatus publishStatus,
                          String publishErrorStep, RunStatus status, String queuedReason, UUID queuedGateId,
                          String currentNodeId, String featureRequest, String contextFileManifestJson,
                          String workspaceRoot, String errorCode, String errorMessage, String tokenUsageJson,
                          boolean debugMode, RunGateMode gateMode, String createdBy, Instant createdAt,
                          Instant startedAt, Instant finishedAt, Instant clearedAt, long resourceVersion,
                          boolean benchmarkProtected, boolean perAttemptCheckpoints) {}

    public record GateView(UUID id, UUID runId, UUID nodeExecutionId, String nodeId, GateKind gateKind,
                           GateStatus status, String assigneeRole, String payloadJson, Integer clarificationTurn,
                           Instant openedAt, Instant closedAt, long resourceVersion,
                           boolean canOpen, List<String> waitingRoles) {}

    public record NodeView(UUID id, UUID runId, String nodeId, String nodeKind, int attemptNo, Boolean currentLine,
                           NodeExecutionStatus status, Instant startedAt, Instant finishedAt, String errorCode,
                           String errorMessage, String preAttemptSha, String checkpointRef,
                           Instant preAttemptCreatedAt, String agentSessionId, String effectiveModel,
                           String requestedModel, String stepSummaryJson, String tokenUsageJson,
                           String clarificationStateJson, Long clarificationActiveMillis, long resourceVersion) {}

    public record RepositoryView(UUID id, UUID runId, UUID projectRepositoryId, String alias, String repoUrl,
                                 String targetBranch, String workBranch, String baseHeadSha, int selectionOrder,
                                 RunPublishStatus publishStatus, RunPublishStatus pushStatus,
                                 RunPublishStatus prStatus, String publishCommitSha, String prUrl,
                                 Integer prNumber, Instant createdAt, Instant updatedAt, long resourceVersion) {}

    public record ArtifactView(UUID id, UUID runId, String nodeId, String artifactKey, UUID nodeExecutionId,
                               String identityKey, String path, ArtifactScope scope, ArtifactKind kind,
                               String checksum, Long sizeBytes, int versionNo, Instant createdAt) {}

    public record AuditView(UUID id, UUID runId, UUID nodeExecutionId, UUID gateId, long sequenceNo,
                            String eventType, Instant eventTime, ActorType actorType, String actorId,
                            String payloadJson) {}

    public record ScheduleView(UUID id, UUID projectId, String flowCanonicalName, String targetBranch,
                               String featureRequest, AiSessionMode aiSessionMode, RunPublishMode publishMode,
                               RunGateMode gateMode, String workBranch, String envJson, String outboundHooksJson,
                               String repositoryAliasesJson, String repositoryAliasMappingJson,
                               String flowRepositoryAlias, String repositoryBranchOverridesJson, boolean debugMode,
                               String cronExpr, String timezone, RunScheduleOverlapStrategy overlapStrategy,
                               RunScheduleStatus status, boolean queueOnePending, Instant nextFireAt,
                               Instant lastFireAt, UUID lastRunId, String lastRunStatus,
                               String externalGateBindingsJson, String lastLaunchErrorCode,
                               String lastLaunchErrorMessage, String createdBy, Instant createdAt,
                               Instant updatedAt, long resourceVersion) {}

    public record GateChatView(GateView gate, UUID chatConversationId, String chatTitle) {}

    public record AuditPageView(List<AuditView> events, Long nextCursor, boolean hasMore) {
        public AuditPageView { events = List.copyOf(events); }
    }
}
