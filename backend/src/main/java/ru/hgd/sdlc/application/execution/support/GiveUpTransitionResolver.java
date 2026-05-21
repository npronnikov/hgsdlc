package ru.hgd.sdlc.application.execution.support;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ConflictException;

@Component
public class GiveUpTransitionResolver {

    private final ObjectMapper objectMapper;

    public GiveUpTransitionResolver(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public String resolveFailureTarget(RunEntity run) {
        FlowModel flowModel = parseFlowSnapshot(run);
        String failureTarget = flowModel == null ? null : flowModel.getFailureNodeId();
        if (failureTarget == null || failureTarget.isBlank()) {
            throw new ConflictException("Flow snapshot has no failure_node_id");
        }
        NodeModel targetNode = flowModel.getNodes() == null ? null
                : flowModel.getNodes().stream()
                .filter(n -> failureTarget.equals(n.getId()))
                .findFirst()
                .orElse(null);
        if (targetNode == null) {
            throw new ConflictException("failure_node_id target node not found in flow: " + failureTarget);
        }
        String targetKind = normalizeNodeKind(targetNode);
        if (!NodeKind.TERMINAL.equals(targetKind)) {
            throw new ConflictException("failure_node_id must reference terminal node: " + failureTarget);
        }
        return failureTarget;
    }

    private FlowModel parseFlowSnapshot(RunEntity run) {
        String json = run.getFlowSnapshotJson();
        if (json == null || json.isBlank()) {
            throw new ConflictException("Run has no flow snapshot");
        }
        try {
            return objectMapper.readValue(json, FlowModel.class);
        } catch (JsonProcessingException ex) {
            throw new ConflictException("Failed to parse flow snapshot: " + ex.getMessage());
        }
    }

    private String normalizeNodeKind(NodeModel node) {
        if (node == null) {
            return null;
        }
        String kind = node.getNodeKind();
        if (kind == null || kind.isBlank()) {
            kind = node.getType();
        }
        if (kind == null) {
            return null;
        }
        return kind.trim().toLowerCase().replace(' ', '_').replace('-', '_');
    }
}
