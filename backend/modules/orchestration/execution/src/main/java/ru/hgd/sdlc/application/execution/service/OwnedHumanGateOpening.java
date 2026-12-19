package ru.hgd.sdlc.application.execution.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.GateTxService;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService.AttemptPlan;
import ru.hgd.sdlc.application.execution.RunNodeTransitionTxService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.exception.NodeFailureException;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.result.StepResult;
import ru.hgd.sdlc.application.execution.result.StepResult.TickBoundary;
import ru.hgd.sdlc.application.execution.support.GatePayloadBuilder;
import ru.hgd.sdlc.application.execution.support.HumanApprovalContract;
import ru.hgd.sdlc.domain.auth.RoleAssignments;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunGateMode;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;
import java.util.Optional;

import static ru.hgd.sdlc.application.execution.command.OwnedGateReworkCommand.REWORK_ACCEPTED;

@Service
@RequiredArgsConstructor
public class OwnedHumanGateOpening {
    private final AcpProcessLifecyclePort acpProcessLifecyclePort;
    private final OwnedStepTransitions transitions;
    private final HumanApprovalContract approvalContract;
    private final GatePayloadBuilder gatePayloadBuilder;
    private final GateTxService gateTxService;
    private final RunNodeTransitionTxService nodeTransitions;
    private final OwnedGateInputApplier ownedGateInputs;
    private final OwnedGateApprovalApplier ownedGateApprovals;
    private final OwnedRunWorkspacePreparation ownedWorkspace;
    private final NodeExecutionTxService nodeExecutionTxService;
    private final ExecutionRunRepository runs;
    private final ExecutionNodeExecutionRepository attempts;

    /** Applies a pending decision or starts a new Human Gate under the owner's writer registration. */
    @Transactional(propagation = Propagation.NEVER)
    public StepResult execute(OwnedNodeStep step, GateKind kind) {
        var work = step.queued();
        var run = step.run();
        var node = step.node();
        var attempt = step.attempt();
        Optional<StepResult> pending = kind == GateKind.HUMAN_INPUT && !REWORK_ACCEPTED.equals(run.getQueuedReason())
                ? ownedGateInputs.applyIfPending(work)
                : ownedGateApprovals.applyIfPending(work)
                        .map(applied -> StepResult.confirmed(applied, StepResult.GATE_DECISION_APPLIED));
        if (pending.isPresent()) {
            return pending.get();
        }
        ownedWorkspace.requireInitialReady(work);
        var plan = new AttemptPlan(attempt.getId(), attempt.getNodeKind(), attempt.getAttemptNo(), null);
        var started = NodeExecutionTxService.commitOwnedAttempt(nodeExecutionTxService, work, plan, null);
        if (started.isEmpty()) {
            return StepResult.NO_CONFIRMED_ADVANCE;
        }
        var active = started.get();
        var current = runs.findById(work.runId()).orElseThrow(() -> new ValidationException("Run not found: " + work.runId()));
        var execution = attempts.findByIdAndRunId(attempt.getId(), run.getId()).orElseThrow();
        TickBoundary boundary = TickBoundary.CONTINUE_IF_DISPATCHABLE;
        try {
            boolean skip = shouldSkipGate(current, node);
            if (!skip) {
                boundary = TickBoundary.END_TICK;
            }
            return StepResult.confirmed(open(active, current, node, execution, kind),
                    skip ? StepResult.ROUTED : StepResult.WAITING_FOR_GATE);
        } catch (NodeFailureException failure) {
            return transitions.finishOwnedFailure(active, failure).withFailureBoundary(boundary);
        } catch (ValidationException failure) {
            String code = kind == GateKind.HUMAN_INPUT ? "GATE_INPUT_PREPARATION_FAILED" : "GATE_APPROVAL_PREPARATION_FAILED";
            return transitions.finishOwnedFailure(active, new NodeFailureException(code, failure.getMessage(), true))
                    .withFailureBoundary(boundary);
        } catch (AcpRuntimeException failure) {
            return transitions.finishOwnedFailure(active, new NodeFailureException("ACP_COMPLETION_STOP_UNCONFIRMED",
                    failure.getMessage(), false, failure.getDetails())).withFailureBoundary(boundary);
        }
    }

    public boolean open(RunWork work, RunEntity run, NodeModel node,
            NodeExecutionEntity execution, GateKind kind) {
        boolean input = kind == GateKind.HUMAN_INPUT;
        acpProcessLifecyclePort.stop(run.getId(), input ? "leave AI section for input gate" : "leave AI section for approval gate");
        if (!transitions.isCurrentOwnedRun(work)) {
            return false;
        }
        String assignee;
        if (input) {
            gatePayloadBuilder.createHumanInputOutputFiles(run, node, execution);
            assignee = firstAllowedRole(node.getAllowedRoles());
        } else {
            approvalContract.requireRun(run);
            assignee = HumanApprovalContract.assignee(node).name();
        }
        if (shouldSkipGate(run, node)) {
            return nodeTransitions.skipOwnedHumanGate(work, kind);
        }
        String payload = gatePayloadBuilder.buildOwnedGatePayload(run, node, execution);
        return gateTxService.openOwnedHumanGate(work, kind, assignee, payload);
    }

    static boolean shouldSkipGate(RunEntity run, NodeModel node) {
        RunGateMode gateMode = run.getGateMode() == null ? RunGateMode.REQUIRE_ALL_GATES : run.getGateMode();
        return switch (gateMode) {
            case REQUIRE_ALL_GATES -> false;
            case SKIP_ALL_GATES -> true;
            case REQUIRE_PO_GATES_ONLY -> isNotPoGate(node);
        };
    }

    private static boolean isNotPoGate(NodeModel node) {
        if ("human_approval".equals(node.getNodeKind()) || "human_approval".equals(node.getType())) {
            return HumanApprovalContract.assignee(node)
                    != TeamRole.PRODUCT_OWNER;
        }
        List<String> allowedRoles = node.getAllowedRoles();
        if (allowedRoles == null || allowedRoles.isEmpty()) {
            return true;
        }
        return allowedRoles.stream()
                .filter(r -> r != null && !r.isBlank())
                .noneMatch(r -> "PRODUCT_OWNER".equalsIgnoreCase(r.trim()));
    }

    static String firstAllowedRole(List<String> allowedRoles) {
        if (allowedRoles == null || allowedRoles.isEmpty()) {
            return RoleAssignments.DEFAULT_INPUT_ROLES.getFirst();
        }
        for (String role : allowedRoles) {
            if (role != null && !role.isBlank()) {
                return role;
            }
        }
        return RoleAssignments.DEFAULT_INPUT_ROLES.getFirst();
    }
}
