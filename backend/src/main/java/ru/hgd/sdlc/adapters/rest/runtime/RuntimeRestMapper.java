package ru.hgd.sdlc.adapters.rest.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.command.*;
import ru.hgd.sdlc.application.execution.result.*;
import ru.hgd.sdlc.application.execution.support.RunUserFileManifest;
import ru.hgd.sdlc.domain.execution.*;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Component
public class RuntimeRestMapper {
    private final ObjectMapper objectMapper;

    public RuntimeRestMapper(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public CreateRunCommand toCreateRunCommand(
            RuntimeController.RunCreateRequest request,
            UUID projectId,
            RunLaunchSource launchSource
    ) {
        return new CreateRunCommand(
                projectId,
                null,
                request.flowCanonicalName(),
                request.featureRequest(),
                launchSource.apiValue(),
                request.aiSessionMode(),
                request.publishMode(),
                request.gateMode(),
                request.workBranch(),
                request.env(),
                request.outboundHooks() == null ? List.of() : request.outboundHooks().stream()
                        .map(hook -> new RunOutboundHookEntry(hook.hookId()))
                        .toList(),
                request.debugMode(),
                null,
                null,
                request.repositoryAliases(),
                request.repositoryAliasMapping(),
                request.flowRepositoryAlias(),
                request.repositoryBranchOverrides(),
                request.runModel(),
                request.confirmModelReplacements(),
                modelReplacements(request.confirmedModelReplacements()),
                userFilePayloads(request.userFiles()),
                request.externalGateBindings(),
                request.expectedDraftResourceVersion(),
                modelCatalogConfirmation(request.modelCatalogConfirmation())
        );
    }

    private RunModelCatalogConfirmation modelCatalogConfirmation(RuntimeController.ModelCatalogConfirmationRequest request) {
        return request == null ? null : new RunModelCatalogConfirmation(
                request.schemaVersion(), request.profileKey(), request.catalogRevision());
    }

    private List<UserFilePayload> userFilePayloads(List<RuntimeController.UserFileRequest> userFiles) {
        if (userFiles == null) {
            return List.of();
        }
        return userFiles.stream()
                .map(file -> {
                    if (file == null) {
                        throw new ValidationException("invalid content_base64 for user file: null");
                    }
                    return new UserFilePayload(file.name(), file.contentBase64());
                })
                .toList();
    }

    private List<RunModelReplacementEntry> modelReplacements(
            List<RuntimeController.ConfirmedModelReplacementRequest> replacements
    ) {
        if (replacements == null) {
            return List.of();
        }
        return replacements.stream()
                .filter(java.util.Objects::nonNull)
                .map(item -> new RunModelReplacementEntry(
                        item.nodeId(),
                        item.configuredModel(),
                        item.effectiveModel()
                ))
                .toList();
    }

    public PurgeRunsBeforeCommand toPurgeRunsBeforeCommand(RuntimeController.RunPurgeRequest request, String requestedBy) {
        return new PurgeRunsBeforeCommand(
                request == null ? null : request.deleteBefore(),
                request != null && Boolean.TRUE.equals(request.dryRun()),
                requestedBy,
                request != null && Boolean.TRUE.equals(request.includeBenchmarkRuns())
        );
    }

    public RuntimeController.RunCreateResponse toRunCreateResponse(RunEntity run) {
        return new RuntimeController.RunCreateResponse(
                run.getId(),
                run.getStatus().name().toLowerCase(),
                run.getFlowCanonicalName(),
                run.getAiSessionMode() == null ? null : run.getAiSessionMode().apiValue(),
                run.getRunSessionId(),
                run.getResourceVersion(),
                mcpWarnings(run.getMcpSnapshotJson()),
                parseJson(run.getModelResolutionJson())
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
                parseJson(run.getModelResolutionJson()),
                parseJson(run.getTokenUsageJson()),
                teamId,
                teamName,
                runRepositories(repositories),
                mcpWarnings(run.getMcpSnapshotJson()),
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
                parseJson(run.getFlowSnapshotJson()),
                parseJson(run.getModelResolutionJson()),
                parseJson(run.getTokenUsageJson()),
                teamId,
                teamName,
                runRepositories(repositories),
                mcpWarnings(run.getMcpSnapshotJson()),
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
        return RuntimeController.NodeExecutionResponse.from(execution, parseJson(execution.getTokenUsageJson()));
    }

    public RuntimeController.ArtifactResponse toArtifactResponse(ru.hgd.sdlc.domain.execution.ArtifactVersionEntity artifact) {
        return RuntimeController.ArtifactResponse.from(artifact);
    }

    public RuntimeController.ArtifactContentResponse toArtifactContentResponse(ArtifactContentResult result) {
        return new RuntimeController.ArtifactContentResponse(
                result.artifact().getId(),
                result.artifact().getRunId(),
                result.artifact().getArtifactKey(),
                result.artifact().getPath(),
                result.content()
        );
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

    public RuntimeController.GateChangesResponse toGateChangesResponse(GateChangesResult result) {
        return new RuntimeController.GateChangesResponse(
                result.gateId(),
                result.runId(),
                result.gateKind(),
                result.gateStatus(),
                result.statusLabel(),
                result.gitChanges().stream()
                        .map(this::toGitChangeResponse)
                        .toList(),
                result.repositories().stream()
                        .map(repository -> new RunWorkspaceReadController.RepositoryChangesResponse(
                                repository.alias(),
                                repository.changes().stream().map(this::toGitChangeResponse).toList(),
                                repository.filesChanged(),
                                repository.addedLines(),
                                repository.removedLines()
                        ))
                        .toList(),
                result.runScopeChanges().stream()
                        .map((item) -> new RuntimeController.RunScopeChangeResponse(
                                item.path(),
                                item.status(),
                                item.sizeBytes(),
                                item.checksum()
                        ))
                        .toList(),
                new RuntimeController.GitSummaryResponse(
                        result.filesChanged(),
                        result.addedLines(),
                        result.removedLines(),
                        result.statusLabel()
                ),
                result.focusFilePath(),
                result.reviewBaseHeadSha(),
                result.reviewHeadSha()
        );
    }

    public RunWorkspaceReadController.GitChangeResponse toGitChangeResponse(GitChangeEntry item) {
        return new RunWorkspaceReadController.GitChangeResponse(
                item.repoAlias(),
                item.path(),
                item.workspacePath(),
                item.status(),
                item.added(),
                item.removed(),
                item.binary(),
                item.produced()
        );
    }

    public RuntimeController.GateDiffResponse toGateDiffResponse(GateDiffResult result) {
        return new RuntimeController.GateDiffResponse(
                result.gateId(),
                result.runId(),
                result.path(),
                result.patch(),
                result.originalContent(),
                result.modifiedContent(),
                result.binary(),
                result.tooLarge(),
                result.deleted(),
                result.repositoryAlias(),
                result.filePath(),
                result.baseSha(),
                result.headSha(),
                result.workingTree(), result.artifactContext() == null ? null : new RuntimeController.ArtifactContextResponse(
                        result.artifactContext().workspacePath(), result.artifactContext().contentSha256(),
                        result.artifactContext().producerNodeId(), result.artifactContext().producerNodeExecutionId(),
                        result.artifactContext().producerAttemptNo())
        );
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
                parseJson(event.getPayloadJson())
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

    private Object parseJson(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(rawJson, Object.class);
        } catch (Exception ex) {
            return rawJson;
        }
    }

    private GatePayloadView publicGatePayload(String rawJson) {
        if (!(parseJson(rawJson) instanceof Map<?, ?> stored)) return new GatePayloadView(null, null);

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

    private Object mcpWarnings(String rawJson) {
        Object parsed = parseJson(rawJson);
        if (parsed instanceof java.util.Map<?, ?> map && map.get("warnings") instanceof List<?> warnings) {
            return warnings;
        }
        return List.of();
    }
}
