package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.exception.CapacityUnavailableException;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.exception.AcpProcessLimitReachedException;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService.AttemptPlan;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService.SessionRef;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.support.CheckpointService;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RunWorkflowLockService;
import ru.hgd.sdlc.application.execution.support.RevisitWorkspaceService.RevisitCheckpoint;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateRunPreparation;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateTxService;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RevisitDecision;
import ru.hgd.sdlc.domain.execution.ReworkSessionPolicy;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.catalog.workflow.TransitionName;
import ru.hgd.sdlc.domain.execution.AuditEvent;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
public class RunStepService {
    private static final Logger log = LoggerFactory.getLogger(RunStepService.class);
    private static final int DEFAULT_MAX_TICK_ITERATIONS = 128;
    private static final String CAPACITY_REQUEUE_REASON = "capacity_requeue";

    private final ExecutionRunRepository runRepository;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final RunStateTxService runStateTxService;
    private final NodeExecutionTxService nodeExecutionTxService;
    private final AuditTxService auditTxService;
    private final ObjectMapper objectMapper;
    private final NodeExecutionRouter nodeExecutionRouter;
    private final JsonPayloads jsonPayloads;
    private final CheckpointService checkpointService;
    private final RevisitOrchestrationService revisitOrchestrationService;
    private final RunGateOrchestrationService runGateOrchestrationService;
    private final AiNodeExecutionService aiNodeExecutionService;
    private final CommandNodeExecutionService commandNodeExecutionService;
    private final AcpProcessLifecyclePort acpProcessLifecyclePort;
    private final RunWorkflowLockService workflowLocks;
    private final int maxTickIterations;
    private ru.hgd.sdlc.application.execution.support.DebugWorkerEpochService workerEpochs;

    @org.springframework.beans.factory.annotation.Autowired
    void setWorkerEpochs(ru.hgd.sdlc.application.execution.support.DebugWorkerEpochService workerEpochs) {
        this.workerEpochs = workerEpochs;
    }

    private RunWorkerQueueRepository workerQueue;
    private RunActivityRegistry ownedActivities;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setOwnedActivities(RunActivityRegistry ownedActivities) {
        this.ownedActivities = ownedActivities;
    }
    private OwnedRunWorkspacePreparation ownedWorkspace;
    private OwnedGateInputApplier ownedGateInputs;
    private OwnedGateApprovalApplier ownedGateApprovals;
    private ExternalGateRunPreparation externalGatePreparation;
    private ExternalGateTxService externalGateTransactions;

    @org.springframework.beans.factory.annotation.Autowired
    void configureExternalGate(ExternalGateRunPreparation preparation, ExternalGateTxService transactions) {
        this.externalGatePreparation = preparation;
        this.externalGateTransactions = transactions;
    }

    @org.springframework.beans.factory.annotation.Autowired
    void setOwnedGateApprovals(OwnedGateApprovalApplier ownedGateApprovals) {
        this.ownedGateApprovals = ownedGateApprovals;
    }


    @org.springframework.beans.factory.annotation.Autowired
    void setOwnedGateInputs(OwnedGateInputApplier ownedGateInputs) {
        this.ownedGateInputs = ownedGateInputs;
    }


    @org.springframework.beans.factory.annotation.Autowired
    void setOwnedWorkspace(OwnedRunWorkspacePreparation ownedWorkspace) {
        this.ownedWorkspace = ownedWorkspace;
    }

    @org.springframework.beans.factory.annotation.Autowired
    void setWorkerQueue(RunWorkerQueueRepository workerQueue) {
        this.workerQueue = workerQueue;
    }

    public RunStepService(
            ExecutionRunRepository runRepository,
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            RunStateTxService runStateTxService,
            NodeExecutionTxService nodeExecutionTxService,
            AuditTxService auditTxService,
            ObjectMapper objectMapper,
            NodeExecutionRouter nodeExecutionRouter,
            JsonPayloads jsonPayloads,
            CheckpointService checkpointService,
            RevisitOrchestrationService revisitOrchestrationService,
            RunGateOrchestrationService runGateOrchestrationService,
            AiNodeExecutionService aiNodeExecutionService,
            CommandNodeExecutionService commandNodeExecutionService,
            AcpProcessLifecyclePort acpProcessLifecyclePort,
            RunWorkflowLockService workflowLocks,
            @Value("${runtime.max-tick-iterations:128}") Integer maxTickIterations
    ) {
        this.runRepository = runRepository;
        this.nodeExecutionRepository = nodeExecutionRepository;
        this.runStateTxService = runStateTxService;
        this.nodeExecutionTxService = nodeExecutionTxService;
        this.auditTxService = auditTxService;
        this.objectMapper = objectMapper;
        this.nodeExecutionRouter = nodeExecutionRouter;
        this.jsonPayloads = jsonPayloads;
        this.checkpointService = checkpointService;
        this.revisitOrchestrationService = revisitOrchestrationService;
        this.runGateOrchestrationService = runGateOrchestrationService;
        this.aiNodeExecutionService = aiNodeExecutionService;
        this.commandNodeExecutionService = commandNodeExecutionService;
        this.acpProcessLifecyclePort = acpProcessLifecyclePort;
        this.workflowLocks = workflowLocks;
        this.maxTickIterations = maxTickIterations == null ? DEFAULT_MAX_TICK_ITERATIONS : maxTickIterations;
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void processRunStep(UUID runId) {
        if (workerEpochs == null) {
            processRunStepActive(runId, null, false);
            return;
        }
        long epoch = workerEpochs.currentEpoch(runId);
        workerEpochs.register(runId);
        try {
            processRunStepActive(runId, epoch, false);
        } finally {
            workerEpochs.complete(runId);
        }
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void continueClarification(UUID runId, UUID executionId, int answeredTurnNo, String reply) {
        Long epoch = workerEpochs == null ? null : workerEpochs.currentEpoch(runId);
        if (workerEpochs != null) {
            workerEpochs.register(runId);
        }
        try {
            RunEntity run = getRunEntity(runId);
            NodeExecutionEntity execution = nodeExecutionRepository.findByIdAndRunId(executionId, runId).orElse(null);
            if (run.getStatus() != RunStatus.RUNNING || execution == null
                    || execution.getStatus() != NodeExecutionStatus.RUNNING
                    || !execution.getNodeId().equals(run.getCurrentNodeId())
                    || (epoch != null && !workerEpochs.isCurrent(runId, epoch))) {
                return;
            }
            FlowModel flow = parseFlowSnapshot(run);
            NodeModel node;
            try {
                node = requireNode(flow, run.getCurrentNodeId());
            } catch (ValidationException | NodeFailureException ex) {
                failRun(run, "INVALID_FLOW_SNAPSHOT", ex.getMessage());
                return;
            }
            boolean transitioned;
            try {
                transitioned = aiNodeExecutionService.continueClarification(this, run, node, execution, answeredTurnNo, reply);
            } catch (NodeFailureException ex) {
                transitioned = handleNodeFailure(run, flow, node, execution, NodeKind.AI, ex);
            }
            if (transitioned) {
                processRunStepActive(runId, epoch, true);
            }
        } finally {
            if (workerEpochs != null) {
                workerEpochs.complete(runId);
            }
        }
    }

    private void processRunStepActive(UUID runId, Long epoch, boolean afterTransition) {
        int iterations = 0;
        while (iterations < maxTickIterations) {
            if (epoch != null && !workerEpochs.isCurrent(runId, epoch)) return;
            iterations++;
            RunEntity run = getRunEntity(runId);
            if (run.getStatus() != RunStatus.RUNNING) {
                return;
            }
            long expectedEpoch = epoch == null ? run.getDebugContinuationEpoch() : epoch;
            if (!executeCurrentNode(run, expectedEpoch, afterTransition)) {
                return;
            }
            afterTransition = true;
        }
        if (epoch != null && !workerEpochs.isCurrent(runId, epoch)) return;
        RunEntity run = getRunEntity(runId);
        failRun(run, "RUNTIME_TICK_OVERFLOW", "Max tick iterations exceeded");
    }

    private boolean executeCurrentNode(RunEntity run, long epoch, boolean afterTransition) {
        if (isRunCancelled(run.getId())) {
            return false;
        }
        FlowModel flowModel = parseFlowSnapshot(run);
        NodeModel node;
        try {
            node = requireNode(flowModel, run.getCurrentNodeId());
        } catch (ValidationException | NodeFailureException ex) {
            failRun(run, "INVALID_FLOW_SNAPSHOT", ex.getMessage());
            return false;
        }
        String nodeKind = normalizeNodeKind(node);
        if (NodeKind.AI.equals(nodeKind) && !acpProcessLifecyclePort.hasCapacity(run.getId())) {
            runStateTxService.markRunQueued(run.getId(), "acp_capacity");
            return false;
        }
        NodeExecutionEntity execution;
        try {
            execution = createNodeExecution(run, node, nodeKind);
        } catch (RuntimeException ex) {
            if (ex instanceof ConflictException && isRunCancelled(run.getId())) {
                return false;
            }
            if (!afterTransition) {
                throw ex;
            }
            UUID runId = run.getId();
            String nodeId = node.getId();
            log.error("node_execution_start_failed run_id={} node_id={}", runId, nodeId, ex);
            workflowLocks.withLock(runId, () -> {
                if (runStateTxService.failNodeStart(runId, nodeId, epoch)) {
                    acpProcessLifecyclePort.stop(runId, "node execution start failed");
                }
            });
            return false;
        }

        try {
            createCheckpointBeforeExecution(run, execution);
            return nodeExecutionRouter.execute(this, run, node, execution, nodeKind);
        } catch (ValidationException ex) {
            NodeFailureException checkpointFailure = new NodeFailureException(
                    "CHECKPOINT_CREATION_FAILED",
                    ex.getMessage(),
                    "checkpoint_creation_failed",
                    Map.of("error", ex.getMessage())
            );
            checkpointFailure.initCause(ex);
            nodeExecutionTxService.markNodeExecutionFailed(
                    run.getId(),
                    execution.getId(),
                    checkpointFailure.errorCode,
                    checkpointFailure.getMessage(),
                    checkpointFailure.auditEventType,
                    checkpointFailure.getDetails()
            );
            failRun(run, checkpointFailure.errorCode, checkpointFailure.getMessage());
            return false;
        } catch (CapacityUnavailableException ex) {
            nodeExecutionTxService.markNodeExecutionCancelled(run.getId(), execution.getId(), "capacity_requeue");
            runStateTxService.markRunQueued(run.getId(), "acp_capacity");
            return false;
        } catch (NodeFailureException ex) {
            return handleNodeFailure(run, flowModel, node, execution, nodeKind, ex);
        }
    }

    private boolean handleNodeFailure(
            RunEntity run, FlowModel flowModel, NodeModel node, NodeExecutionEntity execution,
            String nodeKind, NodeFailureException ex
    ) {
        nodeExecutionTxService.markNodeExecutionFailed(run.getId(), execution.getId(), ex.errorCode, ex.getMessage(),
                ex.auditEventType, ex.getDetails());
        if (isRunCancelled(run.getId())) {
            return false;
        }
        if ("ACP_COMPLETION_STOP_UNCONFIRMED".equals(ex.errorCode)) {
            // Do not retry, restore a checkpoint or enter another node while children may still write.
            runStateTxService.failRun(run.getId(), ex.errorCode, ex.getMessage());
            return false;
        }
        if (NodeKind.AI.equals(nodeKind) || NodeKind.COMMAND.equals(nodeKind)
                || NodeKind.EXTERNAL_GATE.equals(nodeKind)) {
            try {
                if (NodeKind.AI.equals(nodeKind) && scheduleAutoRetryIfEligible(run, node, execution, ex.errorCode)) {
                    return true;
                }
                boolean transitioned = applyImplicitFailureTransition(run, flowModel, execution, node, ex);
                if (!transitioned) {
                    failRun(run, ex.errorCode, ex.getMessage());
                    return false;
                }
                return true;
            } catch (NodeFailureException retryEx) {
                log.warn("Failing run {} after auto-retry path failed: {}", run.getId(), retryEx.getMessage());
                failRun(run, retryEx.errorCode, retryEx.getMessage());
                return false;
            } catch (RuntimeException retryEx) {
                log.warn("Failing run {} after auto-retry path failed: {}", run.getId(), retryEx.getMessage());
                failRun(run, "RETRY_PATH_FAILED", retryEx.getMessage());
                return false;
            }
        }
        failRun(run, ex.errorCode, ex.getMessage());
        return false;
    }

    /** Advances an execution node from the dispatcher's per-Run writer registration. */
    @Transactional(propagation = Propagation.NEVER)
    public boolean processOwnedExecutionStep(RunWork work, OwnedAcpAttemptStart starter, OwnedAcpClarification clarification) {
        if (!isOwnedWorkAt(work, RunStatus.QUEUED)) {
            return false;
        }
        var run = getRunEntity(work.runId());
        if (run.getResourceVersion() != work.resourceVersion()) {
            return false;
        }
        var node = requireNode(parseFlowSnapshot(run), work.nodeId());
        String kind = normalizeNodeKind(node);
        if (!NodeKind.AI.equals(kind) && !NodeKind.COMMAND.equals(kind)
                && !NodeKind.HUMAN_INPUT.equals(kind) && !NodeKind.HUMAN_APPROVAL.equals(kind)
                && !NodeKind.TERMINAL.equals(kind) && !NodeKind.EXTERNAL_GATE.equals(kind)) {
            return false;
        }
        try {
            if (run.getQueuedGateId() != null) {
                if (!NodeKind.AI.equals(kind) || work.attemptId() == null) {
                    return false;
                }
                var attempt = nodeExecutionRepository.findByIdAndRunId(work.attemptId(), work.runId()).orElseThrow();
                return aiNodeExecutionService.continueOwned(this, clarification, work, run.getQueuedGateId(), run,
                        node, attempt);
            }
            int nextAttempt = nodeExecutionRepository.findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(run.getId(),
                    node.getId()).map(NodeExecutionEntity::getAttemptNo).orElse(0) + 1;
            var attempt = NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                    .nodeId(node.getId()).nodeKind(kind).attemptNo(nextAttempt).build();
            return switch (kind) {
                case NodeKind.COMMAND -> processOwnedCommand(work, run, node, attempt);
                case NodeKind.HUMAN_INPUT -> processOwnedHumanGate(work, run, node, attempt, GateKind.HUMAN_INPUT);
                case NodeKind.HUMAN_APPROVAL -> processOwnedHumanGate(work, run, node, attempt, GateKind.HUMAN_APPROVAL);
                case NodeKind.TERMINAL -> processOwnedTerminal(work, attempt);
                case NodeKind.EXTERNAL_GATE -> processOwnedExternalGate(work, node, attempt);
                default -> aiNodeExecutionService.executeOwned(this, starter, work, run, node, attempt);
            };
        } catch (AcpProcessLimitReachedException | CapacityUnavailableException capacity) {
            return false;
        } catch (AcpRuntimeException failure) {
            if (!isOwnedWorkAt(work, RunStatus.QUEUED)) {
                return false;
            }
            throw failure;
        }
    }

    private boolean processOwnedTerminal(RunWork work, NodeExecutionEntity attempt) {
        ownedWorkspace.requireInitialReady(work);
        acpProcessLifecyclePort.stop(work.runId(), "leave AI section at terminal node");
        var plan = new AttemptPlan(attempt.getId(), attempt.getNodeKind(), attempt.getAttemptNo(), null);
        return runGateOrchestrationService.completeOwnedTerminalNode(work, plan);
    }

    private boolean processOwnedExternalGate(RunWork work, NodeModel node, NodeExecutionEntity attempt) {
        ownedWorkspace.requireInitialReady(work);
        var plan = new AttemptPlan(attempt.getId(), attempt.getNodeKind(), attempt.getAttemptNo(), null);
        var started = commitOwnedAttempt(nodeExecutionTxService, work, plan, null);
        if (started.isEmpty()) return false;
        var active = started.get();
        try {
            acpProcessLifecyclePort.stop(work.runId(), "leave AI section at external gate");
            return externalGatePreparation.prepare(getRunEntity(work.runId()), node,
                            () -> !isOwnedAdmissionClosed() && isCurrentOwnedRun(active))
                    .filter(prepared -> externalGateTransactions.openOwnedExternalGate(active, prepared)).isPresent();
        } catch (NodeFailureException failure) {
            return finishOwnedFailure(active, failure);
        } catch (AcpRuntimeException failure) {
            return finishOwnedFailure(active, new NodeFailureException("ACP_COMPLETION_STOP_UNCONFIRMED",
                    failure.getMessage(), false, failure.getDetails()));
        }
    }

    private boolean processOwnedHumanGate(RunWork work, RunEntity run, NodeModel node, NodeExecutionEntity attempt,
            GateKind kind) {
        Optional<Boolean> pending = kind == GateKind.HUMAN_INPUT
                && !OwnedGateAdmission.REWORK_ACCEPTED.equals(run.getQueuedReason())
                ? ownedGateInputs.applyIfPending(work) : ownedGateApprovals.applyIfPending(work);
        if (pending.isPresent()) {
            return pending.get();
        }
        ownedWorkspace.requireInitialReady(work);
        var plan = new AttemptPlan(attempt.getId(), attempt.getNodeKind(), attempt.getAttemptNo(), null);
        var started = commitOwnedAttempt(nodeExecutionTxService, work, plan, null);
        if (started.isEmpty()) {
            return false;
        }
        var active = started.get();
        var current = getRunEntity(work.runId());
        var execution = nodeExecutionRepository.findByIdAndRunId(attempt.getId(), run.getId()).orElseThrow();
        try {
            return runGateOrchestrationService.openOwnedHumanGate(this, active, current, node, execution, kind);
        } catch (NodeFailureException failure) {
            return finishOwnedFailure(active, failure);
        } catch (ValidationException failure) {
            String code = kind == GateKind.HUMAN_INPUT ? "GATE_INPUT_PREPARATION_FAILED" : "GATE_APPROVAL_PREPARATION_FAILED";
            return finishOwnedFailure(active, new NodeFailureException(code, failure.getMessage(), true));
        } catch (AcpRuntimeException failure) {
            return finishOwnedFailure(active, new NodeFailureException("ACP_COMPLETION_STOP_UNCONFIRMED",
                    failure.getMessage(), false, failure.getDetails()));
        }
    }

    private boolean processOwnedCommand(RunWork work, RunEntity run, NodeModel node, NodeExecutionEntity attempt) {
        ownedWorkspace.requireInitialReady(work);
        var checkpoint = checkpointService.preparePreAttemptCheckpoint(run, attempt);
        var plan = new AttemptPlan(attempt.getId(), attempt.getNodeKind(), attempt.getAttemptNo(), checkpoint);
        var started = commitOwnedAttempt(nodeExecutionTxService, work, plan, null);
        if (started.isEmpty()) {
            return false;
        }
        var active = started.get();
        var current = getRunEntity(work.runId());
        var execution = nodeExecutionRepository.findByIdAndRunId(attempt.getId(), run.getId()).orElseThrow();
        try {
            return commandNodeExecutionService.invokeOwned(active, current, node, execution)
                    .map(output -> commandNodeExecutionService.completeOwned(this, active, current, node, execution,
                            output))
                    .orElse(false);
        } catch (NodeFailureException failure) {
            return finishOwnedFailure(active, failure);
        }
    }

    static Optional<RunWork> commitOwnedAttempt(NodeExecutionTxService transactions, RunWork queued,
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

    /** Resolves retry on the owner while its per-Run writer registration is held. */
    @Transactional(propagation = Propagation.NEVER)
    public boolean finishOwnedFailure(RunWork work, NodeFailureException failure) {
        if (work.attemptId() == null || isOwnedAdmissionClosed() || !isCurrentOwnedRun(work)) {
            return false;
        }
        var run = getRunEntity(work.runId());
        var node = requireNode(parseFlowSnapshot(run), work.nodeId());
        var retry = NodeKind.AI.equals(normalizeNodeKind(node)) ? resolveAiRetryPolicy(node) : null;
        if (!isRetryable(retry, failure.getErrorCode())) {
            return runStateTxService.recordOwnedNodeFailure(work, failure.getErrorCode(), failure.getMessage(),
                    failure.getAuditEventType(), failure.getDetails());
        }
        int usedRetries = countConsecutiveRetryableFailures(run.getId(), node.getId(), retry.onErrors(), work.attemptId());
        if (usedRetries >= retry.attempts()) {
            return runStateTxService.recordOwnedNodeFailure(work, failure.getErrorCode(), failure.getMessage(),
                    failure.getAuditEventType(), failure.getDetails(),
                    new RunStateTxService.RetryLimit(retry.attempts(), usedRetries));
        }

        RevisitCheckpoint checkpoint;
        try {
            acpProcessLifecyclePort.stop(run.getId(), "restore checkpoint before AI retry");
            if (!isCurrentOwnedRun(work)) {
                return false;
            }
            checkpoint = revisitOrchestrationService.restoreOwnedRetry(run, work.attemptId());
        } catch (RuntimeException restoreFailure) {
            if (isOwnedAdmissionClosed()) {
                return false;
            }
            String errorCode = restoreFailure instanceof AcpRuntimeException acpFailure
                    && "ACP_COMPLETION_STOP_UNCONFIRMED".equals(acpFailure.getErrorCode())
                    ? acpFailure.getErrorCode() : "RETRY_PATH_FAILED";
            String message = restoreFailure.getMessage() == null ? "Could not restore the attempt checkpoint"
                    : restoreFailure.getMessage();
            return runStateTxService.recordOwnedNodeFailure(work, errorCode, message,
                    failure.getAuditEventType(), failure.getDetails());
        }
        return !isOwnedAdmissionClosed()
                && runStateTxService.queueOwnedRetry(work, checkpoint, failure.getErrorCode(), failure.getMessage(),
                        failure.getAuditEventType(), failure.getDetails(),
                        new RunStateTxService.RetryLimit(retry.attempts(), usedRetries));
    }

    private boolean isOwnedAdmissionClosed() {
        return ownedActivities != null && ownedActivities.isAdmissionClosed();
    }

    /** The dispatcher retains its executor thread only after an ordinary transition between AI nodes. */
    public boolean continuesOwnedAiSection(RunWork previous, RunWork next) {
        if (previous.nodeId().equals(next.nodeId()) || next.resourceVersion() != previous.resourceVersion() + 2) {
            return false;
        }
        var run = getRunEntity(next.runId());
        if (run.getStatus() != RunStatus.QUEUED || run.getQueuedGateId() != null
                || run.getResourceVersion() != next.resourceVersion()) {
            return false;
        }
        FlowModel flow = parseFlowSnapshot(run);
        return NodeKind.AI.equals(normalizeNodeKind(requireNode(flow, previous.nodeId())))
                && NodeKind.AI.equals(normalizeNodeKind(requireNode(flow, next.nodeId())));
    }

    boolean completeOwnedNode(RunWork work, String handler, String summary) {
        return runStateTxService.completeOwnedNode(work, handler, summary);
    }

    void closeOwnedAiSection(UUID runId, String reason) {
        acpProcessLifecyclePort.stop(runId, reason);
    }

    boolean completeOwnedRevisit(RunWork work, RunEntity run, RevisitDecision decision, String summary) {
        acpProcessLifecyclePort.stop(run.getId(), "prepare owned AI revisit");
        if (!isCurrentOwnedRun(work)) {
            return false;
        }
        return revisitOrchestrationService.revisitOwned(work, run, decision, summary);
    }

    boolean isCurrentOwnedRun(RunWork work) {
        return isOwnedWorkAt(work, RunStatus.RUNNING);
    }

    private boolean isOwnedWorkAt(RunWork work, RunStatus status) {
        return workerQueue.findOwnedRun(new Identity(work.workerId(), work.incarnationId()), work.runId())
                .filter(row -> row.status() == status && work.equals(row.fence())).isPresent();
    }

    private boolean isRetryable(RetryPolicy policy, String errorCode) {
        String normalized = TextUtil.normalize(TextUtil.trimToNull(errorCode));
        return policy != null && !normalized.startsWith("acp_completion_") && policy.onErrors().contains(normalized);
    }

    private boolean scheduleAutoRetryIfEligible(
            RunEntity run,
            NodeModel node,
            NodeExecutionEntity execution,
            String errorCode) {
        RetryPolicy retryPolicy = resolveAiRetryPolicy(node);
        if (!isRetryable(retryPolicy, errorCode)) {
            return false;
        }

        int consecutiveFailures = countConsecutiveRetryableFailures(run.getId(), node.getId(), retryPolicy.onErrors(), null);
        int usedRetries = Math.max(0, consecutiveFailures - 1);
        if (usedRetries >= retryPolicy.attempts()) {
            auditTxService.appendAudit(
                    run.getId(),
                    execution.getId(),
                    null,
                    AuditEvent.NODE_AUTO_RETRY_EXHAUSTED,
                    ActorType.SYSTEM,
                    "runtime",
                    jsonPayloads.mapOf(
                            "node_id", node.getId(),
                            "error_code", errorCode,
                            "attempts", retryPolicy.attempts(),
                            "used_retries", usedRetries
                    ));
            return false;
        }

        int retryNo = usedRetries + 1;
        auditTxService.appendAudit(
                run.getId(),
                execution.getId(),
                null,
                AuditEvent.NODE_AUTO_RETRY_SCHEDULED,
                ActorType.SYSTEM,
                "runtime",
                jsonPayloads.mapOf(
                        "node_id", node.getId(),
                        "error_code", errorCode,
                        "attempts", retryPolicy.attempts(),
                        "used_retries", usedRetries,
                        "retry_no", retryNo
                ));
        if (run.usesPerAttemptCheckpoints()) {
            revisitOrchestrationService.retryFailedExecution(run, execution.getId());
            return true;
        }
        RevisitDecision retryDecision = new RevisitDecision(
                node.getId(),
                "retry",
                node.getId(),
                false,
                ReworkSessionPolicy.RESUME_PREVIOUS_SESSION,
                null,
                null
        );
        revisitOrchestrationService.revisit(run, execution.getId(), null, retryDecision);
        return true;
    }

    private int countConsecutiveRetryableFailures(UUID runId, String nodeId, Set<String> retryableErrors,
            UUID unfinishedAttemptId) {
        List<NodeExecutionEntity> executions = nodeExecutionRepository.findByRunIdAndNodeIdOrderByAttemptNoDesc(runId, nodeId);
        int consecutiveFailures = 0;
        for (NodeExecutionEntity candidate : executions) {
            if ((unfinishedAttemptId != null && unfinishedAttemptId.equals(candidate.getId()))
                    || isCapacityRequeueCancellation(candidate)) {
                continue;
            }
            if (candidate.getStatus() != NodeExecutionStatus.FAILED) {
                break;
            }
            String normalizedErrorCode = TextUtil.normalize(TextUtil.trimToNull(candidate.getErrorCode()));
            if (normalizedErrorCode.isBlank() || !retryableErrors.contains(normalizedErrorCode)) {
                break;
            }
            consecutiveFailures++;
        }
        return consecutiveFailures;
    }

    private boolean isCapacityRequeueCancellation(NodeExecutionEntity execution) {
        return execution != null
                && execution.getStatus() == NodeExecutionStatus.CANCELLED
                && CAPACITY_REQUEUE_REASON.equals(TextUtil.normalize(TextUtil.trimToNull(execution.getErrorCode())));
    }

    private RetryPolicy resolveAiRetryPolicy(NodeModel node) {
        if (node == null || node.getRetryPolicy() == null || !node.getRetryPolicy().isObject()) {
            return null;
        }
        JsonNode retryPolicy = node.getRetryPolicy();
        JsonNode attemptsNode = retryPolicy.get("attempts");
        JsonNode onErrorsNode = retryPolicy.get("on_errors");
        if (attemptsNode == null || !attemptsNode.canConvertToInt()) {
            return null;
        }
        int attempts = attemptsNode.asInt();
        if (attempts < 1 || onErrorsNode == null || !onErrorsNode.isArray() || onErrorsNode.isEmpty()) {
            return null;
        }
        Set<String> onErrors = new LinkedHashSet<>();
        for (JsonNode onErrorNode : onErrorsNode) {
            String normalizedErrorCode = TextUtil.normalize(TextUtil.trimToNull(onErrorNode.asText(null)));
            if (!normalizedErrorCode.isBlank()) {
                onErrors.add(normalizedErrorCode);
            }
        }
        if (onErrors.isEmpty()) {
            return null;
        }
        return new RetryPolicy(attempts, onErrors);
    }

    public boolean executeAiNode(RunEntity run, NodeModel node, NodeExecutionEntity execution) {
        return aiNodeExecutionService.execute(this, run, node, execution);
    }

    public boolean executeCommandNode(RunEntity run, NodeModel node, NodeExecutionEntity execution) {
        return commandNodeExecutionService.execute(this, run, node, execution);
    }

    public boolean skipOrOpenGate(
            RunEntity run,
            NodeModel node,
            NodeExecutionEntity execution,
            GateKind gateKind,
            GateStatus initialStatus) {
        return runGateOrchestrationService.skipOrOpenGate(this, run, node, execution, gateKind, initialStatus);
    }

    public boolean completeTerminalNode(RunEntity run, NodeModel node, NodeExecutionEntity execution) {
        return runGateOrchestrationService.completeTerminalNode(run, node, execution);
    }

    void applyTransition(
            RunEntity run,
            NodeExecutionEntity execution,
            GateInstanceEntity gate,
            String targetNodeId,
            String transitionLabel) {
        applyTransition(run, execution, gate, targetNodeId, transitionLabel, null);
    }

    void applyTransition(
            RunEntity run,
            NodeExecutionEntity execution,
            GateInstanceEntity gate,
            String targetNodeId,
            String transitionLabel,
            Map<String, Object> auditPayloadDetails) {
        if (targetNodeId == null || targetNodeId.isBlank()) {
            throw new NodeFailureException(
                    "INVALID_TRANSITION",
                    "Transition target is missing for " + transitionLabel,
                    false);
        }
        FlowModel flowModel = parseFlowSnapshot(run);
        requireNode(flowModel, targetNodeId);
        runStateTxService.applyTransition(
                run.getId(),
                execution == null ? null : execution.getId(),
                gate == null ? null : gate.getId(),
                targetNodeId,
                transitionLabel,
                auditPayloadDetails);
    }

    boolean isRunCancelled(UUID runId) {
        return runRepository.findById(runId)
                .map(runEntity -> runEntity.getStatus().isStoppingOrCancelled())
                .orElse(false);
    }

    ExecutionNodeExecutionRepository nodeExecutionRepository() {
        return nodeExecutionRepository;
    }

    String normalizeNodeKind(NodeModel node) {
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

    private void failRun(RunEntity run, String errorCode, String message) {
        runStateTxService.failRun(run.getId(), errorCode, message);
        acpProcessLifecyclePort.stop(run.getId(), "run failed: " + errorCode);
    }

    private NodeExecutionEntity createNodeExecution(RunEntity run, NodeModel node, String nodeKind) {
        int attempt = nodeExecutionRepository.findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(run.getId(), node.getId())
                .map(NodeExecutionEntity::getAttemptNo)
                .orElse(0) + 1;
        return nodeExecutionTxService.createNodeExecution(run.getId(), node.getId(), nodeKind, attempt);
    }

    private void createCheckpointBeforeExecution(RunEntity run, NodeExecutionEntity execution) {
        checkpointService.takePreAttemptCheckpoint(run, execution);
    }

    FlowModel parseFlowSnapshot(RunEntity run) {
        try {
            return objectMapper.readValue(run.getFlowSnapshotJson(), FlowModel.class);
        } catch (JsonProcessingException ex) {
            throw new ValidationException("Invalid run flow_snapshot_json");
        }
    }

    private NodeModel requireNode(FlowModel flowModel, String nodeId) {
        if (flowModel.getNodes() == null) {
            throw new ValidationException("Flow nodes are empty");
        }
        for (NodeModel node : flowModel.getNodes()) {
            if (nodeId != null && nodeId.equals(node.getId())) {
                return node;
            }
        }
        throw new NodeFailureException("INVALID_TRANSITION", "Node not found in flow: " + nodeId, false);
    }

    private RunEntity getRunEntity(UUID runId) {
        return runRepository.findById(runId)
                .orElseThrow(() -> new ValidationException("Run not found: " + runId));
    }

    private boolean applyImplicitFailureTransition(
            RunEntity run,
            FlowModel flowModel,
            NodeExecutionEntity execution,
            NodeModel failedNode,
            NodeFailureException failure
    ) {
        String failureNodeId = TextUtil.trimToNull(flowModel == null ? null : flowModel.getFailureNodeId());
        if (failureNodeId == null) {
            return false;
        }
        NodeModel failureNodeModel;
        try {
            failureNodeModel = requireNode(flowModel, failureNodeId);
        } catch (NodeFailureException ex) {
            return false;
        }
        if (!NodeKind.TERMINAL.equals(normalizeNodeKind(failureNodeModel))) {
            return false;
        }
        Map<String, Object> payloadDetails = new HashMap<>();
        payloadDetails.put("failed_node_id", failedNode == null ? null : failedNode.getId());
        payloadDetails.put("error_code", failure.getErrorCode());
        payloadDetails.put("error_message", failure.getMessage());
        applyTransition(
                run,
                execution,
                null,
                failureNodeId,
                TransitionName.IMPLICIT_FAILURE,
                payloadDetails
        );
        return true;
    }

    private record RetryPolicy(
            int attempts,
            Set<String> onErrors) {
    }

    public static class NodeFailureException extends RuntimeException {
        private final String errorCode;
        private final String auditEventType;
        private final Map<String, Object> details;

        public NodeFailureException(String errorCode, String message, boolean validationFailure) {
            this(errorCode, message, validationFailure, Map.of());
        }

        public NodeFailureException(String errorCode, String message, boolean validationFailure,
                                    Map<String, Object> details) {
            this(errorCode, message,
                    validationFailure ? AuditEvent.NODE_VALIDATION_FAILED : AuditEvent.NODE_EXECUTION_FAILED,
                    details);
        }

        public NodeFailureException(String errorCode, String message, String auditEventType,
                                    Map<String, Object> details) {
            super(message);
            this.errorCode = errorCode;
            this.auditEventType = auditEventType;
            this.details = details == null ? Map.of() : details;
        }

        public String getErrorCode() {
            return errorCode;
        }

        public String getAuditEventType() {
            return auditEventType;
        }

        public Map<String, Object> getDetails() {
            return details;
        }
    }
}
