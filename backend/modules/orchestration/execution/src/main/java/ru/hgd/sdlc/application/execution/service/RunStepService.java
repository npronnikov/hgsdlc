package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.command.OwnedGateReworkCommand;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService.AttemptPlan;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.exception.AcpProcessLimitReachedException;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.exception.CapacityUnavailableException;
import ru.hgd.sdlc.application.execution.exception.NodeFailureException;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunStepAction.Outcome;
import ru.hgd.sdlc.application.execution.result.StepResult;
import ru.hgd.sdlc.application.execution.support.CheckpointService;
import ru.hgd.sdlc.application.execution.support.RunFlowSnapshot;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateOpenTxService;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateRunPreparation;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.Optional;
import java.util.UUID;

import static ru.hgd.sdlc.application.execution.support.RunFlowSnapshot.normalizeNodeKind;

@Service
@RequiredArgsConstructor
public class RunStepService {
    public static final String REWORK_ACCEPTED = OwnedGateReworkCommand.REWORK_ACCEPTED;

    private final ExecutionRunRepository runRepository;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final ObjectMapper objectMapper;
    private final AiNodeExecutionService aiNodeExecutionService;
    private final OwnedGateInputApplier ownedGateInputs;
    private final OwnedGateApprovalApplier ownedGateApprovals;
    private final ObjectProvider<OwnedRunWorkspacePreparation> ownedWorkspace;
    private final AcpProcessLifecyclePort acpProcessLifecyclePort;
    private final RunTerminalService terminals;
    private final ExternalGateRunPreparation externalGatePreparation;
    private final ExternalGateOpenTxService externalGateTransactions;
    private final NodeExecutionTxService nodeExecutionTxService;
    private final OwnedHumanGateOpening humanGateOpening;
    private final OwnedCommandNodeExecutionService commandNodeExecutionService;
    private final CheckpointService checkpointService;
    private final OwnedStepTransitions transitions;

    /** Advances an execution node from the dispatcher's per-Run writer registration. */
    @Transactional(propagation = Propagation.NEVER)
    public boolean processOwnedExecutionStep(RunWork work) {
        Outcome outcome = processOwnedTickStep(work);
        return outcome == Outcome.ADVANCED || outcome == Outcome.PAUSED;
    }

    @Transactional(propagation = Propagation.NEVER)
    public Outcome processOwnedTickStep(RunWork work) {
        if (!transitions.isOwnedWorkAt(work, RunStatus.QUEUED)) {
            return Outcome.UNCHANGED;
        }
        var run = getRunEntity(work.runId());
        if (run.getResourceVersion() != work.resourceVersion()) {
            return Outcome.UNCHANGED;
        }
        var node = RunFlowSnapshot.requireCurrentNode(RunFlowSnapshot.parse(objectMapper, run), work.nodeId());
        String kind = normalizeNodeKind(node);
        if (!NodeKind.AI.equals(kind) && !NodeKind.COMMAND.equals(kind)
                && !NodeKind.HUMAN_INPUT.equals(kind) && !NodeKind.HUMAN_APPROVAL.equals(kind)
                && !NodeKind.TERMINAL.equals(kind) && !NodeKind.EXTERNAL_GATE.equals(kind)) {
            return Outcome.UNCHANGED;
        }
        try {
            if (NodeKind.AI.equals(kind) && !acpProcessLifecyclePort.hasCapacity(work.runId())) {
                return Outcome.CAPACITY_UNAVAILABLE;
            }
            if (run.getQueuedGateId() != null) {
                if (!NodeKind.AI.equals(kind) || work.attemptId() == null) {
                    return Outcome.UNCHANGED;
                }
                var attempt = nodeExecutionRepository.findByIdAndRunId(work.attemptId(), work.runId()).orElseThrow();
                return toOutcome(aiNodeExecutionService.continueOwned(work, run.getQueuedGateId(), run, node, attempt));
            }
            int nextAttempt = nodeExecutionRepository.findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(run.getId(),
                    node.getId()).map(NodeExecutionEntity::getAttemptNo).orElse(0) + 1;
            var attempt = NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                    .nodeId(node.getId()).nodeKind(kind).attemptNo(nextAttempt).build();
            if (NodeKind.AI.equals(kind)) {
                return toOutcome(aiNodeExecutionService.execute(new OwnedNodeStep(work, run, node, attempt)));
            }
            boolean[] paused = {false};
            Runnable pauseTick = () -> paused[0] = true;
            boolean advanced = switch (kind) {
                case NodeKind.COMMAND -> processOwnedCommand(work, run, node, attempt);
                case NodeKind.HUMAN_INPUT -> processOwnedHumanGate(work, run, node, attempt, GateKind.HUMAN_INPUT, pauseTick);
                case NodeKind.HUMAN_APPROVAL -> processOwnedHumanGate(work, run, node, attempt, GateKind.HUMAN_APPROVAL, pauseTick);
                case NodeKind.TERMINAL -> processOwnedTerminal(work, attempt);
                case NodeKind.EXTERNAL_GATE -> processOwnedExternalGate(work, node, attempt);
                default -> false;
            };
            return outcome(advanced, paused[0] || NodeKind.TERMINAL.equals(kind) || NodeKind.EXTERNAL_GATE.equals(kind));
        } catch (AcpProcessLimitReachedException | CapacityUnavailableException capacity) {
            return Outcome.CAPACITY_UNAVAILABLE;
        } catch (AcpRuntimeException failure) {
            if (!transitions.isOwnedWorkAt(work, RunStatus.QUEUED)) {
                return toOutcome(StepResult.NO_CONFIRMED_ADVANCE);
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

    static Outcome toOutcome(StepResult result) {
        if (!result.confirmedAdvance()) {
            return Outcome.UNCHANGED;
        }
        return switch (result.boundary()) {
            case CONTINUE_IF_DISPATCHABLE -> Outcome.ADVANCED;
            case END_TICK -> Outcome.PAUSED;
        };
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
                            () -> !transitions.isOwnedAdmissionClosed() && transitions.isCurrentOwnedRun(active))
                    .filter(prepared -> externalGateTransactions.openOwnedExternalGate(active, prepared)).isPresent();
        } catch (NodeFailureException failure) {
            return transitions.finishOwnedFailure(active, failure).confirmedAdvance();
        } catch (AcpRuntimeException failure) {
            return transitions.finishOwnedFailure(active, new NodeFailureException("ACP_COMPLETION_STOP_UNCONFIRMED",
                    failure.getMessage(), false, failure.getDetails())).confirmedAdvance();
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
            return transitions.finishOwnedFailure(active, failure).confirmedAdvance();
        } catch (ValidationException failure) {
            String code = kind == GateKind.HUMAN_INPUT ? "GATE_INPUT_PREPARATION_FAILED" : "GATE_APPROVAL_PREPARATION_FAILED";
            return transitions.finishOwnedFailure(active, new NodeFailureException(code, failure.getMessage(), true))
                    .confirmedAdvance();
        } catch (AcpRuntimeException failure) {
            return transitions.finishOwnedFailure(active, new NodeFailureException("ACP_COMPLETION_STOP_UNCONFIRMED",
                    failure.getMessage(), false, failure.getDetails())).confirmedAdvance();
        }
    }

    private boolean processOwnedCommand(RunWork work, RunEntity run, NodeModel node, NodeExecutionEntity attempt) {
        ownedWorkspace.getObject().requireInitialReady(work);
        acpProcessLifecyclePort.stop(work.runId(), "leave AI section for shell command");
        if (!transitions.isOwnedWorkAt(work, RunStatus.QUEUED) || transitions.isOwnedAdmissionClosed()) {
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
            return transitions.finishOwnedFailure(active, failure).confirmedAdvance();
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
        var result = revisit.isPresent()
                ? transitions.completeOwnedRevisit(work, run, revisit.orElseThrow(), output.stepSummaryJson())
                : transitions.completeOwnedNode(work, output.route(), output.stepSummaryJson());
        return result.confirmedAdvance();
    }

    private RunEntity getRunEntity(UUID runId) {
        return runRepository.findById(runId)
                .orElseThrow(() -> new ValidationException("Run not found: " + runId));
    }
}
