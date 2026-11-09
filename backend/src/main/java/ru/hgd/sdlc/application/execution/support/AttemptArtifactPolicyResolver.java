package ru.hgd.sdlc.application.execution.support;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Autowired;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.HandlerConfig;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.catalog.workflow.TransitionName;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.List;

@Component
public class AttemptArtifactPolicyResolver {
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final StepSummaryService stepSummaryService;
    private final ObjectMapper objectMapper;
    private final ReworkAuditSourceResolver reworkSources;

    @Autowired
    public AttemptArtifactPolicyResolver(
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            StepSummaryService stepSummaryService,
            ObjectMapper objectMapper,
            ReworkAuditSourceResolver reworkSources
    ) {
        this.nodeExecutionRepository = nodeExecutionRepository;
        this.stepSummaryService = stepSummaryService;
        this.objectMapper = objectMapper;
        this.reworkSources = reworkSources;
    }

    public AttemptArtifactPolicyResolver(ExecutionNodeExecutionRepository nodeExecutionRepository,
            StepSummaryService stepSummaryService, ObjectMapper objectMapper) {
        this(nodeExecutionRepository, stepSummaryService, objectMapper, null);
    }

    public AttemptArtifactPolicy resolve(RunEntity run, NodeModel node, NodeExecutionEntity execution) {
        if (execution == null || execution.getAttemptNo() <= 1) {
            return AttemptArtifactPolicy.strict(AttemptTriggerType.NORMAL);
        }
        if (run.usesPerAttemptCheckpoints() && reworkSources != null) {
            var source = reworkSources.forAttempt(run.getId(), node.getId(), execution.getId());
            if (source.isPresent()) {
                return source.get().keepChanges() ? AttemptArtifactPolicy.reworkKeep()
                        : AttemptArtifactPolicy.strict(AttemptTriggerType.REWORK_DISCARD);
            }
        }
        List<NodeExecutionEntity> executions = nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(run.getId());
        if (run.usesPerAttemptCheckpoints()) {
            executions = executions.stream().filter(candidate -> Boolean.TRUE.equals(candidate.getCurrentLine())).toList();
        }
        int currentIndex = indexOfExecution(executions, execution.getId());
        if (currentIndex <= 0) {
            return AttemptArtifactPolicy.strict(AttemptTriggerType.NORMAL);
        }

        NodeExecutionEntity previousExecution = executions.get(currentIndex - 1);
        if (node.getId().equals(previousExecution.getNodeId()) && previousExecution.getStatus() == NodeExecutionStatus.FAILED) {
            return AttemptArtifactPolicy.strict(AttemptTriggerType.RETRY);
        }

        FlowModel flowModel = parseFlowSnapshot(run);
        NodeModel previousNode = flowModel.getNodes() == null ? null : flowModel.getNodes().stream()
                .filter(candidate -> candidate != null && previousExecution.getNodeId().equals(candidate.getId()))
                .findFirst()
                .orElse(null);
        if (previousNode == null) {
            return AttemptArtifactPolicy.strict(AttemptTriggerType.NORMAL);
        }

        String route = stepSummaryService.extractStepSummaryRoute(previousExecution.getStepSummaryJson());
        if (route == null) {
            return AttemptArtifactPolicy.strict(AttemptTriggerType.NORMAL);
        }

        HandlerConfig handler = previousNode.getHandler(route);
        if (handler == null || !node.getId().equals(handler.getTransition())) {
            return AttemptArtifactPolicy.strict(AttemptTriggerType.NORMAL);
        }

        boolean revisitRoute = TransitionName.ON_REWORK.equals(route)
                || handler.getKeepChanges() != null
                || handler.getSessionPolicy() != null;
        if (!revisitRoute) {
            return AttemptArtifactPolicy.strict(AttemptTriggerType.NORMAL);
        }

        boolean keepChanges = resolveKeepChanges(previousNode, previousExecution, route, handler);
        return keepChanges
                ? AttemptArtifactPolicy.reworkKeep()
                : AttemptArtifactPolicy.strict(AttemptTriggerType.REWORK_DISCARD);
    }

    private boolean resolveKeepChanges(
            NodeModel previousNode,
            NodeExecutionEntity previousExecution,
            String route,
            HandlerConfig handler
    ) {
        String normalizedKind = normalizeNodeKind(previousNode);
        if (NodeKind.HUMAN_APPROVAL.equals(normalizedKind) || NodeKind.HUMAN_INPUT.equals(normalizedKind)) {
            Boolean keepChanges = stepSummaryService.extractBooleanFromJson(previousExecution.getStepSummaryJson(), "keep_changes");
            return !Boolean.FALSE.equals(keepChanges);
        }
        return !Boolean.FALSE.equals(handler.getKeepChanges());
    }

    private int indexOfExecution(List<NodeExecutionEntity> executions, java.util.UUID executionId) {
        for (int i = 0; i < executions.size(); i++) {
            if (executionId.equals(executions.get(i).getId())) {
                return i;
            }
        }
        return -1;
    }

    private FlowModel parseFlowSnapshot(RunEntity run) {
        try {
            return objectMapper.readValue(run.getFlowSnapshotJson(), FlowModel.class);
        } catch (JsonProcessingException ex) {
            throw new ValidationException("Invalid run flow_snapshot_json");
        }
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
