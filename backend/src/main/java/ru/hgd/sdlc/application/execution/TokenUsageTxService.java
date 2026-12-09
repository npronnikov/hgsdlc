package ru.hgd.sdlc.application.execution;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.usage.AgentTokenUsageParseResult;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.execution.TokenUsage;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.List;
import java.util.UUID;

@Service
public class TokenUsageTxService {
    private final ExecutionRunRepository runRepository;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final RunWorkerQueueRepository workerQueue;
    private final AuditTxService auditTxService;
    private final JsonPayloads jsonPayloads;
    private final ObjectMapper objectMapper;

    public TokenUsageTxService(
            ExecutionRunRepository runRepository,
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            RunWorkerQueueRepository workerQueue,
            AuditTxService auditTxService,
            JsonPayloads jsonPayloads,
            ObjectMapper objectMapper
    ) {
        this.runRepository = runRepository;
        this.nodeExecutionRepository = nodeExecutionRepository;
        this.workerQueue = workerQueue;
        this.auditTxService = auditTxService;
        this.jsonPayloads = jsonPayloads;
        this.objectMapper = objectMapper;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void persistCapturedUsage(
            UUID runId,
            UUID nodeExecutionId,
            String codingAgent,
            AgentTokenUsageParseResult result
    ) {
        persistTurnUsage(runId, nodeExecutionId, codingAgent, result, 1);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void persistTurnUsage(
            UUID runId, UUID nodeExecutionId, String codingAgent, AgentTokenUsageParseResult result, int turnNo
    ) {
        RunEntity run = getRun(runId);
        NodeExecutionEntity execution = getNodeExecution(runId, nodeExecutionId);
        run.setTokenUsageJson(saveUsage(execution, result, turnNo));
        runRepository.save(run);

        auditTxService.appendAudit(runId, nodeExecutionId, null, usageEventType(result), ActorType.SYSTEM,
                "runtime", buildAuditPayload(nodeExecutionId, execution.getNodeId(), codingAgent, result, turnNo));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void persistOwnedTurnUsage(RunWork work, String codingAgent, AgentTokenUsageParseResult result, int turnNo) {
        if (work.attemptId() == null || !workerQueue.lockForTransition(work, RunStatus.RUNNING)) {
            return;
        }
        NodeExecutionEntity execution = getNodeExecution(work.runId(), work.attemptId());
        runRepository.recordOwnedTokenUsage(work.runId(), saveUsage(execution, result, turnNo));
        auditTxService.appendAuditInCurrentTransaction(work.runId(), work.attemptId(), null, usageEventType(result),
                ActorType.SYSTEM, "runtime",
                buildAuditPayload(work.attemptId(), execution.getNodeId(), codingAgent, result, turnNo));
    }

    private String saveUsage(NodeExecutionEntity execution, AgentTokenUsageParseResult result, int turnNo) {
        TokenUsage attempt = result.usage();
        if (turnNo > 1) {
            TokenUsage prior = deserializeOrUnknown(execution.getTokenUsageJson());
            if (!attempt.known()) {
                attempt = prior;
            } else if (result.source() == null || !result.source().endsWith(":cumulative")) {
                TokenUsage sum = prior.plus(attempt);
                attempt = new TokenUsage(sum.inputTokens(), sum.outputTokens(), sum.cachedInputTokens(),
                        sum.cacheCreationInputTokens(), sum.cacheReadInputTokens(), sum.reasoningOutputTokens(),
                        sum.totalTokens(), true, 1, 0, sum.details());
            }
        }
        execution.setTokenUsageJson(jsonPayloads.toJson(TokenUsagePayload.from(attempt)));
        nodeExecutionRepository.save(execution);

        TokenUsage aggregate = recomputeAggregate(execution.getRunId());
        return jsonPayloads.toJson(TokenUsagePayload.from(aggregate));
    }

    private String usageEventType(AgentTokenUsageParseResult result) {
        return result.usage().known() ? "token_usage_captured" : "token_usage_unavailable";
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void persistCaptureFailure(
            UUID runId,
            UUID nodeExecutionId,
            String codingAgent,
            String message
    ) {
        auditTxService.appendAudit(
                runId,
                nodeExecutionId,
                null,
                "token_usage_capture_failed",
                ActorType.SYSTEM,
                "runtime",
                captureFailurePayload(codingAgent, message)
        );
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void persistOwnedCaptureFailure(RunWork work, String codingAgent, String message) {
        if (work.attemptId() == null || !workerQueue.lockForTransition(work, RunStatus.RUNNING)) {
            return;
        }
        auditTxService.appendAuditInCurrentTransaction(work.runId(), work.attemptId(), null,
                "token_usage_capture_failed", ActorType.SYSTEM, "runtime", captureFailurePayload(codingAgent, message));
    }

    private Object captureFailurePayload(String codingAgent, String message) {
        return jsonPayloads.mapOf("coding_agent", TextUtil.normalize(codingAgent),
                "message", TextUtil.truncate(TextUtil.trimToNull(message), 1000));
    }

    private TokenUsage recomputeAggregate(UUID runId) {
        List<NodeExecutionEntity> executions = nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(runId);
        TokenUsage total = TokenUsage.empty();
        for (NodeExecutionEntity execution : executions) {
            if (!"ai".equals(TextUtil.normalize(execution.getNodeKind()))) {
                continue;
            }
            total = total.plus(deserializeOrUnknown(execution.getTokenUsageJson()));
        }
        return total;
    }

    private TokenUsage deserializeOrUnknown(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            return TokenUsage.unknown();
        }
        try {
            TokenUsage usage = objectMapper.readValue(rawJson, TokenUsagePayload.class).toDomain();
            return usage == null ? TokenUsage.unknown() : usage;
        } catch (Exception ex) {
            return TokenUsage.unknown();
        }
    }

    private Object buildAuditPayload(
            UUID nodeExecutionId,
            String nodeId,
            String codingAgent,
            AgentTokenUsageParseResult result,
            int turnNo
    ) {
        if (result.usage().known()) {
            return jsonPayloads.mapOf(
                    "node_execution_id", nodeExecutionId,
                    "node_id", nodeId,
                    "coding_agent", TextUtil.normalize(codingAgent),
                    "turn_no", turnNo,
                    "source", result.source(),
                    "warnings", result.warnings(),
                    "usage", CompactTokenUsagePayload.from(result.usage())
            );
        }
        return jsonPayloads.mapOf(
                "node_execution_id", nodeExecutionId,
                "node_id", nodeId,
                "coding_agent", TextUtil.normalize(codingAgent),
                "turn_no", turnNo,
                "source", result.source(),
                "warnings", result.warnings()
        );
    }

    private RunEntity getRun(UUID runId) {
        return runRepository.findById(runId)
                .orElseThrow(() -> new NotFoundException("Run not found: " + runId));
    }

    private NodeExecutionEntity getNodeExecution(UUID runId, UUID nodeExecutionId) {
        return nodeExecutionRepository.findByIdAndRunId(nodeExecutionId, runId)
                .orElseThrow(() -> new NotFoundException("Node execution not found: " + nodeExecutionId));
    }
}
