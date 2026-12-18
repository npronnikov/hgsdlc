package ru.hgd.sdlc.application.execution.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import ru.hgd.sdlc.application.authz.port.in.AuthorizeUseCase;
import ru.hgd.sdlc.application.benchmark.BenchmarkGatePolicy;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.project.port.in.ProjectQueries;
import ru.hgd.sdlc.application.team.port.in.TeamIdentityQueries;
import ru.hgd.sdlc.domain.auth.RoleAssignments;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.team.Team;
import ru.hgd.sdlc.domain.team.TeamStatus;

import java.util.UUID;

public class GateAssigneePolicy {
    private final AuthorizeUseCase authorization;
    private final BenchmarkGatePolicy benchmarkPolicy;
    private final ProjectQueries projects;
    private final TeamIdentityQueries teams;
    private final ObjectMapper objectMapper;

    public GateAssigneePolicy(AuthorizeUseCase authorization, BenchmarkGatePolicy benchmarkPolicy,
            ProjectQueries projects, TeamIdentityQueries teams, ObjectMapper objectMapper) {
        this.authorization = authorization;
        this.benchmarkPolicy = benchmarkPolicy;
        this.projects = projects;
        this.teams = teams;
        this.objectMapper = objectMapper;
    }

    RunEntity requireReadAccess(UUID runId, User actor) {
        if (actor == null || !actor.isEnabled()) {
            throw new ForbiddenException("An active account is required to access gate review");
        }
        return authorization.requireRunView(runId, actor);
    }

    public void requireAssignee(UUID runId, TeamRole assignee, User actor) {
        RunEntity run = requireReadAccess(runId, actor);
        requireAssignee(run, assignee, actor);
    }

    public void requireAssignee(GateInstanceEntity gate, User actor) {
        RunEntity run = requireReadAccess(gate.getRunId(), actor);
        var node = assigneeNode(gate, run);
        requireAssignee(run, node.getAssignee() == null ? null : HumanApprovalContract.assignee(node), actor);
    }

    public void requireAssigneeAccess(GateInstanceEntity gate, User actor) {
        RunEntity run = requireReadAccess(gate.getRunId(), actor);
        var node = assigneeNode(gate, run);
        requireAssigneeRole(run, node.getAssignee() == null ? null : HumanApprovalContract.assignee(node), actor);
    }

    private void requireAssignee(RunEntity run, TeamRole assignee, User actor) {
        benchmarkPolicy.enforceHumanDecisionAllowed(BenchmarkGateContext.fromRun(run), actor);
        requireAssigneeRole(run, assignee, actor);
    }

    private void requireAssigneeRole(RunEntity run, TeamRole assignee, User actor) {
        requireActiveProjectTeam(run);
        if (!authorization.isPlatformOperator(actor)
                && RoleAssignments.approvalAssigneeRoles(assignee).stream().noneMatch(actor::hasTeamRole)) {
            throw new ForbiddenException("Actor role is not allowed as gate assignee");
        }
    }

    NodeModel assigneeNode(GateInstanceEntity gate, RunEntity run) {
        var node = RunFlowSnapshot.requireNode(RunFlowSnapshot.parse(objectMapper, run), gate.getNodeId());
        if (!NodeKind.HUMAN_APPROVAL.equals(RunFlowSnapshot.normalizeNodeKind(node))
                || !HumanApprovalContract.assignee(node).name().equals(gate.getAssigneeRole())) {
            throw new ValidationException("Approval gate does not match its launch snapshot");
        }
        return node;
    }

    UUID requireActiveProjectTeam(RunEntity run) {
        Project project = projects.findById(run.getProjectId())
                .orElseThrow(() -> new NotFoundException("Project not found: " + run.getProjectId()));
        UUID teamId = project.getTeamId();
        if (teamId == null) {
            throw new ForbiddenException("Gate review requires an active project team");
        }
        Team team = teams.findById(teamId)
                .orElseThrow(() -> new NotFoundException("Team not found: " + teamId));
        if (team.getStatus() != TeamStatus.ACTIVE) {
            throw new ForbiddenException("Gate review requires an active project team");
        }
        return teamId;
    }
}
