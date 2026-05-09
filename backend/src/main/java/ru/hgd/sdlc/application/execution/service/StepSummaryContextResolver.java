package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@Service
public class StepSummaryContextResolver {
    private static final Logger log = LoggerFactory.getLogger(StepSummaryContextResolver.class);

    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final ObjectMapper objectMapper;

    public StepSummaryContextResolver(
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            ObjectMapper objectMapper
    ) {
        this.nodeExecutionRepository = nodeExecutionRepository;
        this.objectMapper = objectMapper;
    }

    public Map<String, Object> resolve(UUID runId, FlowModel flowModel) {
        Map<String, Object> step = new LinkedHashMap<>();
        if (flowModel == null || flowModel.getNodes() == null) {
            return Map.of("step", step);
        }
        for (NodeModel node : flowModel.getNodes()) {
            if (node == null || node.getId() == null || node.getId().isBlank()) {
                continue;
            }
            NodeExecutionEntity execution = nodeExecutionRepository
                    .findFirstByRunIdAndNodeIdAndStatusOrderByAttemptNoDesc(
                            runId, node.getId(), NodeExecutionStatus.SUCCEEDED
                    )
                    .orElse(null);
            if (execution == null || execution.getStepSummaryJson() == null || execution.getStepSummaryJson().isBlank()) {
                continue;
            }
            Map<String, Object> parsed = parseSummary(execution);
            if (parsed != null) {
                step.put(node.getId(), parsed);
            }
        }
        return Map.of("step", step);
    }

    private Map<String, Object> parseSummary(NodeExecutionEntity execution) {
        try {
            Object parsed = objectMapper.readValue(
                    execution.getStepSummaryJson(),
                    new TypeReference<Object>() {
                    }
            );
            if (parsed instanceof Map<?, ?> parsedMap) {
                @SuppressWarnings("unchecked")
                Map<String, Object> casted = (Map<String, Object>) parsedMap;
                return casted;
            }
            return null;
        } catch (Exception ex) {
            log.warn(
                    "Failed to parse step_summary_json for run_id={}, node_id={}, attempt_no={}: {}",
                    execution.getRunId(),
                    execution.getNodeId(),
                    execution.getAttemptNo(),
                    ex.getMessage()
            );
            return null;
        }
    }
}
