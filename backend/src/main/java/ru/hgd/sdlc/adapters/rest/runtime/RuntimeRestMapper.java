package ru.hgd.sdlc.adapters.rest.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.command.*;
import ru.hgd.sdlc.application.execution.result.*;
import ru.hgd.sdlc.application.execution.support.RunUserFileManifest;
import ru.hgd.sdlc.domain.execution.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Component
public class RuntimeRestMapper {
    private final RunSnapshotJson snapshotJson;

    public RuntimeRestMapper(ObjectMapper objectMapper) {
        this.snapshotJson = new RunSnapshotJson(objectMapper);
    }

    public PurgeRunsBeforeCommand toPurgeRunsBeforeCommand(RuntimeController.RunPurgeRequest request, String requestedBy) {
        return new PurgeRunsBeforeCommand(
                request == null ? null : request.deleteBefore(),
                request != null && Boolean.TRUE.equals(request.dryRun()),
                requestedBy,
                request != null && Boolean.TRUE.equals(request.includeBenchmarkRuns())
        );
    }

    public RuntimeController.RunLaunchParamsResponse toRunLaunchParamsResponse(RunLaunchParams params) {
        return new RuntimeController.RunLaunchParamsResponse(
                params.runId(),
                params.projectId(),
                params.flowCanonicalName(),
                params.flowId(),
                params.featureRequest(),
                params.aiSessionMode(),
                params.publishMode(),
                params.gateMode(),
                params.debugMode(),
                params.env(),
                params.outboundHookIds(),
                params.repositoryAliases(),
                params.flowRepositoryAlias(),
                params.repositoryBranchOverrides(),
                params.repositoryAliasMapping(),
                params.runModel(),
                params.externalGateBindings() == null ? Map.of() : params.externalGateBindings(),
                params.userFiles() == null ? List.of() : params.userFiles()
        );
    }

    public RuntimeController.RunResponse toRunResponse(
            RunEntity run,
            GateInstanceEntity currentGate,
            UUID teamId,
            String teamName,
            List<RunRepositoryEntity> repositories,
            List<String> retryableNodeErrorCodes,
            boolean includeAcpProcessMetadata,
            Boolean failureSnapshotAvailable
    ) {
        return RuntimeController.RunResponse.from(
                run,
                toGateSummaryResponse(currentGate),
                null,
                snapshotJson.parse(run.getModelResolutionJson()),
                snapshotJson.parse(run.getTokenUsageJson()),
                teamId,
                teamName,
                runRepositories(repositories),
                snapshotJson.mcpWarnings(run.getMcpSnapshotJson()),
                retryableNodeErrorCodes,
                includeAcpProcessMetadata,
                userFiles(run),
                failureSnapshotAvailable,
                null
        );
    }

    public RuntimeController.RunResponse toRunResponseWithFlowSnapshot(
            RunEntity run,
            GateInstanceEntity currentGate,
            UUID teamId,
            String teamName,
            List<RunRepositoryEntity> repositories,
            List<String> retryableNodeErrorCodes,
            boolean includeAcpProcessMetadata,
            Boolean failureSnapshotAvailable,
            String workerId
    ) {
        return RuntimeController.RunResponse.from(
                run,
                toGateSummaryResponse(currentGate),
                snapshotJson.parse(run.getFlowSnapshotJson()),
                snapshotJson.parse(run.getModelResolutionJson()),
                snapshotJson.parse(run.getTokenUsageJson()),
                teamId,
                teamName,
                runRepositories(repositories),
                snapshotJson.mcpWarnings(run.getMcpSnapshotJson()),
                retryableNodeErrorCodes,
                includeAcpProcessMetadata,
                userFiles(run),
                failureSnapshotAvailable,
                workerId
        );
    }

    private List<String> userFiles(RunEntity run) {
        return RunUserFileManifest.parseUserFileEntries(run.getContextFileManifestJson());
    }

    private List<RuntimeController.RunRepositoryResponse> runRepositories(List<RunRepositoryEntity> repositories) {
        if (repositories == null) {
            return List.of();
        }
        return repositories.stream()
                .map(RuntimeController.RunRepositoryResponse::from)
                .toList();
    }

    public RuntimeController.GateSummaryResponse toGateSummaryResponse(GateWithChatResult gateWithChat) {
        if (gateWithChat == null) {
            return null;
        }
        return toGateSummaryResponse(
                gateWithChat.gate(),
                gateWithChat.chatConversationId(),
                gateWithChat.chatTitle()
        );
    }

    public RuntimeController.GateSummaryResponse toGateSummaryResponse(GateInstanceEntity gate) {
        return toGateSummaryResponse(gate, null, null);
    }

    private RuntimeController.GateSummaryResponse toGateSummaryResponse(
            GateInstanceEntity gate,
            UUID chatConversationId,
            String chatTitle
    ) {
        if (gate == null) {
            return null;
        }
        var payload = gate.getGateKind() == GateKind.AI_CLARIFICATION ? new GatePayloadView(null, null)
                : publicGatePayload(gate.getPayloadJson());
        return new RuntimeController.GateSummaryResponse(
                gate.getId(),
                gate.getRunId(),
                gate.getNodeExecutionId(),
                gate.getNodeId(),
                gate.getGateKind().name().toLowerCase(),
                gate.getStatus().name().toLowerCase(),
                gate.getAssigneeRole(),
                payload.payload(),
                gate.getOpenedAt(),
                gate.getClosedAt(),
                gate.getResourceVersion(),
                chatConversationId,
                chatTitle,
                payload.latestCommandId()
        );
    }

    public RuntimeController.NodeExecutionResponse toNodeExecutionResponse(NodeExecutionEntity execution) {
        return RuntimeController.NodeExecutionResponse.from(execution, snapshotJson.parse(execution.getTokenUsageJson()));
    }

    public RuntimeController.ArtifactResponse toArtifactResponse(ru.hgd.sdlc.domain.execution.ArtifactVersionEntity artifact) {
        return RuntimeController.ArtifactResponse.from(artifact);
    }

    public SubmitInputCommand toSubmitInputCommand(RuntimeController.GateSubmitInputRequest request) {
        return new SubmitInputCommand(
                request.expectedGateVersion(),
                request.artifacts() == null ? List.of() : request.artifacts().stream()
                        .map((artifact) -> new SubmittedArtifact(
                                artifact.artifactKey(),
                                artifact.path(),
                                artifact.scope(),
                                artifact.contentBase64()
                        ))
                        .toList(),
                request.comment()
        );
    }

    public ApproveGateCommand toApproveGateCommand(RuntimeController.GateApproveRequest request) {
        return new ApproveGateCommand(
                request.expectedGateVersion(),
                request.comment(),
                request.reviewedArtifactVersionIds()
        );
    }

    public ReworkGateCommand toReworkGateCommand(RuntimeController.GateReworkRequest request) {
        return new ReworkGateCommand(
                request.expectedGateVersion(),
                request.comment(),
                request.instruction(),
                request.keepChanges(),
                request.sessionPolicy(),
                request.reviewedArtifactVersionIds(),
                request.reviewCommentsIncluded(),
                request.expectedDiscussionVersion(),
                request.manualInstruction(),
                request.selectedMessageIds(),
                request.selectedReviewSlotIds()
        );
    }

    public StartTakeoverCommand toStartTakeoverCommand(RuntimeController.GateTakeoverStartRequest request) {
        return new StartTakeoverCommand(
                request.expectedGateVersion(),
                request.comment(),
                request.takeoverMode()
        );
    }

    public CompleteTakeoverCommand toCompleteTakeoverCommand(RuntimeController.GateTakeoverContinueRequest request) {
        TakeoverCompletionMode completionMode = request.completionMode() != null
                ? TakeoverCompletionMode.fromApiValue(request.completionMode())
                : Boolean.TRUE.equals(request.withoutApproval())
                        ? TakeoverCompletionMode.RETURN_TO_GATE
                        : TakeoverCompletionMode.APPROVE_AND_CONTINUE;
        return new CompleteTakeoverCommand(
                request.expectedGateVersion(),
                request.comment(),
                request.expectedRemoteHeadSha(),
                Boolean.TRUE.equals(request.allowUnchangedTakeover()),
                completionMode
        );
    }

    public RuntimeController.GateActionResponse toGateActionResponse(GateActionResult result, String transition) {
        return toGateActionResponse(result, transition, null);
    }

    public RuntimeController.GateActionResponse toGateActionResponse(
            GateActionResult result,
            String transition,
            String completionMode
    ) {
        return RuntimeController.GateActionResponse.from(result.gate(), result.run(), transition, completionMode);
    }

    public RuntimeController.ChatMessageResponse toChatMessageResponse(GateChatMessageView msg) {
        return new RuntimeController.ChatMessageResponse(msg.id(), msg.role(), msg.content(), msg.createdAt());
    }

    public RuntimeController.GateChatModelsResponse toGateChatModelsResponse(GateChatModelStateResult result) {
        return new RuntimeController.GateChatModelsResponse(
                result.availableModels().stream()
                        .map(this::toModelResponse)
                        .toList(),
                result.currentModelId(),
                result.availableSessions().stream()
                        .map(this::toGateChatSessionResponse)
                        .toList(),
                result.currentSessionId(),
                result.dedicatedSession()
        );
    }

    private RuntimeController.GateChatSessionResponse toGateChatSessionResponse(GateChatSessionInfoResult session) {
        return new RuntimeController.GateChatSessionResponse(
                session.sessionId(),
                session.nodeExecutionId(),
                session.nodeId(),
                session.attemptNo(),
                session.startedAt(),
                session.label()
        );
    }

    private RuntimeController.ModelResponse toModelResponse(GateChatModelInfoResult model) {
        return new RuntimeController.ModelResponse(model.modelId(), model.name(), model.description());
    }

    public RuntimeController.AskResponse toAskResponse(GateAskResult result) {
        return new RuntimeController.AskResponse(result.answer());
    }

    public RuntimeController.AuditEventResponse toAuditEventResponse(AuditEventEntity event) {
        return new RuntimeController.AuditEventResponse(
                event.getId(),
                event.getRunId(),
                event.getNodeExecutionId(),
                event.getGateId(),
                event.getSequenceNo(),
                event.getEventType(),
                event.getEventTime(),
                event.getActorType().name().toLowerCase(),
                event.getActorId(),
                snapshotJson.parse(event.getPayloadJson())
        );
    }

    public RuntimeController.AuditQueryResponse toAuditQueryResponse(AuditQueryResult result) {
        return new RuntimeController.AuditQueryResponse(
                result.events().stream().map(this::toAuditEventResponse).toList(),
                result.nextCursor(),
                result.hasMore()
        );
    }

    public RuntimeController.RunPurgeResponse toRunPurgeResponse(PurgeRunsBeforeResult result) {
        return new RuntimeController.RunPurgeResponse(
                result.candidateRunCount(),
                result.workspaceDirectoryCount(),
                result.protectedRunCount()
        );
    }

    public RuntimeController.AcpRuntimeStatusResponse toAcpRuntimeStatusResponse(
            AcpRuntimeStatusSnapshot snapshot, RuntimeController.WorkerMeasurement measurement) {
        return new RuntimeController.AcpRuntimeStatusResponse(
                snapshot.maxLiveProcesses(),
                snapshot.liveProcesses(),
                snapshot.byAgent(),
                snapshot.processes().stream()
                        .map(process -> new RuntimeController.AcpRuntimeProcessResponse(
                                process.runId(),
                                process.codingAgent(),
                                process.command(),
                                process.status()
                        ))
                        .toList(),
                snapshot.assistantLiveProcesses(),
                snapshot.benchmarkLiveSessions(),
                snapshot.configuredThreads(),
                RuntimeController.AcpPoolResponse.from(snapshot.pool()),
                measurement
        );
    }

    public RuntimeController.WorkspaceCleanupStatusResponse toWorkspaceCleanupStatusResponse(
            List<RunWorkspaceCleanupLogEntity> logEntries,
            DiskSpaceInfo diskSpace,
            RuntimeController.WorkerMeasurement measurement
    ) {
        return new RuntimeController.WorkspaceCleanupStatusResponse(
                logEntries.stream().map(this::toWorkspaceCleanupLogEntryResponse).toList(),
                diskSpace == null ? null : toDiskSpaceResponse(diskSpace),
                measurement
        );
    }

    private RuntimeController.WorkspaceCleanupLogEntryResponse toWorkspaceCleanupLogEntryResponse(
            RunWorkspaceCleanupLogEntity entry
    ) {
        return new RuntimeController.WorkspaceCleanupLogEntryResponse(
                entry.getRunId(),
                entry.getRunStatus().name().toLowerCase(),
                entry.getSizeBytes(),
                entry.getReason().name().toLowerCase(),
                entry.getCleanedAt(),
                entry.getTriggeredBy()
        );
    }

    private RuntimeController.DiskSpaceResponse toDiskSpaceResponse(DiskSpaceInfo diskSpace) {
        return new RuntimeController.DiskSpaceResponse(diskSpace.freeBytes(), diskSpace.totalBytes());
    }

    private GatePayloadView publicGatePayload(String rawJson) {
        if (!(snapshotJson.parse(rawJson) instanceof Map<?, ?> stored)) return new GatePayloadView(null, null);

        var payload = new LinkedHashMap<>(stored);
        Object workerCommands = payload.remove("worker_commands");
        payload.remove("finalization_intent");
        payload.remove("confirmed_comment_contexts");
        payload.remove("takeover_completion_request_id");
        UUID latestCommand = null;
        if (workerCommands instanceof List<?> entries && !entries.isEmpty()
                && entries.getLast() instanceof Map<?, ?> entry && entry.get("command_id") instanceof String id) {
            try {
                latestCommand = UUID.fromString(id);
            } catch (IllegalArgumentException ignored) {
                // Older or incompatible snapshots may have no public identifier.
            }
        }
        return new GatePayloadView(payload, latestCommand);
    }

    private record GatePayloadView(Map<?, ?> payload, UUID latestCommandId) {}
}
