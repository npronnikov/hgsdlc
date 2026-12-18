package ru.hgd.sdlc.application.execution;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.service.DebugContinuationTxService;
import ru.hgd.sdlc.application.execution.support.PreparedCheckpoint;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.AuditEvent;
import ru.hgd.sdlc.domain.execution.AuditEventEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

@Service
public class NodeExecutionTxService {
    private static final Logger log = LoggerFactory.getLogger(NodeExecutionTxService.class);
    private static final String CAPACITY_REQUEUE_REASON = "capacity_requeue";

    private final ExecutionRunRepository runRepository;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final ExecutionAuditEventRepository auditEventRepository;
    private final JsonPayloads jsonPayloads;
    private final RunWorkerQueueRepository workerQueue;
    private final ExecutionRunScheduleRepository schedules;
    private DebugContinuationTxService debugContinuation;

    @Autowired
    void configureDebugContinuation(DebugContinuationTxService debugContinuation) {
        this.debugContinuation = debugContinuation;
    }

    public NodeExecutionTxService(
            ExecutionRunRepository runRepository,
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            ExecutionAuditEventRepository auditEventRepository,
            JsonPayloads jsonPayloads,
            RunWorkerQueueRepository workerQueue,
            ExecutionRunScheduleRepository schedules
    ) {
        this.runRepository = runRepository;
        this.nodeExecutionRepository = nodeExecutionRepository;
        this.auditEventRepository = auditEventRepository;
        this.jsonPayloads = jsonPayloads;
        this.workerQueue = workerQueue;
        this.schedules = schedules;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean recordStart(RunWork work, AttemptPlan plan, SessionRef session) {
        if (!workerQueue.lockForTransition(work, RunStatus.QUEUED)) {
            return false;
        }
        var run = lockRun(work.runId());
        if (run.getClearedAt() != null || run.getQueuedGateId() != null) {
            return false;
        }
        var latest = nodeExecutionRepository.findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(run.getId(), work.nodeId());
        if (plan.attemptNo() != latest.map(NodeExecutionEntity::getAttemptNo).orElse(0) + 1
                || latest.filter(attempt -> attempt.getStatus() == NodeExecutionStatus.RUNNING
                        || attempt.getStatus() == NodeExecutionStatus.WAITING_GATE).isPresent()) {
            return false;
        }
        var checkpoint = plan.checkpoint();
        boolean needsCheckpoint = "ai".equals(plan.nodeKind()) || "command".equals(plan.nodeKind());
        if (run.usesPerAttemptCheckpoints() && needsCheckpoint && (checkpoint == null
                || TextUtil.trimToNull(checkpoint.ref()) == null || TextUtil.trimToNull(checkpoint.sha()) == null
                || checkpoint.createdAt() == null)) {
            throw new ConflictException("Attempt checkpoint was not prepared");
        }

        Instant now = Instant.now();
        var attempt = NodeExecutionEntity.builder()
                .id(plan.attemptId()).runId(run.getId()).nodeId(work.nodeId()).nodeKind(plan.nodeKind())
                .attemptNo(plan.attemptNo()).currentLine(run.usesPerAttemptCheckpoints() ? Boolean.TRUE : null)
                .startedAt(now).status(NodeExecutionStatus.RUNNING)
                .clarificationStateJson(plan.clarificationBaseline())
                .build();
        if (checkpoint != null) {
            attempt.setPreAttemptSha(checkpoint.sha());
            attempt.setCheckpointRef(checkpoint.ref());
            attempt.setPreAttemptCreatedAt(checkpoint.createdAt());
        }
        if (session != null) {
            if (TextUtil.trimToNull(session.sessionId()) == null) {
                throw new ConflictException("Attempt ACP session was not prepared");
            }
            if (run.getAiSessionMode() == AiSessionMode.SHARED_RUN_SESSION) {
                String saved = TextUtil.trimToNull(run.getRunSessionId());
                if (saved != null && !saved.equals(session.sessionId())) {
                    throw new ConflictException("Prepared ACP session differs from the shared Run session");
                }
                run.setRunSessionId(session.sessionId());
            }
            run.setDebugNewSessionPending(false);
            attempt.setAgentSessionId(session.sessionId());
            attempt.setRequestedModel(session.requestedModel());
            attempt.setEffectiveModel(session.effectiveModel());
        } else if ("ai".equals(plan.nodeKind())) {
            throw new ConflictException("Attempt ACP session was not prepared");
        }
        nodeExecutionRepository.save(attempt);
        boolean firstStart = run.getStartedAt() == null;
        if (firstStart) {
            run.setStartedAt(now);
        }
        run.setStatus(RunStatus.RUNNING);
        run.setQueuedAt(null);
        run.setQueuedReason(null);
        runRepository.save(run);
        if (run.getScheduleId() != null) {
            schedules.updateLastRunStatusIfLastRunMatches(run.getScheduleId(), run.getId(), "running", now);
        }
        if (firstStart) {
            appendAuditInternal(run.getId(), null, null, AuditEvent.RUN_STARTED, ActorType.SYSTEM, "runtime", Map.of());
        }
        auditAttemptStarted(attempt);
        if (run.getDebugContinuationEpoch() > 0) {
            debugContinuation.acknowledgeOwnedDispatch(run);
        }
        if (checkpoint != null) {
            appendAuditInternal(run.getId(), attempt.getId(), null, checkpoint.auditEvent(),
                    ActorType.SYSTEM, "runtime", jsonPayloads.mapOf("repositories", checkpoint.repositories()));
        }
        if (session != null) {
            auditSessionSelected(attempt, run.getAiSessionMode(), session.selectionReason(), session.codingAgent());
        }
        return true;
    }

    /** A terminal node has no external attempt body. Its start and outcome share one commit. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean recordOwnedTerminalStart(RunWork work, AttemptPlan plan) {
        if (!NodeKind.TERMINAL.equals(plan.nodeKind())) {
            throw new IllegalArgumentException("The attempt must be for a terminal node");
        }
        return recordStart(work, plan, null);
    }

    /** Reads the exact committed start from the primary and rechecks ownership before external I/O. */
    public Optional<RunWork> findCommittedStart(RunWork queued, AttemptPlan plan, SessionRef session) {
        var owner = new Identity(queued.workerId(), queued.incarnationId());
        return workerQueue.findOwnedRun(owner, queued.runId())
                .filter(row -> row.status() == RunStatus.RUNNING)
                .map(RunWorkerQueueRepository.OwnedRun::fence)
                .filter(work -> work.resourceVersion() == queued.resourceVersion() + 1
                        && queued.nodeId().equals(work.nodeId()) && plan.attemptId().equals(work.attemptId()))
                .filter(work -> nodeExecutionRepository.findByIdAndRunId(work.attemptId(), work.runId())
                        .filter(attempt -> attempt.getStatus() == NodeExecutionStatus.RUNNING
                                && attempt.getAttemptNo() == plan.attemptNo()
                                && plan.nodeKind().equals(attempt.getNodeKind())
                                && containsPreparedCheckpoint(plan.checkpoint(), attempt)
                                && Objects.equals(plan.clarificationBaseline(), attempt.getClarificationStateJson())
                                && (session == null || (session.sessionId().equals(attempt.getAgentSessionId())
                                        && Objects.equals(session.requestedModel(), attempt.getRequestedModel())
                                        && Objects.equals(session.effectiveModel(), attempt.getEffectiveModel()))))
                        .isPresent())
                .filter(work -> workerQueue.findOwnedRun(owner, work.runId())
                        .filter(row -> row.status() == RunStatus.RUNNING && row.fence().equals(work)).isPresent());
    }

    private boolean containsPreparedCheckpoint(PreparedCheckpoint checkpoint, NodeExecutionEntity attempt) {
        if (checkpoint == null) {
            return attempt.getCheckpointRef() == null && attempt.getPreAttemptSha() == null;
        }
        return Objects.equals(checkpoint.ref(), attempt.getCheckpointRef())
                && Objects.equals(checkpoint.sha(), attempt.getPreAttemptSha());
    }

    public static Optional<RunWork> commitOwnedAttempt(NodeExecutionTxService transactions, RunWork queued,
            AttemptPlan plan, SessionRef session) {
        try {
            if (!transactions.recordStart(queued, plan, session)) {
                return Optional.empty();
            }
        } catch (RuntimeException failure) {
            Optional<RunWork> committed;
            try {
                committed = transactions.findCommittedStart(queued, plan, session);
            } catch (RuntimeException readFailure) {
                failure.addSuppressed(readFailure);
                throw failure;
            }
            return Optional.of(committed.orElseThrow(() -> failure));
        }
        return transactions.findCommittedStart(queued, plan, session);
    }

    public record AttemptPlan(UUID attemptId, String nodeKind, int attemptNo, PreparedCheckpoint checkpoint,
                              String clarificationBaseline) {
        public AttemptPlan(UUID attemptId, String nodeKind, int attemptNo, PreparedCheckpoint checkpoint) {
            this(attemptId, nodeKind, attemptNo, checkpoint, null);
        }
    }

    public record SessionRef(String sessionId, String requestedModel, String effectiveModel, String selectionReason,
            String codingAgent) {
        public SessionRef(String sessionId, String requestedModel, String effectiveModel, String selectionReason) {
            this(sessionId, requestedModel, effectiveModel, selectionReason, null);
        }
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public NodeExecutionEntity createNodeExecution(UUID runId, String nodeId, String nodeKind, int attemptNo) {
        RunEntity run = lockRun(runId);
        if (run.getStatus().isStoppingOrCancelled()) {
            throw new ConflictException("Cannot create an attempt for a stopping or cancelled Run");
        }
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .nodeId(nodeId)
                .nodeKind(nodeKind)
                .attemptNo(attemptNo)
                .currentLine(run.usesPerAttemptCheckpoints() ? Boolean.TRUE : null)
                .status(NodeExecutionStatus.RUNNING)
                .startedAt(Instant.now())
                .build();
        nodeExecutionRepository.save(execution);
        if ("ai".equals(nodeKind) && run.isDebugNewSessionPending()) {
            run.setDebugNewSessionPending(false);
            runRepository.save(run);
        }
        auditAttemptStarted(execution);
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
        RunEntity run = lockRun(runId);
        NodeExecutionEntity execution = getNodeExecution(runId, executionId);
        if (run.getStatus().isStoppingOrCancelled()) {
            return execution;
        }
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
        RunEntity run = lockRun(runId);
        NodeExecutionEntity execution = getNodeExecution(runId, executionId);
        if (run.getStatus() == RunStatus.STOPPING) {
            return execution;
        }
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
        RunEntity run = lockRun(runId);
        NodeExecutionEntity execution = getNodeExecution(runId, executionId);
        if (run.getStatus() == RunStatus.STOPPING) {
            return execution;
        }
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
        RunEntity run = lockRun(runId);
        NodeExecutionEntity execution = getNodeExecution(runId, executionId);
        if (run.getStatus() == RunStatus.STOPPING || execution.getStatus() == NodeExecutionStatus.CANCELLED) {
            return execution;
        }
        String trimmedReason = TextUtil.trimToNull(reason);
        execution.setStatus(NodeExecutionStatus.CANCELLED);
        if (CAPACITY_REQUEUE_REASON.equals(TextUtil.normalize(trimmedReason))) {
            execution.setErrorCode(CAPACITY_REQUEUE_REASON);
            execution.setErrorMessage(trimmedReason);
        }
        execution.setFinishedAt(Instant.now());
        nodeExecutionRepository.save(execution);
        appendAuditInternal(
                runId,
                executionId,
                null,
                "node_execution_cancelled",
                ActorType.SYSTEM,
                "runtime",
                jsonPayloads.mapOf("node_id", execution.getNodeId(),
                        "node_kind", execution.getNodeKind(), "reason", trimmedReason)
        );
        return execution;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public NodeExecutionEntity assignAgentSessionAndModel(
            UUID runId,
            UUID nodeExecutionId,
            AiSessionMode sessionMode,
            String sessionId,
            String requestedModel,
            String effectiveModel,
            String selectionReason,
            String codingAgent
    ) {
        RunEntity run = lockRun(runId);
        if (run.getStatus().isStoppingOrCancelled()) {
            throw new AcpRuntimeException("RUN_CANCELLED", "The AI execution is no longer running");
        }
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
        auditSessionSelected(execution, sessionMode, selectionReason, codingAgent);
        return execution;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean saveClarificationState(UUID runId, UUID executionId, String stateJson, long activeMillis) {
        RunEntity run = lockRun(runId);
        NodeExecutionEntity execution = getNodeExecution(runId, executionId);
        if (run.getStatus() != RunStatus.RUNNING || execution.getStatus() != NodeExecutionStatus.RUNNING) {
            return false;
        }
        execution.setClarificationStateJson(stateJson);
        execution.setClarificationActiveMillis(activeMillis);
        nodeExecutionRepository.save(execution);
        return true;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean recordOwnedTurnFinished(RunWork work, String clarificationState, long activeMillis,
            String codingAgent, Object auditDetails) {
        if (work.attemptId() == null || !workerQueue.lockForTransition(work, RunStatus.RUNNING)) {
            return false;
        }
        var attempt = getNodeExecution(work.runId(), work.attemptId());
        if (attempt.getStatus() != NodeExecutionStatus.RUNNING) {
            return false;
        }
        if (clarificationState != null) {
            attempt.setClarificationStateJson(clarificationState);
            attempt.setClarificationActiveMillis(activeMillis);
            nodeExecutionRepository.save(attempt);
        }
        appendAuditInternal(work.runId(), work.attemptId(), null, "agent_invocation_finished", ActorType.AGENT,
                codingAgent, auditDetails);
        return true;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void rememberAgentSession(UUID runId, UUID executionId, AiSessionMode sessionMode, String sessionId) {
        RunEntity run = lockRun(runId);
        NodeExecutionEntity execution = getNodeExecution(runId, executionId);
        if (run.getStatus() != RunStatus.RUNNING || execution.getStatus() != NodeExecutionStatus.RUNNING) {
            throw new AcpRuntimeException("RUN_CANCELLED", "The AI execution is no longer running");
        }
        if (sessionMode == AiSessionMode.SHARED_RUN_SESSION
                && TextUtil.trimToNull(run.getRunSessionId()) == null) {
            run.setRunSessionId(sessionId);
            runRepository.save(run);
        }
        if (!java.util.Objects.equals(sessionId, execution.getAgentSessionId())) {
            execution.setAgentSessionId(sessionId);
            nodeExecutionRepository.save(execution);
        }
    }

    private void auditAttemptStarted(NodeExecutionEntity attempt) {
        appendAuditInternal(attempt.getRunId(), attempt.getId(), null, "node_execution_started", ActorType.SYSTEM,
                "runtime", Map.of("node_id", attempt.getNodeId(), "node_kind", attempt.getNodeKind(),
                        "attempt_no", attempt.getAttemptNo()));
    }

    private void auditSessionSelected(NodeExecutionEntity attempt, AiSessionMode sessionMode, String reason,
            String codingAgent) {
        appendAuditInternal(attempt.getRunId(), attempt.getId(), null, "agent_session_selected", ActorType.SYSTEM,
                "runtime", jsonPayloads.mapOf("node_id", attempt.getNodeId(),
                        "node_execution_id", attempt.getId(),
                        "session_mode", sessionMode == null ? null : sessionMode.apiValue(),
                        "session_id", attempt.getAgentSessionId(), "requested_model", attempt.getRequestedModel(),
                        "effective_model", attempt.getEffectiveModel(), "model_selection_reason", reason,
                        "coding_agent", codingAgent));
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
        AuditEventEntity event = AuditEventEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .nodeExecutionId(nodeExecutionId)
                .gateId(gateId)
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

    private RunEntity lockRun(UUID runId) {
        return runRepository.findByIdForUpdate(runId)
                .orElseThrow(() -> new NotFoundException("Run not found: " + runId));
    }

    private NodeExecutionEntity getNodeExecution(UUID runId, UUID executionId) {
        return nodeExecutionRepository.findByIdAndRunId(executionId, runId)
                .orElseThrow(() -> new NotFoundException("Node execution not found: " + executionId));
    }
}
