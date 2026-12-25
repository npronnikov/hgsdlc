package ru.hgd.sdlc.adapters.rest.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.AuditPageView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.GateChatView;
import ru.hgd.sdlc.application.execution.result.RunLaunchParams;
import ru.hgd.sdlc.application.execution.support.RunUserFileManifest;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.ArtifactView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.AuditView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.GateView;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.NodeView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.RunView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.RepositoryView;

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
            RunView run,
            GateView currentGate,
            UUID teamId,
            String teamName,
            List<RepositoryView> repositories,
            List<String> retryableNodeErrorCodes,
            boolean includeAcpProcessMetadata,
            Boolean failureSnapshotAvailable
    ) {
        return RuntimeController.RunResponse.from(
                run,
                toGateSummaryResponse(currentGate),
                null,
                snapshotJson.parse(run.modelResolutionJson()),
                snapshotJson.parse(run.tokenUsageJson()),
                teamId,
                teamName,
                runRepositories(repositories),
                snapshotJson.mcpWarnings(run.mcpSnapshotJson()),
                retryableNodeErrorCodes,
                includeAcpProcessMetadata,
                userFiles(run),
                failureSnapshotAvailable,
                null
        );
    }

    public RuntimeController.RunResponse toRunResponseWithFlowSnapshot(
            RunView run,
            GateView currentGate,
            UUID teamId,
            String teamName,
            List<RepositoryView> repositories,
            List<String> retryableNodeErrorCodes,
            boolean includeAcpProcessMetadata,
            Boolean failureSnapshotAvailable,
            String workerId
    ) {
        return RuntimeController.RunResponse.from(
                run,
                toGateSummaryResponse(currentGate),
                snapshotJson.parse(run.flowSnapshotJson()),
                snapshotJson.parse(run.modelResolutionJson()),
                snapshotJson.parse(run.tokenUsageJson()),
                teamId,
                teamName,
                runRepositories(repositories),
                snapshotJson.mcpWarnings(run.mcpSnapshotJson()),
                retryableNodeErrorCodes,
                includeAcpProcessMetadata,
                userFiles(run),
                failureSnapshotAvailable,
                workerId
        );
    }

    private List<String> userFiles(RunView run) {
        return RunUserFileManifest.parseUserFileEntries(run.contextFileManifestJson());
    }

    private List<RuntimeController.RunRepositoryResponse> runRepositories(List<RepositoryView> repositories) {
        if (repositories == null) {
            return List.of();
        }
        return repositories.stream()
                .map(RuntimeController.RunRepositoryResponse::from)
                .toList();
    }

    public RuntimeController.GateSummaryResponse toGateSummaryResponse(GateChatView gateWithChat) {
        if (gateWithChat == null) {
            return null;
        }
        return toGateSummaryResponse(
                gateWithChat.gate(),
                gateWithChat.chatConversationId(),
                gateWithChat.chatTitle()
        );
    }

    public RuntimeController.GateSummaryResponse toGateSummaryResponse(GateView gate) {
        return toGateSummaryResponse(gate, null, null);
    }

    private RuntimeController.GateSummaryResponse toGateSummaryResponse(
            GateView gate,
            UUID chatConversationId,
            String chatTitle
    ) {
        if (gate == null) {
            return null;
        }
        var payload = !gate.canOpen() || gate.gateKind() == GateKind.AI_CLARIFICATION ? new GatePayloadView(null, null)
                : publicGatePayload(gate.payloadJson());
        return new RuntimeController.GateSummaryResponse(
                gate.id(),
                gate.runId(),
                gate.nodeExecutionId(),
                gate.nodeId(),
                gate.gateKind().name().toLowerCase(),
                gate.status().name().toLowerCase(),
                gate.assigneeRole(),
                payload.payload(),
                gate.openedAt(),
                gate.closedAt(),
                gate.resourceVersion(),
                gate.canOpen() ? chatConversationId : null,
                gate.canOpen() ? chatTitle : null,
                payload.latestCommandId(),
                gate.canOpen(),
                gate.waitingRoles()
        );
    }

    public RuntimeController.NodeExecutionResponse toNodeExecutionResponse(NodeView execution) {
        return RuntimeController.NodeExecutionResponse.from(execution, snapshotJson.parse(execution.tokenUsageJson()));
    }

    public RuntimeController.ArtifactResponse toArtifactResponse(ArtifactView artifact) {
        return RuntimeController.ArtifactResponse.from(artifact);
    }

    public RuntimeController.AuditEventResponse toAuditEventResponse(AuditView event) {
        return new RuntimeController.AuditEventResponse(
                event.id(),
                event.runId(),
                event.nodeExecutionId(),
                event.gateId(),
                event.sequenceNo(),
                event.eventType(),
                event.eventTime(),
                event.actorType().name().toLowerCase(),
                event.actorId(),
                snapshotJson.parse(event.payloadJson())
        );
    }

    public RuntimeController.AuditQueryResponse toAuditQueryResponse(AuditPageView result) {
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
