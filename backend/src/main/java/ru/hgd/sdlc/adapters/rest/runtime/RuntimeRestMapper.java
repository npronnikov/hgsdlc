package ru.hgd.sdlc.adapters.rest.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.command.*;
import ru.hgd.sdlc.application.execution.result.*;
import ru.hgd.sdlc.domain.execution.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@Component
public class RuntimeRestMapper extends RuntimeReadMapper {

    public RuntimeRestMapper(ObjectMapper objectMapper) {
        super(objectMapper);
    }

    public PurgeRunsBeforeCommand toPurgeRunsBeforeCommand(LegacyRuntimeController.RunPurgeRequest request, String requestedBy) {
        return new PurgeRunsBeforeCommand(
                request == null ? null : request.deleteBefore(),
                request != null && Boolean.TRUE.equals(request.dryRun()),
                requestedBy,
                request != null && Boolean.TRUE.equals(request.includeBenchmarkRuns())
        );
    }

    public SubmitInputCommand toSubmitInputCommand(LegacyRuntimeController.GateSubmitInputRequest request) {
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

    public ApproveGateCommand toApproveGateCommand(LegacyRuntimeController.GateApproveRequest request) {
        return new ApproveGateCommand(
                request.expectedGateVersion(),
                request.comment(),
                request.reviewedArtifactVersionIds()
        );
    }

    public ReworkGateCommand toReworkGateCommand(LegacyRuntimeController.GateReworkRequest request) {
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

    public StartTakeoverCommand toStartTakeoverCommand(LegacyRuntimeController.GateTakeoverStartRequest request) {
        return new StartTakeoverCommand(
                request.expectedGateVersion(),
                request.comment(),
                request.takeoverMode()
        );
    }

    public CompleteTakeoverCommand toCompleteTakeoverCommand(LegacyRuntimeController.GateTakeoverContinueRequest request) {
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

    public LegacyRuntimeController.GateActionResponse toGateActionResponse(GateActionResult result, String transition) {
        return toGateActionResponse(result, transition, null);
    }

    public LegacyRuntimeController.GateActionResponse toGateActionResponse(
            GateActionResult result,
            String transition,
            String completionMode
    ) {
        return LegacyRuntimeController.GateActionResponse.from(result.gate(), result.run(), transition, completionMode);
    }

    public LegacyRuntimeController.ChatMessageResponse toChatMessageResponse(GateChatMessageView msg) {
        return new LegacyRuntimeController.ChatMessageResponse(msg.id(), msg.role(), msg.content(), msg.createdAt());
    }

    public LegacyRuntimeController.GateChatModelsResponse toGateChatModelsResponse(GateChatModelStateResult result) {
        return new LegacyRuntimeController.GateChatModelsResponse(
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

    private LegacyRuntimeController.GateChatSessionResponse toGateChatSessionResponse(GateChatSessionInfoResult session) {
        return new LegacyRuntimeController.GateChatSessionResponse(
                session.sessionId(),
                session.nodeExecutionId(),
                session.nodeId(),
                session.attemptNo(),
                session.startedAt(),
                session.label()
        );
    }

    private LegacyRuntimeController.ModelResponse toModelResponse(GateChatModelInfoResult model) {
        return new LegacyRuntimeController.ModelResponse(model.modelId(), model.name(), model.description());
    }

    public LegacyRuntimeController.AskResponse toAskResponse(GateAskResult result) {
        return new LegacyRuntimeController.AskResponse(result.answer());
    }

    public LegacyRuntimeController.RunPurgeResponse toRunPurgeResponse(PurgeRunsBeforeResult result) {
        return new LegacyRuntimeController.RunPurgeResponse(
                result.candidateRunCount(),
                result.workspaceDirectoryCount(),
                result.protectedRunCount()
        );
    }

    public LegacyRuntimeController.AcpRuntimeStatusResponse toAcpRuntimeStatusResponse(
            AcpRuntimeStatusSnapshot snapshot, LegacyRuntimeController.WorkerMeasurement measurement) {
        return new LegacyRuntimeController.AcpRuntimeStatusResponse(
                snapshot.maxLiveProcesses(),
                snapshot.liveProcesses(),
                snapshot.byAgent(),
                snapshot.processes().stream()
                        .map(process -> new LegacyRuntimeController.AcpRuntimeProcessResponse(
                                process.runId(),
                                process.codingAgent(),
                                process.command(),
                                process.status()
                        ))
                        .toList(),
                snapshot.assistantLiveProcesses(),
                snapshot.benchmarkLiveSessions(),
                snapshot.configuredThreads(),
                LegacyRuntimeController.AcpPoolResponse.from(snapshot.pool()),
                measurement
        );
    }

    public LegacyRuntimeController.WorkspaceCleanupStatusResponse toWorkspaceCleanupStatusResponse(
            List<RunWorkspaceCleanupLogEntity> logEntries,
            DiskSpaceInfo diskSpace,
            LegacyRuntimeController.WorkerMeasurement measurement
    ) {
        return new LegacyRuntimeController.WorkspaceCleanupStatusResponse(
                logEntries.stream().map(this::toWorkspaceCleanupLogEntryResponse).toList(),
                diskSpace == null ? null : toDiskSpaceResponse(diskSpace),
                measurement
        );
    }

    private LegacyRuntimeController.WorkspaceCleanupLogEntryResponse toWorkspaceCleanupLogEntryResponse(
            RunWorkspaceCleanupLogEntity entry
    ) {
        return new LegacyRuntimeController.WorkspaceCleanupLogEntryResponse(
                entry.getRunId(),
                entry.getRunStatus().name().toLowerCase(),
                entry.getSizeBytes(),
                entry.getReason().name().toLowerCase(),
                entry.getCleanedAt(),
                entry.getTriggeredBy()
        );
    }

    private LegacyRuntimeController.DiskSpaceResponse toDiskSpaceResponse(DiskSpaceInfo diskSpace) {
        return new LegacyRuntimeController.DiskSpaceResponse(diskSpace.freeBytes(), diskSpace.totalBytes());
    }
}
