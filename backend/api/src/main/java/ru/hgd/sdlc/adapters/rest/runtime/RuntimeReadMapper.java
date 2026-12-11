package ru.hgd.sdlc.adapters.rest.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import ru.hgd.sdlc.application.execution.result.AuditQueryResult;
import ru.hgd.sdlc.application.execution.result.GateWithChatResult;
import ru.hgd.sdlc.application.execution.result.RunLaunchParams;
import ru.hgd.sdlc.application.execution.support.RunUserFileManifest;
import ru.hgd.sdlc.domain.execution.ArtifactVersionEntity;
import ru.hgd.sdlc.domain.execution.AuditEventEntity;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public class RuntimeReadMapper {
    private final RunSnapshotJson snapshotJson;

    public RuntimeReadMapper(ObjectMapper objectMapper) {
        this.snapshotJson = new RunSnapshotJson(objectMapper);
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

    public RuntimeController.ArtifactResponse toArtifactResponse(ArtifactVersionEntity artifact) {
        return RuntimeController.ArtifactResponse.from(artifact);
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
