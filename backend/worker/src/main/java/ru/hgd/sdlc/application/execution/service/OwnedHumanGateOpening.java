package ru.hgd.sdlc.application.execution.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.GateTxService;
import ru.hgd.sdlc.application.execution.RunNodeTransitionTxService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.support.GatePayloadBuilder;
import ru.hgd.sdlc.application.execution.support.HumanApprovalContract;
import ru.hgd.sdlc.domain.auth.RoleAssignments;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunGateMode;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.util.List;

@Service
@RequiredArgsConstructor
public class OwnedHumanGateOpening {
    private final AcpProcessLifecyclePort acpProcessLifecyclePort;
    private final RunWorkerQueueRepository workerQueue;
    private final HumanApprovalContract approvalContract;
    private final GatePayloadBuilder gatePayloadBuilder;
    private final GateTxService gateTxService;
    private final RunNodeTransitionTxService nodeTransitions;

    public boolean open(RunWork work, RunEntity run, NodeModel node,
            NodeExecutionEntity execution, GateKind kind) {
        boolean input = kind == GateKind.HUMAN_INPUT;
        acpProcessLifecyclePort.stop(run.getId(), input ? "leave AI section for input gate" : "leave AI section for approval gate");
        if (!isCurrentOwnedRun(work)) {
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

    private boolean isCurrentOwnedRun(RunWork work) {
        return workerQueue.findOwnedRun(new Identity(work.workerId(), work.incarnationId()), work.runId())
                .filter(row -> row.status() == RunStatus.RUNNING && work.equals(row.fence()))
                .isPresent();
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
