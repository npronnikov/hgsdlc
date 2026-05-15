package ru.hgd.sdlc.application.execution.support;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.domain.catalog.workflow.TransitionName;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ConflictException;

@Component
public class GiveUpTransitionResolver {

    private final ObjectMapper objectMapper;

    public GiveUpTransitionResolver(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public String resolveOnFailureTarget(RunEntity run) {
        FlowModel flowModel = parseFlowSnapshot(run);
        NodeModel node = flowModel.getNodes() == null ? null
                : flowModel.getNodes().stream()
                .filter(n -> run.getCurrentNodeId().equals(n.getId()))
                .findFirst()
                .orElse(null);
        String onFailureTarget = node == null ? null : node.getHandlerTransition(TransitionName.ON_FAILURE);
        if (onFailureTarget == null || onFailureTarget.isBlank()) {
            throw new ConflictException("Current node does not support retry/give-up: no on_failure handler defined");
        }
        boolean targetExists = flowModel.getNodes().stream()
                .anyMatch(n -> onFailureTarget.equals(n.getId()));
        if (!targetExists) {
            throw new ConflictException("on_failure target node not found in flow: " + onFailureTarget);
        }
        return onFailureTarget;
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
}
