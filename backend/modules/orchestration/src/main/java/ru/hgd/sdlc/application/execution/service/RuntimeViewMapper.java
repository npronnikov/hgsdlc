package ru.hgd.sdlc.application.execution.service;

import ru.hgd.sdlc.application.execution.result.RuntimeViews.RunView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.GateView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.NodeView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.RepositoryView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.ArtifactView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.AuditView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.ScheduleView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.AuditPageView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.GateChatView;
import ru.hgd.sdlc.application.execution.result.AuditQueryResult;
import ru.hgd.sdlc.application.execution.result.GateWithChatResult;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.execution.ArtifactVersionEntity;
import ru.hgd.sdlc.domain.execution.AuditEventEntity;
import ru.hgd.sdlc.domain.execution.RunScheduleEntity;

/** Converts owner-managed state into immutable, persistence-independent runtime projections. */
public final class RuntimeViewMapper {
    private RuntimeViewMapper() {}

    public static RunView run(RunEntity entity) {
        if (entity == null) return null;
        return new RunView(
                entity.getId(), entity.getProjectId(), entity.getTargetBranch(),
                entity.getFlowCanonicalName(), entity.getFlowSnapshotJson(), entity.getModelResolutionJson(),
                entity.getMcpSnapshotJson(), entity.getLaunchSource(), entity.getAiSessionMode(),
                entity.getRunSessionId(), entity.getAcpProcessStatus(), entity.getAcpProcessStartedAt(),
                entity.getAcpProcessLastSeenAt(), entity.getAcpProcessCommand(), entity.getAcpProcessPid(),
                entity.getPublishMode(), entity.getWorkBranch(), entity.getPublishStatus(),
                entity.getPublishErrorStep(), entity.getStatus(), entity.getQueuedReason(),
                entity.getQueuedGateId(), entity.getCurrentNodeId(), entity.getFeatureRequest(),
                entity.getContextFileManifestJson(), entity.getWorkspaceRoot(), entity.getErrorCode(),
                entity.getErrorMessage(), entity.getTokenUsageJson(), entity.isDebugMode(),
                entity.getGateMode(), entity.getCreatedBy(), entity.getCreatedAt(), entity.getStartedAt(),
                entity.getFinishedAt(), entity.getClearedAt(), entity.getResourceVersion(),
                entity.isBenchmarkProtected(), entity.usesPerAttemptCheckpoints());
    }

    public static GateView gate(GateInstanceEntity entity) {
        if (entity == null) return null;
        return new GateView(
                entity.getId(), entity.getRunId(), entity.getNodeExecutionId(), entity.getNodeId(),
                entity.getGateKind(), entity.getStatus(), entity.getAssigneeRole(), entity.getPayloadJson(),
                entity.getClarificationTurn(), entity.getOpenedAt(), entity.getClosedAt(),
                entity.getResourceVersion(), true, java.util.List.of());
    }

    public static NodeView node(NodeExecutionEntity entity) {
        if (entity == null) return null;
        return new NodeView(
                entity.getId(), entity.getRunId(), entity.getNodeId(), entity.getNodeKind(),
                entity.getAttemptNo(), entity.getCurrentLine(), entity.getStatus(), entity.getStartedAt(),
                entity.getFinishedAt(), entity.getErrorCode(), entity.getErrorMessage(),
                entity.getPreAttemptSha(), entity.getCheckpointRef(), entity.getPreAttemptCreatedAt(),
                entity.getAgentSessionId(), entity.getEffectiveModel(), entity.getRequestedModel(),
                entity.getStepSummaryJson(), entity.getTokenUsageJson(), entity.getClarificationStateJson(),
                entity.getClarificationActiveMillis(), entity.getResourceVersion());
    }

    public static RepositoryView repository(RunRepositoryEntity entity) {
        if (entity == null) return null;
        return new RepositoryView(
                entity.getId(), entity.getRunId(), entity.getProjectRepositoryId(), entity.getAlias(),
                entity.getRepoUrl(), entity.getTargetBranch(), entity.getWorkBranch(),
                entity.getBaseHeadSha(), entity.getSelectionOrder(), entity.getPublishStatus(),
                entity.getPushStatus(), entity.getPrStatus(), entity.getPublishCommitSha(), entity.getPrUrl(),
                entity.getPrNumber(), entity.getCreatedAt(), entity.getUpdatedAt(),
                entity.getResourceVersion());
    }

    public static ArtifactView artifact(ArtifactVersionEntity entity) {
        if (entity == null) return null;
        return new ArtifactView(
                entity.getId(), entity.getRunId(), entity.getNodeId(), entity.getArtifactKey(),
                entity.getNodeExecutionId(), entity.getIdentityKey(), entity.getPath(), entity.getScope(),
                entity.getKind(), entity.getChecksum(), entity.getSizeBytes(), entity.getVersionNo(),
                entity.getCreatedAt());
    }

    public static AuditView audit(AuditEventEntity entity) {
        if (entity == null) return null;
        return new AuditView(
                entity.getId(), entity.getRunId(), entity.getNodeExecutionId(), entity.getGateId(),
                entity.getSequenceNo(), entity.getEventType(), entity.getEventTime(), entity.getActorType(),
                entity.getActorId(), entity.getPayloadJson());
    }

    public static ScheduleView schedule(RunScheduleEntity entity) {
        if (entity == null) return null;
        return new ScheduleView(
                entity.getId(), entity.getProjectId(), entity.getFlowCanonicalName(),
                entity.getTargetBranch(), entity.getFeatureRequest(), entity.getAiSessionMode(),
                entity.getPublishMode(), entity.getGateMode(), entity.getWorkBranch(), entity.getEnvJson(),
                entity.getOutboundHooksJson(), entity.getRepositoryAliasesJson(),
                entity.getRepositoryAliasMappingJson(), entity.getFlowRepositoryAlias(),
                entity.getRepositoryBranchOverridesJson(), entity.isDebugMode(), entity.getCronExpr(),
                entity.getTimezone(), entity.getOverlapStrategy(), entity.getStatus(),
                entity.isQueueOnePending(), entity.getNextFireAt(), entity.getLastFireAt(),
                entity.getLastRunId(), entity.getLastRunStatus(), entity.getExternalGateBindingsJson(),
                entity.getLastLaunchErrorCode(), entity.getLastLaunchErrorMessage(), entity.getCreatedBy(),
                entity.getCreatedAt(), entity.getUpdatedAt(), entity.getResourceVersion());
    }

    public static GateChatView gateChat(GateWithChatResult result) {
        return result == null ? null : new GateChatView(gate(result.gate()), result.chatConversationId(), result.chatTitle());
    }

    public static AuditPageView auditPage(AuditQueryResult page) {
        if (page == null) return null;
        var events = page.events() == null ? java.util.List.<AuditView>of()
                : page.events().stream().map(RuntimeViewMapper::audit).toList();
        return new AuditPageView(events, page.nextCursor(), page.hasMore());
    }
}
