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
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@Service
public class StepContextResolver {
    private static final Logger log = LoggerFactory.getLogger(StepContextResolver.class);

    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final ObjectMapper objectMapper;

    public StepContextResolver(
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            ObjectMapper objectMapper
    ) {
        this.nodeExecutionRepository = nodeExecutionRepository;
        this.objectMapper = objectMapper;
    }

    public Map<String, Object> resolve(RunEntity run, FlowModel flowModel) {
        UUID runId = run == null ? null : run.getId();
        Map<String, Object> step = new LinkedHashMap<>();
        Map<String, Object> env = resolveEnvironment(run);
        if (runId == null || flowModel == null || flowModel.getNodes() == null) {
            return Map.of(
                    "step", step,
                    "run", buildRunModel(run),
                    "env", env
            );
        }
        for (NodeModel node : flowModel.getNodes()) {
            if (node == null || node.getId() == null || node.getId().isBlank()) {
                continue;
            }
            NodeExecutionEntity execution = (run.usesPerAttemptCheckpoints()
                    ? nodeExecutionRepository.findFirstByRunIdAndNodeIdAndCurrentLineTrueAndStatusOrderByAttemptNoDesc(
                            runId, node.getId(), NodeExecutionStatus.SUCCEEDED)
                    : nodeExecutionRepository.findFirstByRunIdAndNodeIdAndStatusOrderByAttemptNoDesc(
                            runId, node.getId(), NodeExecutionStatus.SUCCEEDED)).orElse(null);
            if (execution == null || execution.getStepSummaryJson() == null || execution.getStepSummaryJson().isBlank()) {
                continue;
            }
            Map<String, Object> parsed = parseSummary(execution);
            if (parsed != null) {
                step.put(node.getId(), parsed);
            }
        }
        return Map.of(
                "step", step,
                "run", buildRunModel(run),
                "env", env
        );
    }

    private Map<String, Object> buildRunModel(RunEntity run) {
        if (run == null) {
            return Map.of();
        }
        Map<String, Object> runModel = new LinkedHashMap<>();
        runModel.put("id", run.getId() == null ? null : run.getId().toString());
        runModel.put("flow", run.getFlowCanonicalName());
        runModel.put("target_branch", run.getTargetBranch());
        runModel.put("feature_request", run.getFeatureRequest());
        runModel.put("created_by", run.getCreatedBy());
        return runModel;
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

    public Map<String, Object> resolveEnvironment(RunEntity run) {
        if (run == null || run.getEnvironmentJson() == null || run.getEnvironmentJson().isBlank()) {
            return Map.of();
        }
        try {
            Object parsed = objectMapper.readValue(
                    run.getEnvironmentJson(),
                    new TypeReference<Object>() {
                    }
            );
            if (parsed instanceof Map<?, ?> map) {
                return castStringObjectMap(map);
            }
            return Map.of();
        } catch (Exception ex) {
            log.warn(
                    "Failed to parse environment_json for run_id={}: {}",
                    run.getId(),
                    ex.getMessage()
            );
            return Map.of();
        }
    }

    private Map<String, Object> castStringObjectMap(Map<?, ?> source) {
        Map<String, Object> casted = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : source.entrySet()) {
            if (entry.getKey() == null) {
                continue;
            }
            casted.put(String.valueOf(entry.getKey()), entry.getValue());
        }
        return casted;
    }
}
