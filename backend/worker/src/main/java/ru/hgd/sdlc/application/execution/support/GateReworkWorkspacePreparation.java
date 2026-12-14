package ru.hgd.sdlc.application.execution.support;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.command.GateReworkTransitionCommand;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RevisitDecision;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class GateReworkWorkspacePreparation {
    private final ObjectMapper objectMapper;
    private final RevisitWorkspaceService revisitWorkspaceService;

    public GateReworkTransitionCommand prepareTransition(RunEntity run, UUID nodeExecutionId, UUID gateId,
            RevisitDecision decision, String actorId, String reworkMode, String sessionPolicyRequested,
            List<UUID> reviewedArtifactVersionIds, String stepSummaryJson, long expectedGateVersion,
            GateStatus expectedGateStatus, GateKind expectedGateKind, long expectedRunVersion,
            long expectedNodeExecutionVersion, String expectedNodeKind,
            RevisitCheckpoint checkpoint, RevisitWorkspaceService.RevisitProgress progress) {
        String targetNodeId = TextUtil.trimToNull(decision.targetNodeId());
        if (targetNodeId == null) {
            throw new ValidationException("target_node_id is required for revisit");
        }
        String targetNodeKind = requireExecutableTargetKind(run, targetNodeId);

        RevisitWorkspaceService.PreparedRevisit preparedRevisit;
        if (progress != null) {
            preparedRevisit = revisitWorkspaceService.prepareOwnedRevisit(run, nodeExecutionId, targetNodeId,
                    decision.keepChanges(), checkpoint, progress);
        } else if (expectedGateKind == GateKind.HUMAN_INPUT) {
            preparedRevisit = revisitWorkspaceService.prepareInputGateRework(run, nodeExecutionId, targetNodeId,
                    decision.keepChanges());
        } else {
            preparedRevisit = revisitWorkspaceService.prepareRevisit(run, nodeExecutionId, targetNodeId,
                    decision.keepChanges(), checkpoint);
        }
        return new GateReworkTransitionCommand(
                run.getId(),
                gateId,
                nodeExecutionId,
                decision.sourceNodeId(),
                decision.sourceRoute(),
                targetNodeId,
                targetNodeKind,
                actorId,
                reworkMode,
                decision.comment(),
                decision.reworkInstruction(),
                decision.keepChanges(),
                sessionPolicyRequested,
                decision.sessionPolicy() == null ? null : decision.sessionPolicy().apiValue(),
                reviewedArtifactVersionIds,
                stepSummaryJson,
                preparedRevisit.preAttemptSha(),
                preparedRevisit.checkpointRef(),
                preparedRevisit.invalidatedExecutionIds(),
                preparedRevisit.invalidatedNodeIds(),
                preparedRevisit.selection(),
                expectedGateVersion,
                expectedGateStatus,
                expectedGateKind,
                expectedRunVersion,
                expectedNodeExecutionVersion,
                expectedNodeKind
        );
    }

    public String requireExecutableTargetKind(RunEntity run, String targetNodeId) {
        NodeModel targetNode = requireTargetNode(run, targetNodeId);
        String targetNodeKind = normalizeNodeKind(targetNode);
        if (!NodeKind.AI.equals(targetNodeKind) && !NodeKind.COMMAND.equals(targetNodeKind)) {
            throw new ValidationException("revisit target must be ai or command: " + targetNodeId);
        }
        return targetNodeKind;
    }

    private NodeModel requireTargetNode(RunEntity run, String nodeId) {
        FlowModel flowModel;
        try {
            flowModel = objectMapper.readValue(run.getFlowSnapshotJson(), FlowModel.class);
        } catch (JsonProcessingException ex) {
            throw new ValidationException("Invalid run flow_snapshot_json");
        }
        if (flowModel.getNodes() == null || flowModel.getNodes().isEmpty()) {
            throw new ValidationException("Flow nodes are empty");
        }
        return flowModel.getNodes().stream()
                .filter(candidate -> nodeId.equals(candidate.getId()))
                .findFirst()
                .orElseThrow(() -> new ValidationException("Node not found in flow: " + nodeId));
    }

    private String normalizeNodeKind(NodeModel node) {
        String kind = TextUtil.trimToNull(node.getNodeKind());
        if (kind == null) {
            kind = TextUtil.trimToNull(node.getType());
        }
        if (kind == null && node.getGateKind() != null) {
            kind = node.getGateKind();
        }
        if (kind == null) {
            return "";
        }
        String normalized = TextUtil.normalize(kind);
        if (NodeKind.EXTERNAL_COMMAND.equals(normalized)) {
            return NodeKind.COMMAND;
        }
        return normalized;
    }
}
