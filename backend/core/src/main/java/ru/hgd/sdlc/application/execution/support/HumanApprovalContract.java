package ru.hgd.sdlc.application.execution.support;

import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.auth.RoleAssignments;
import ru.hgd.sdlc.domain.execution.*;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/** Immutable launch and gate boundary. Missing markers never acquire the new contract. */
public final class HumanApprovalContract {
    public static final String KEY = "human_approval_contract";
    public static final String VERSION = "role_review_v1";
    public static final String FINALIZATION_INTENT_KEY = "finalization_intent";
    private final JsonPayloads json;

    public HumanApprovalContract(JsonPayloads json) { this.json = json; }

    public void requireRun(RunEntity run) {
        requireMarker(json.parseMap(run.getLaunchParamsJson()));
    }

    public void requireGate(GateInstanceEntity gate) {
        requireMarker(json.parseMap(gate.getPayloadJson()));
        if (gate.getAssigneeRole() == null) throw new ValidationException("Missing approval assignee snapshot");
        TeamRole.valueOf(gate.getAssigneeRole());
    }

    private static void requireMarker(Map<String, Object> payload) {
        if (!VERSION.equals(payload.get(KEY))) {
            throw new ValidationException("Unsupported human approval contract: start a new run");
        }
    }

    public void requireNoFinalizationIntent(GateInstanceEntity gate) {
        if (json.parseMap(gate.getPayloadJson()).containsKey(FINALIZATION_INTENT_KEY)) {
            throw new ConflictException("Gate finalization is pending or complete");
        }
    }

    public static void requireApprovalContext(GateInstanceEntity gate, RunEntity run) {
        if (gate.getGateKind() != GateKind.HUMAN_APPROVAL
                || !Objects.equals(gate.getRunId(), run.getId())
                || !Objects.equals(gate.getNodeId(), run.getCurrentNodeId())
                || (run.getStatus() != RunStatus.WAITING_GATE
                    && run.getStatus() != RunStatus.HUMAN_TAKEOVER)
                || run.getClearedAt() != null) {
            throw new ConflictException("Approval gate is not the current available run gate");
        }
    }

    public static boolean isAssigneePhase(GateStatus status) {
        return status == GateStatus.AWAITING_ASSIGNEE_DECISION
                || status == GateStatus.AWAITING_FINAL_ASSIGNEE_DECISION;
    }

    public static TeamRole assignee(NodeModel node) {
        if (node.getAllowedRoles() != null) throw new ValidationException("human_approval allowed_roles is unsupported");
        return node.getAssignee() == null ? RoleAssignments.DEFAULT_APPROVAL_ASSIGNEE
                : TeamRole.valueOf(node.getAssignee().trim().toUpperCase(Locale.ROOT));
    }

    public static List<TeamRole> assigneeRoles(NodeModel node) {
        TeamRole snapshotRole = assignee(node);
        return RoleAssignments.approvalAssigneeRoles(node.getAssignee() == null ? null : snapshotRole);
    }

    public static List<String> reviewers(NodeModel node) {
        return node.getReviewers() == null ? List.of() : node.getReviewers().stream()
                .map(role -> TeamRole.valueOf(role.trim().toUpperCase(Locale.ROOT)).name()).toList();
    }

    public GateStatus takeoverOrigin(String payloadJson) {
        Object raw = json.parseMap(payloadJson).get("takeover");
        if (raw instanceof Map<?, ?> takeover) {
            Object origin = takeover.get("origin_approval_phase");
            for (GateStatus phase : List.of(GateStatus.AWAITING_ASSIGNEE_DECISION,
                    GateStatus.AWAITING_FINAL_ASSIGNEE_DECISION)) {
                if (phase.name().equals(origin)) return phase;
            }
        }
        throw new ValidationException("Missing or invalid takeover origin approval phase");
    }
}
