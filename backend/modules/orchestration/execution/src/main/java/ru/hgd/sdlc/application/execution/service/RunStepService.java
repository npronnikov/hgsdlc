package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.command.OwnedGateReworkCommand;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService.AttemptPlan;
import ru.hgd.sdlc.application.execution.RunNodeTransitionTxService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.exception.AcpProcessLimitReachedException;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.exception.CapacityUnavailableException;
import ru.hgd.sdlc.application.execution.exception.NodeFailureException;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunStepAction.Outcome;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.support.CheckpointService;
import ru.hgd.sdlc.application.execution.support.RevisitCheckpoint;
import ru.hgd.sdlc.application.execution.support.RevisitWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunFlowSnapshot;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateOpenTxService;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateRunPreparation;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RevisitDecision;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.Optional;
import java.util.UUID;

import static ru.hgd.sdlc.application.execution.service.AiNodeRetry.countConsecutiveRetryableFailures;
import static ru.hgd.sdlc.application.execution.service.AiNodeRetry.isRetryable;
import static ru.hgd.sdlc.application.execution.service.AiNodeRetry.resolveAiRetryPolicy;

import static ru.hgd.sdlc.application.execution.support.RunFlowSnapshot.normalizeNodeKind;

@Service
@RequiredArgsConstructor
public class RunStepService {
    public static final String REWORK_ACCEPTED = OwnedGateReworkCommand.REWORK_ACCEPTED;

    private final RunWorkerQueueRepository workerQueue;
    private final ExecutionRunRepository runRepository;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final ObjectMapper objectMapper;
    private final AiNodeExecutionService aiNodeExecutionService;
    private final OwnedGateInputApplier ownedGateInputs;
    private final OwnedGateApprovalApplier ownedGateApprovals;
    private final ObjectProvider<OwnedRunWorkspacePreparation> ownedWorkspace;
    private final ObjectProvider<RunActivityRegistry> ownedActivities;
    private final AcpProcessLifecyclePort acpProcessLifecyclePort;
    private final RunTerminalService terminals;
    private final ExternalGateRunPreparation externalGatePreparation;
    private final ExternalGateOpenTxService externalGateTransactions;
    private final NodeExecutionTxService nodeExecutionTxService;
    private final RunNodeTransitionTxService nodeTransitions;
    private final OwnedHumanGateOpening humanGateOpening;
    private final OwnedCommandNodeExecutionService commandNodeExecutionService;
    private final CheckpointService checkpointService;
    private final RevisitWorkspaceService revisitWorkspace;

    /** Advances an execution node from the dispatcher's per-Run writer registration. */
    @Transactional(propagation = Propagation.NEVER)
    public boolean processOwnedExecutionStep(RunWork work, OwnedAcpAttemptStart starter, OwnedAcpClarification clarification) {
        Outcome outcome = processOwnedTickStep(work, starter, clarification);
        return outcome == Outcome.ADVANCED || outcome == Outcome.PAUSED;
    }

    @Transactional(propagation = Propagation.NEVER)
    public Outcome processOwnedTickStep(RunWork work, OwnedAcpAttemptStart starter, OwnedAcpClarification clarification) {
        if (!isOwnedWorkAt(work, RunStatus.QUEUED)) {
            return Outcome.UNCHANGED;
        }
        var run = getRunEntity(work.runId());
        if (run.getResourceVersion() != work.resourceVersion()) {
            return Outcome.UNCHANGED;
        }
        var node = requireNode(RunFlowSnapshot.parse(objectMapper, run), work.nodeId());
        String kind = normalizeNodeKind(node);
        if (!NodeKind.AI.equals(kind) && !NodeKind.COMMAND.equals(kind)
                && !NodeKind.HUMAN_INPUT.equals(kind) && !NodeKind.HUMAN_APPROVAL.equals(kind)
                && !NodeKind.TERMINAL.equals(kind) && !NodeKind.EXTERNAL_GATE.equals(kind)) {
            return Outcome.UNCHANGED;
        }
        boolean[] paused = {false};
        Runnable pauseTick = () -> paused[0] = true;
        try {
            if (NodeKind.AI.equals(kind) && !acpProcessLifecyclePort.hasCapacity(work.runId())) {
                return Outcome.CAPACITY_UNAVAILABLE;
            }
            if (run.getQueuedGateId() != null) {
                if (!NodeKind.AI.equals(kind) || work.attemptId() == null) {
                    return Outcome.UNCHANGED;
                }
                var attempt = nodeExecutionRepository.findByIdAndRunId(work.attemptId(), work.runId()).orElseThrow();
                boolean advanced = aiNodeExecutionService.continueOwned(this, clarification, work, run.getQueuedGateId(),
                        run, node, attempt, pauseTick);
                return outcome(advanced, paused[0]);
            }
            int nextAttempt = nodeExecutionRepository.findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(run.getId(),
                    node.getId()).map(NodeExecutionEntity::getAttemptNo).orElse(0) + 1;
            var attempt = NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                    .nodeId(node.getId()).nodeKind(kind).attemptNo(nextAttempt).build();
            boolean advanced = switch (kind) {
                case NodeKind.COMMAND -> processOwnedCommand(work, run, node, attempt);
                case NodeKind.HUMAN_INPUT -> processOwnedHumanGate(work, run, node, attempt, GateKind.HUMAN_INPUT, pauseTick);
                case NodeKind.HUMAN_APPROVAL -> processOwnedHumanGate(work, run, node, attempt, GateKind.HUMAN_APPROVAL, pauseTick);
                case NodeKind.TERMINAL -> processOwnedTerminal(work, attempt);
                case NodeKind.EXTERNAL_GATE -> processOwnedExternalGate(work, node, attempt);
                default -> aiNodeExecutionService.executeOwned(this, starter, work, run, node, attempt, pauseTick);
            };
            return outcome(advanced, paused[0] || NodeKind.TERMINAL.equals(kind) || NodeKind.EXTERNAL_GATE.equals(kind));
        } catch (AcpProcessLimitReachedException | CapacityUnavailableException capacity) {
            return Outcome.CAPACITY_UNAVAILABLE;
        } catch (AcpRuntimeException failure) {
            if (!isOwnedWorkAt(work, RunStatus.QUEUED)) {
                return Outcome.UNCHANGED;
            }
            throw failure;
        }
    }

    private static Outcome outcome(boolean advanced, boolean paused) {
        if (!advanced) {
            return Outcome.UNCHANGED;
        }
        return paused ? Outcome.PAUSED : Outcome.ADVANCED;
    }

    private boolean processOwnedTerminal(RunWork work, NodeExecutionEntity attempt) {
        ownedWorkspace.getObject().requireInitialReady(work);
        acpProcessLifecyclePort.stop(work.runId(), "leave AI section at terminal node");
        var plan = new AttemptPlan(attempt.getId(), attempt.getNodeKind(), attempt.getAttemptNo(), null);
        return terminals.completeOwnedTerminalNode(work, plan);
    }

    private boolean processOwnedExternalGate(RunWork work, NodeModel node, NodeExecutionEntity attempt) {
        ownedWorkspace.getObject().requireInitialReady(work);
        var plan = new AttemptPlan(attempt.getId(), attempt.getNodeKind(), attempt.getAttemptNo(), null);
        var started = NodeExecutionTxService.commitOwnedAttempt(nodeExecutionTxService, work, plan, null);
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
            GateKind kind, Runnable pauseTick) {
        Optional<Boolean> pending = kind == GateKind.HUMAN_INPUT
                && !REWORK_ACCEPTED.equals(run.getQueuedReason())
                ? ownedGateInputs.applyIfPending(work) : ownedGateApprovals.applyIfPending(work);
        if (pending.isPresent()) {
            return pending.get();
        }
        ownedWorkspace.getObject().requireInitialReady(work);
        var plan = new AttemptPlan(attempt.getId(), attempt.getNodeKind(), attempt.getAttemptNo(), null);
        var started = NodeExecutionTxService.commitOwnedAttempt(nodeExecutionTxService, work, plan, null);
        if (started.isEmpty()) {
            return false;
        }
        var active = started.get();
        var current = getRunEntity(work.runId());
        var execution = nodeExecutionRepository.findByIdAndRunId(attempt.getId(), run.getId()).orElseThrow();
        try {
            if (!OwnedHumanGateOpening.shouldSkipGate(current, node)) {
                pauseTick.run();
            }
            return humanGateOpening.open(active, current, node, execution, kind);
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
        ownedWorkspace.getObject().requireInitialReady(work);
        acpProcessLifecyclePort.stop(work.runId(), "leave AI section for shell command");
        if (!isOwnedWorkAt(work, RunStatus.QUEUED) || isOwnedAdmissionClosed()) {
            return false;
        }
        var checkpoint = checkpointService.preparePreAttemptCheckpoint(run, attempt);
        var plan = new AttemptPlan(attempt.getId(), attempt.getNodeKind(), attempt.getAttemptNo(), checkpoint);
        var started = NodeExecutionTxService.commitOwnedAttempt(nodeExecutionTxService, work, plan, null);
        if (started.isEmpty()) {
            return false;
        }
        var active = started.get();
        var current = getRunEntity(work.runId());
        var execution = nodeExecutionRepository.findByIdAndRunId(attempt.getId(), run.getId()).orElseThrow();
        try {
            return commandNodeExecutionService.invokeOwned(active, current, node, execution)
                    .map(output -> completeOwnedCommand(active, current, node, execution, output))
                    .orElse(false);
        } catch (NodeFailureException failure) {
            return finishOwnedFailure(active, failure);
        }
    }

    /** A fast answer to a waiting Gate belongs to a fresh tick. */
    public boolean canContinueOwnedTick(RunWork next) {
        var run = getRunEntity(next.runId());
        return run.getStatus() == RunStatus.QUEUED && run.getResourceVersion() == next.resourceVersion()
                && run.getQueuedGateId() == null;
    }

    private boolean completeOwnedCommand(RunWork work, RunEntity run, NodeModel node, NodeExecutionEntity execution,
            OwnedCommandNodeExecutionService.CommandOutput output) {
        var revisit = commandNodeExecutionService.resolveOwnedRevisit(run, node, execution, output);
        return revisit.isPresent()
                ? completeOwnedRevisit(work, run, revisit.orElseThrow(), output.stepSummaryJson())
                : completeOwnedNode(work, output.route(), output.stepSummaryJson());
    }

    /** Resolves retry on the owner while its per-Run writer registration is held. */
    @Transactional(propagation = Propagation.NEVER)
    public boolean finishOwnedFailure(RunWork work, NodeFailureException failure) {
        if (work.attemptId() == null || isOwnedAdmissionClosed() || !isCurrentOwnedRun(work)) {
            return false;
        }
        var run = getRunEntity(work.runId());
        var node = requireNode(RunFlowSnapshot.parse(objectMapper, run), work.nodeId());
        var retry = NodeKind.AI.equals(normalizeNodeKind(node)) ? resolveAiRetryPolicy(node) : null;
        if (!isRetryable(retry, failure.getErrorCode())) {
            return nodeTransitions.recordOwnedNodeFailure(work, failure.getErrorCode(), failure.getMessage(),
                    failure.getAuditEventType(), failure.getDetails());
        }
        int usedRetries = countConsecutiveRetryableFailures(
                nodeExecutionRepository.findByRunIdAndNodeIdOrderByAttemptNoDesc(run.getId(), node.getId()), retry.onErrors(), work.attemptId());
        if (usedRetries >= retry.attempts()) {
            return nodeTransitions.recordOwnedNodeFailure(work, failure.getErrorCode(), failure.getMessage(),
                    failure.getAuditEventType(), failure.getDetails(),
                    new RunNodeTransitionTxService.RetryLimit(retry.attempts(), usedRetries));
        }

        RevisitCheckpoint checkpoint;
        try {
            acpProcessLifecyclePort.stop(run.getId(), "restore checkpoint before AI retry");
            if (!isCurrentOwnedRun(work)) {
                return false;
            }
            checkpoint = revisitWorkspace.restoreOwnedRetry(run, work.attemptId());
        } catch (RuntimeException restoreFailure) {
            if (isOwnedAdmissionClosed()) {
                return false;
            }
            String errorCode = restoreFailure instanceof AcpRuntimeException acpFailure
                    && "ACP_COMPLETION_STOP_UNCONFIRMED".equals(acpFailure.getErrorCode())
                    ? acpFailure.getErrorCode() : "RETRY_PATH_FAILED";
            String message = restoreFailure.getMessage() == null ? "Could not restore the attempt checkpoint"
                    : restoreFailure.getMessage();
            return nodeTransitions.recordOwnedNodeFailure(work, errorCode, message,
                    failure.getAuditEventType(), failure.getDetails());
        }
        return !isOwnedAdmissionClosed()
                && nodeTransitions.queueOwnedRetry(work, checkpoint, failure.getErrorCode(), failure.getMessage(),
                        failure.getAuditEventType(), failure.getDetails(),
                        new RunNodeTransitionTxService.RetryLimit(retry.attempts(), usedRetries));
    }

    private boolean isOwnedAdmissionClosed() {
        var activities = ownedActivities.getIfAvailable();
        return activities != null && activities.isAdmissionClosed();
    }

    boolean completeOwnedNode(RunWork work, String handler, String summary) {
        return nodeTransitions.completeOwnedNode(work, handler, summary);
    }

    void closeOwnedAiSection(UUID runId, String reason) {
        acpProcessLifecyclePort.stop(runId, reason);
    }

    boolean completeOwnedRevisit(RunWork work, RunEntity run, RevisitDecision decision, String summary) {
        acpProcessLifecyclePort.stop(run.getId(), "prepare owned AI revisit");
        if (!isCurrentOwnedRun(work)) {
            return false;
        }
        var target = RunFlowSnapshot.requireNode(RunFlowSnapshot.parse(objectMapper, run), decision.targetNodeId());
        String targetKind = normalizeNodeKind(target);
        if (!NodeKind.AI.equals(targetKind) && !NodeKind.COMMAND.equals(targetKind)) {
            throw new ValidationException("revisit target must be ai or command: " + decision.targetNodeId());
        }
        var prepared = revisitWorkspace.prepareOwnedRevisit(run, work.attemptId(), decision.targetNodeId(),
                decision.keepChanges());
        return nodeTransitions.completeOwnedRevisit(work, decision, targetKind, prepared, summary);
    }

    boolean isCurrentOwnedRun(RunWork work) {
        return isOwnedWorkAt(work, RunStatus.RUNNING);
    }

    private boolean isOwnedWorkAt(RunWork work, RunStatus status) {
        return workerQueue.findOwnedRun(new Identity(work.workerId(), work.incarnationId()), work.runId())
                .filter(row -> row.status() == status && work.equals(row.fence())).isPresent();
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
}
