package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService.AttemptPlan;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.exception.AcpProcessLimitReachedException;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.exception.CapacityUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunStepAction.Outcome;
import ru.hgd.sdlc.application.execution.result.StepResult;
import ru.hgd.sdlc.application.execution.support.RunFlowSnapshot;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateRunPreparation;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.UUID;

import static ru.hgd.sdlc.application.execution.support.RunFlowSnapshot.normalizeNodeKind;

@Service
@RequiredArgsConstructor
public class RunStepService {
    private final ExecutionRunRepository runRepository;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final ObjectMapper objectMapper;
    private final AiNodeExecutionService aiNodeExecutionService;
    private final ObjectProvider<OwnedRunWorkspacePreparation> ownedWorkspace;
    private final AcpProcessLifecyclePort acpProcessLifecyclePort;
    private final RunTerminalService terminals;
    private final ExternalGateRunPreparation externalGatePreparation;
    private final OwnedHumanGateOpening humanGateOpening;
    private final OwnedCommandNodeExecutionService commandNodeExecutionService;
    private final OwnedStepTransitions transitions;

    /** Advances an execution node from the dispatcher's per-Run writer registration. */
    @Transactional(propagation = Propagation.NEVER)
    public Outcome processOwnedTickStep(RunWork work) {
        if (!transitions.isOwnedWorkAt(work, RunStatus.QUEUED)) {
            return toOutcome(StepResult.NO_CONFIRMED_ADVANCE);
        }
        var run = getRunEntity(work.runId());
        if (run.getResourceVersion() != work.resourceVersion()) {
            return toOutcome(StepResult.NO_CONFIRMED_ADVANCE);
        }
        var node = RunFlowSnapshot.requireCurrentNode(RunFlowSnapshot.parse(objectMapper, run), work.nodeId());
        String kind = normalizeNodeKind(node);
        if (!NodeKind.AI.equals(kind) && !NodeKind.COMMAND.equals(kind)
                && !NodeKind.HUMAN_INPUT.equals(kind) && !NodeKind.HUMAN_APPROVAL.equals(kind)
                && !NodeKind.TERMINAL.equals(kind) && !NodeKind.EXTERNAL_GATE.equals(kind)) {
            return toOutcome(StepResult.NO_CONFIRMED_ADVANCE);
        }
        try {
            if (NodeKind.AI.equals(kind) && !acpProcessLifecyclePort.hasCapacity(work.runId())) {
                return Outcome.CAPACITY_UNAVAILABLE;
            }
            if (run.getQueuedGateId() != null) {
                if (!NodeKind.AI.equals(kind) || work.attemptId() == null) {
                    return toOutcome(StepResult.NO_CONFIRMED_ADVANCE);
                }
                var attempt = nodeExecutionRepository.findByIdAndRunId(work.attemptId(), work.runId()).orElseThrow();
                return toOutcome(aiNodeExecutionService.continueOwned(work, run.getQueuedGateId(), run, node, attempt));
            }
            int nextAttempt = nodeExecutionRepository.findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(run.getId(),
                    node.getId()).map(NodeExecutionEntity::getAttemptNo).orElse(0) + 1;
            var attempt = NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                    .nodeId(node.getId()).nodeKind(kind).attemptNo(nextAttempt).build();
            var step = new OwnedNodeStep(work, run, node, attempt);
            StepResult result = switch (kind) {
                case NodeKind.AI -> aiNodeExecutionService.execute(step);
                case NodeKind.COMMAND -> commandNodeExecutionService.execute(step);
                case NodeKind.HUMAN_INPUT -> humanGateOpening.execute(step, GateKind.HUMAN_INPUT);
                case NodeKind.HUMAN_APPROVAL -> humanGateOpening.execute(step, GateKind.HUMAN_APPROVAL);
                case NodeKind.EXTERNAL_GATE -> externalGatePreparation.execute(step);
                case NodeKind.TERMINAL -> processOwnedTerminal(step);
                default -> StepResult.NO_CONFIRMED_ADVANCE;
            };
            return toOutcome(result);
        } catch (AcpProcessLimitReachedException | CapacityUnavailableException capacity) {
            return Outcome.CAPACITY_UNAVAILABLE;
        } catch (AcpRuntimeException failure) {
            if (!transitions.isOwnedWorkAt(work, RunStatus.QUEUED)) {
                return toOutcome(StepResult.NO_CONFIRMED_ADVANCE);
            }
            throw failure;
        }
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

    private StepResult processOwnedTerminal(OwnedNodeStep step) {
        var work = step.queued();
        var attempt = step.attempt();
        ownedWorkspace.getObject().requireInitialReady(work);
        acpProcessLifecyclePort.stop(work.runId(), "leave AI section at terminal node");
        var plan = new AttemptPlan(attempt.getId(), attempt.getNodeKind(), attempt.getAttemptNo(), null);
        return StepResult.confirmed(terminals.completeOwnedTerminalNode(work, plan), StepResult.TERMINAL_HANDLED);
    }

    /** A fast answer to a waiting Gate belongs to a fresh tick. */
    public boolean canContinueOwnedTick(RunWork next) {
        var run = getRunEntity(next.runId());
        return run.getStatus() == RunStatus.QUEUED && run.getResourceVersion() == next.resourceVersion()
                && run.getQueuedGateId() == null;
    }

    private RunEntity getRunEntity(UUID runId) {
        return runRepository.findById(runId)
                .orElseThrow(() -> new ValidationException("Run not found: " + runId));
    }
}
