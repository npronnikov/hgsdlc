package ru.hgd.sdlc.application.execution;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.usage.AgentTokenUsageParseResult;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.TokenUsage;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.List;
import java.util.UUID;

@Service
public class TokenUsageTxService {
    private final ExecutionRunRepository runRepository;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final AuditTxService auditTxService;
    private final JsonPayloads jsonPayloads;
    private final ObjectMapper objectMapper;

    public TokenUsageTxService(
            ExecutionRunRepository runRepository,
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            AuditTxService auditTxService,
            JsonPayloads jsonPayloads,
            ObjectMapper objectMapper
    ) {
        this.runRepository = runRepository;
        this.nodeExecutionRepository = nodeExecutionRepository;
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

        TokenUsage aggregate = recomputeAggregate(runId);
        run.setTokenUsageJson(jsonPayloads.toJson(TokenUsagePayload.from(aggregate)));
        runRepository.save(run);

        auditTxService.appendAudit(
                runId,
                nodeExecutionId,
                null,
                result.usage().known() ? "token_usage_captured" : "token_usage_unavailable",
                ActorType.SYSTEM,
                "runtime",
                buildAuditPayload(nodeExecutionId, execution.getNodeId(), codingAgent, result, turnNo)
        );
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
                jsonPayloads.mapOf(
                        "coding_agent", TextUtil.normalize(codingAgent),
                        "message", TextUtil.truncate(TextUtil.trimToNull(message), 1000)
                )
        );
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
