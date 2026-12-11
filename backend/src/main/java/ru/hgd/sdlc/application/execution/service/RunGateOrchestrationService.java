package ru.hgd.sdlc.application.execution.service;

import ru.hgd.sdlc.domain.shared.ConflictException;

import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.GateTxService;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService.AttemptPlan;
import ru.hgd.sdlc.application.execution.PublishPipelineTxService;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.support.GatePayloadBuilder;
import ru.hgd.sdlc.application.execution.support.HumanApprovalContract;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.domain.auth.RoleAssignments;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.catalog.workflow.TransitionName;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunGateMode;
import ru.hgd.sdlc.domain.execution.RunStatus;

@Service
public class RunGateOrchestrationService {

    private final HumanApprovalContract approvalContract;
    private final GateTxService gateTxService;
    private final NodeExecutionTxService nodeExecutionTxService;
    private final RunStateTxService runStateTxService;
    private final PublishPipelineTxService publishPipelineTxService;
    private final RunPublishService runPublishService;
    private final AuditTxService auditTxService;
    private final JsonPayloads jsonPayloads;
    private final GatePayloadBuilder gatePayloadBuilder;
    private final RunTerminalService runTerminals;
    private final AcpProcessLifecyclePort acpProcessLifecyclePort;

    public RunGateOrchestrationService(
            GateTxService gateTxService,
            NodeExecutionTxService nodeExecutionTxService,
            RunStateTxService runStateTxService,
            PublishPipelineTxService publishPipelineTxService,
            RunPublishService runPublishService,
            AuditTxService auditTxService,
            JsonPayloads jsonPayloads,
            GatePayloadBuilder gatePayloadBuilder,
            RunTerminalService runTerminals,
            AcpProcessLifecyclePort acpProcessLifecyclePort,
            HumanApprovalContract approvalContract
    ) {
        this.approvalContract = approvalContract;
        this.gateTxService = gateTxService;
        this.nodeExecutionTxService = nodeExecutionTxService;
        this.runStateTxService = runStateTxService;
        this.publishPipelineTxService = publishPipelineTxService;
        this.runPublishService = runPublishService;
        this.auditTxService = auditTxService;
        this.jsonPayloads = jsonPayloads;
        this.gatePayloadBuilder = gatePayloadBuilder;
        this.runTerminals = runTerminals;
        this.acpProcessLifecyclePort = acpProcessLifecyclePort;
    }

    public boolean skipOrOpenGate(
            RunStepService stepService,
            RunEntity run,
            NodeModel node,
            NodeExecutionEntity execution,
            GateKind gateKind,
            GateStatus initialStatus
    ) {
        if (gateKind == GateKind.HUMAN_APPROVAL) {
            approvalContract.requireRun(run);
            HumanApprovalContract.assignee(node);
            initialStatus = GateStatus.AWAITING_ASSIGNEE_DECISION;
        }
        if (shouldSkipGate(run, node)) {
            auditTxService.appendAudit(
                    run.getId(),
                    execution.getId(),
                    null,
                    "gate_auto_skipped",
                    ActorType.SYSTEM,
                    "runtime",
                    jsonPayloads.mapOf(
                            "node_id", node.getId(),
                            "gate_kind", gateKind.name().toLowerCase(Locale.ROOT),
                            "allowed_roles", node.getAllowedRoles() == null ? List.of() : node.getAllowedRoles()
                    ));
            if (gateKind == GateKind.HUMAN_INPUT) {
                gatePayloadBuilder.createHumanInputOutputFiles(run, node, execution);
                nodeExecutionTxService.markNodeExecutionSucceeded(run.getId(), execution.getId(), node.getId(), null);
                stepService.applyTransition(run, execution, null, node.getHandlerTransition(TransitionName.ON_SUBMIT), "auto_on_submit");
            } else {
                nodeExecutionTxService.markNodeExecutionSucceeded(run.getId(), execution.getId(), node.getId(), null);
                stepService.applyTransition(run, execution, null, node.getHandlerTransition(TransitionName.ON_APPROVE), "auto_on_approve");
            }
            return true;
        }

        if (gateKind == GateKind.HUMAN_INPUT) {
            gatePayloadBuilder.createHumanInputOutputFiles(run, node, execution);
        }
        String payloadJson = gatePayloadBuilder.buildGatePayload(run, node, execution);
        try {
            gateTxService.openGate(
                    run.getId(),
                    execution.getId(),
                    node.getId(),
                    gateKind,
                    initialStatus,
                    gateKind == GateKind.HUMAN_APPROVAL
                            ? HumanApprovalContract.assignee(node).name()
                            : firstAllowedRole(node.getAllowedRoles()),
                    payloadJson);
        } catch (ConflictException conflict) {
            if (!stepService.isRunCancelled(run.getId())) {
                throw conflict;
            }
        }
        return false;
    }

    boolean openOwnedHumanGate(RunStepService steps, RunWork work, RunEntity run, NodeModel node,
            NodeExecutionEntity execution, GateKind kind) {
        boolean input = kind == GateKind.HUMAN_INPUT;
        acpProcessLifecyclePort.stop(run.getId(), input ? "leave AI section for input gate" : "leave AI section for approval gate");
        if (!steps.isCurrentOwnedRun(work)) {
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
            return runStateTxService.skipOwnedHumanGate(work, kind);
        }
        String payload = gatePayloadBuilder.buildOwnedGatePayload(run, node, execution);
        return gateTxService.openOwnedHumanGate(work, kind, assignee, payload);
    }

    public boolean completeTerminalNode(RunEntity run, NodeModel node, NodeExecutionEntity execution) {
        RunStatus terminalStatus = runTerminals.resolveTerminalStatus(run.getId());
        if (terminalStatus == RunStatus.FAILED) {
            runStateTxService.completeRun(run.getId(), execution.getId(), node.getId(), RunStatus.FAILED);
            acpProcessLifecyclePort.stop(run.getId(), "run failed at terminal node");
            return false;
        }
        publishPipelineTxService.markRunWaitingPublish(run.getId(), execution.getId(), node.getId());
        runPublishService.dispatchPublish(run.getId());
        return false;
    }

    public boolean completeOwnedTerminalNode(RunWork work, AttemptPlan plan) {
        return runTerminals.completeOwnedTerminalNode(work, plan);
    }

    private boolean shouldSkipGate(RunEntity run, NodeModel node) {
        RunGateMode gateMode = run.getGateMode() == null ? RunGateMode.REQUIRE_ALL_GATES : run.getGateMode();
        return switch (gateMode) {
            case REQUIRE_ALL_GATES -> false;
            case SKIP_ALL_GATES -> true;
            case REQUIRE_PO_GATES_ONLY -> isNotPoGate(node);
        };
    }

    private boolean isNotPoGate(NodeModel node) {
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

    private String firstAllowedRole(List<String> allowedRoles) {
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
