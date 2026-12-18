package ru.hgd.sdlc.application.catalog.workflow;

import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.auth.RoleAssignments;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;
import java.util.Locale;

/** Catalog's immutable human approval node contract, shared by validation and Run admission. */
public final class HumanApprovalNodePolicy {
    private HumanApprovalNodePolicy() {}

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

}
