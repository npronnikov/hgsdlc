package ru.hgd.sdlc.application.execution.support;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.exception.NodeFailureException;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.Optional;

public final class RunFlowSnapshot {
    private RunFlowSnapshot() {
    }

    public static FlowModel parse(ObjectMapper objectMapper, RunEntity run) {
        return parse(objectMapper, run.getFlowSnapshotJson());
    }

    public static FlowModel parse(ObjectMapper objectMapper, String snapshot) {
        try {
            return objectMapper.readValue(snapshot, FlowModel.class);
        } catch (JsonProcessingException ex) {
            throw new ValidationException("Invalid run flow_snapshot_json");
        }
    }

    public static NodeModel requireNode(FlowModel flowModel, String nodeId) {
        return findNode(flowModel, nodeId)
                .orElseThrow(() -> new ValidationException("Node not found in flow: " + nodeId));
    }

    public static NodeModel requireCurrentNode(FlowModel flowModel, String nodeId) {
        return findNode(flowModel, nodeId)
                .orElseThrow(() -> new NodeFailureException("INVALID_TRANSITION", "Node not found in flow: " + nodeId, false));
    }

    private static Optional<NodeModel> findNode(FlowModel flowModel, String nodeId) {
        if (flowModel.getNodes() == null) {
            throw new ValidationException("Flow nodes are empty");
        }
        for (NodeModel node : flowModel.getNodes()) {
            if (nodeId != null && nodeId.equals(node.getId())) {
                return Optional.of(node);
            }
        }
        return Optional.empty();
    }

    public static String normalizeNodeKind(NodeModel node) {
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
