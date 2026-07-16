package ru.hgd.sdlc.application.execution;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.AuditEventEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@Service
public class NodeExecutionTxService {
    private static final Logger log = LoggerFactory.getLogger(NodeExecutionTxService.class);

    private final ExecutionRunRepository runRepository;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final ExecutionAuditEventRepository auditEventRepository;
    private final JsonPayloads jsonPayloads;

    public NodeExecutionTxService(
            ExecutionRunRepository runRepository,
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            ExecutionAuditEventRepository auditEventRepository,
            JsonPayloads jsonPayloads
    ) {
        this.runRepository = runRepository;
        this.nodeExecutionRepository = nodeExecutionRepository;
        this.auditEventRepository = auditEventRepository;
        this.jsonPayloads = jsonPayloads;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public NodeExecutionEntity createNodeExecution(UUID runId, String nodeId, String nodeKind, int attemptNo) {
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .nodeId(nodeId)
                .nodeKind(nodeKind)
                .attemptNo(attemptNo)
                .status(NodeExecutionStatus.RUNNING)
                .startedAt(Instant.now())
                .build();
        nodeExecutionRepository.save(execution);
        appendAuditInternal(
                runId,
                execution.getId(),
                null,
                "node_execution_started",
                ActorType.SYSTEM,
                "runtime",
                Map.of("node_id", nodeId, "node_kind", nodeKind, "attempt_no", attemptNo)
        );
        return execution;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public NodeExecutionEntity markNodeExecutionPreAttempt(
            UUID runId,
            UUID executionId,
            String preAttemptSha,
            String checkpointRef,
            Instant preAttemptCreatedAt
    ) {
        NodeExecutionEntity execution = getNodeExecution(runId, executionId);
        execution.setPreAttemptSha(preAttemptSha);
        execution.setCheckpointRef(checkpointRef);
        execution.setPreAttemptCreatedAt(preAttemptCreatedAt);
        return nodeExecutionRepository.save(execution);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public NodeExecutionEntity markNodeExecutionFailed(
            UUID runId,
            UUID executionId,
            String errorCode,
            String errorMessage,
            String auditEventType,
            Map<String, Object> details
    ) {
        RunEntity run = getRun(runId);
        NodeExecutionEntity execution = getNodeExecution(runId, executionId);
        if (run.getStatus() == RunStatus.CANCELLED || execution.getStatus() == NodeExecutionStatus.CANCELLED) {
            if (execution.getStatus() != NodeExecutionStatus.CANCELLED) {
                execution.setStatus(NodeExecutionStatus.CANCELLED);
                execution.setFinishedAt(Instant.now());
                nodeExecutionRepository.save(execution);
            }
            return execution;
        }
        execution.setStatus(NodeExecutionStatus.FAILED);
        execution.setErrorCode(errorCode);
        execution.setErrorMessage(errorMessage);
        execution.setFinishedAt(Instant.now());
        nodeExecutionRepository.save(execution);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("error_code", errorCode);
        payload.put("error_message", errorMessage);
        if (details != null && !details.isEmpty()) {
            payload.putAll(details);
        }
        appendAuditInternal(
                runId,
                executionId,
                null,
                auditEventType,
                ActorType.SYSTEM,
                "runtime",
                payload
        );
        return execution;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public NodeExecutionEntity markNodeExecutionSucceeded(
            UUID runId,
            UUID executionId,
            String nodeId,
            String stepSummaryJson
    ) {
        RunEntity run = getRun(runId);
        NodeExecutionEntity execution = getNodeExecution(runId, executionId);
        if (run.getStatus() == RunStatus.CANCELLED || execution.getStatus() == NodeExecutionStatus.CANCELLED) {
            if (execution.getStatus() != NodeExecutionStatus.CANCELLED) {
                execution.setStatus(NodeExecutionStatus.CANCELLED);
                execution.setFinishedAt(Instant.now());
                nodeExecutionRepository.save(execution);
            }
            return execution;
        }
        execution.setStatus(NodeExecutionStatus.SUCCEEDED);
        execution.setFinishedAt(Instant.now());
        execution.setStepSummaryJson(stepSummaryJson);
        nodeExecutionRepository.save(execution);
        appendAuditInternal(
                runId,
                executionId,
                null,
                "node_execution_succeeded",
                ActorType.SYSTEM,
                "runtime",
                Map.of("node_id", nodeId, "node_kind", execution.getNodeKind())
        );
        return execution;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public NodeExecutionEntity markNodeExecutionCancelled(UUID runId, UUID executionId, String reason) {
        NodeExecutionEntity execution = getNodeExecution(runId, executionId);
        if (execution.getStatus() == NodeExecutionStatus.CANCELLED) {
            return execution;
        }
        execution.setStatus(NodeExecutionStatus.CANCELLED);
        execution.setFinishedAt(Instant.now());
        nodeExecutionRepository.save(execution);
        appendAuditInternal(
                runId,
                executionId,
                null,
                "node_execution_cancelled",
                ActorType.SYSTEM,
                "runtime",
                jsonPayloads.mapOf("reason", TextUtil.trimToNull(reason))
        );
        return execution;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public NodeExecutionEntity assignAgentSession(
            UUID runId,
            UUID nodeExecutionId,
            AiSessionMode sessionMode,
            String sessionId
    ) {
        return assignAgentSessionAndModel(runId, nodeExecutionId, sessionMode, sessionId, null, null, null);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public NodeExecutionEntity assignAgentSessionAndModel(
            UUID runId,
            UUID nodeExecutionId,
            AiSessionMode sessionMode,
            String sessionId,
            String requestedModel,
            String effectiveModel,
            String selectionReason
    ) {
        RunEntity run = getRun(runId);
        if (sessionMode == AiSessionMode.SHARED_RUN_SESSION
                && TextUtil.trimToNull(sessionId) != null
                && TextUtil.trimToNull(run.getRunSessionId()) == null) {
            run.setRunSessionId(sessionId);
            runRepository.save(run);
        }
        NodeExecutionEntity execution = getNodeExecution(runId, nodeExecutionId);
        execution.setAgentSessionId(sessionId);
        execution.setRequestedModel(requestedModel);
        execution.setEffectiveModel(effectiveModel);
        nodeExecutionRepository.save(execution);
        appendAuditInternal(
                runId,
                nodeExecutionId,
                null,
                "agent_session_selected",
                ActorType.SYSTEM,
                "runtime",
                jsonPayloads.mapOf(
                        "node_execution_id", nodeExecutionId,
                        "session_mode", sessionMode == null ? null : sessionMode.apiValue(),
                        "session_id", sessionId,
                        "requested_model", requestedModel,
                        "effective_model", effectiveModel,
                        "model_selection_reason", selectionReason
                )
        );
        return execution;
    }

    private AuditEventEntity appendAuditInternal(
            UUID runId,
            UUID nodeExecutionId,
            UUID gateId,
            String eventType,
            ActorType actorType,
            String actorId,
            Object payload
    ) {
        long nextSequence = auditEventRepository.findFirstByRunIdOrderBySequenceNoDesc(runId)
                .map((event) -> event.getSequenceNo() + 1)
                .orElse(1L);
        AuditEventEntity event = AuditEventEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .nodeExecutionId(nodeExecutionId)
                .gateId(gateId)
                .sequenceNo(nextSequence)
                .eventType(eventType)
                .eventTime(Instant.now())
                .actorType(actorType)
                .actorId(actorId)
                .payloadJson(payload == null ? null : jsonPayloads.toJson(payload))
                .build();
        AuditEventEntity saved = auditEventRepository.save(event);
        logAuditEvent(saved);
        return saved;
    }

    private void logAuditEvent(AuditEventEntity event) {
        log.info(
                "runtime_event seq={} run_id={} event_type={} actor_type={} actor_id={} node_execution_id={} gate_id={} payload={}",
                event.getSequenceNo(),
                event.getRunId(),
                event.getEventType(),
                event.getActorType().name().toLowerCase(),
                event.getActorId(),
                event.getNodeExecutionId(),
                event.getGateId(),
                event.getPayloadJson() == null ? "{}" : TextUtil.truncate(event.getPayloadJson(), 16000)
        );
    }

    private RunEntity getRun(UUID runId) {
        return runRepository.findById(runId)
                .orElseThrow(() -> new NotFoundException("Run not found: " + runId));
    }

    private NodeExecutionEntity getNodeExecution(UUID runId, UUID executionId) {
        return nodeExecutionRepository.findByIdAndRunId(executionId, runId)
                .orElseThrow(() -> new NotFoundException("Node execution not found: " + executionId));
    }
}
