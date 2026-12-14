package ru.hgd.sdlc.application.catalog.workflow;

import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.RoleAssignments;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;

final class FlowRoleValidation {
    private FlowRoleValidation() {
    }

    static List<String> normalizeInputRoles(String id, List<String> roles) {
        if (roles == null) return null;
        try {
            return roles.stream().map(role -> RoleAssignments.normalize(
                    Role.valueOf(RoleAssignments.normalizeName(role))).name()).toList();
        } catch (IllegalArgumentException | NullPointerException exception) {
            throw new ValidationException("Node " + id + ": invalid allowed_roles value=" + roles);
        }
    }

    static String normalizeTeamRole(String id, String field, String role) {
        try {
            return TeamRole.valueOf(role.trim().toUpperCase(Locale.ROOT)).name();
        } catch (IllegalArgumentException | NullPointerException ex) {
            throw new ValidationException("Node " + id + ": invalid " + field + " value=" + role);
        }
    }

    static List<String> normalizeApprovalReviewers(String id, String assignee, List<String> reviewers) {
        if (reviewers == null) return null;
        String effectiveAssignee = assignee == null ? RoleAssignments.DEFAULT_APPROVAL_ASSIGNEE.name() : assignee;
        var normalized = new ArrayList<String>();
        for (String role : reviewers) normalized.add(normalizeTeamRole(id, "reviewers", role));
        if (normalized.isEmpty() || new HashSet<>(normalized).size() != normalized.size()
                || normalized.contains(effectiveAssignee)) {
            throw new ValidationException("Node " + id + ": invalid reviewers value=" + reviewers);
        }
        return normalized;
    }
}
