package ru.hgd.sdlc.application.execution.support;

import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.authz.port.in.AuthorizeUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.team.port.out.TeamRepository;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.auth.RoleAssignments;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateReviewSlotEntity;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.team.Team;
import ru.hgd.sdlc.domain.team.TeamStatus;

/** Current access, configured/default assignee roles, exact reviewer roles and phase checks. */
@Component
public class GateReviewPolicyService {
    private final HumanApprovalContract approvalContract;
    private final AuthorizeUseCase authorization;
    private final GateDecisionPolicyService decisions;
    private final ProjectRepository projects;
    private final TeamRepository teams;
    private final ExecutionRunRepository runs;
    private final ExecutionNodeExecutionRepository executions;
    private final ru.hgd.sdlc.application.benchmark.BenchGatePolicyService benchmarkPolicy;

    public GateReviewPolicyService(
            AuthorizeUseCase authorization,
            ProjectRepository projects,
            TeamRepository teams,
            ExecutionRunRepository runs,
            ExecutionNodeExecutionRepository executions,
            ru.hgd.sdlc.application.benchmark.BenchGatePolicyService benchmarkPolicy,
            GateDecisionPolicyService decisions,
            HumanApprovalContract approvalContract
    ) {
        this.approvalContract = approvalContract;
        this.authorization = authorization;
        this.projects = projects;
        this.teams = teams;
        this.runs = runs;
        this.executions = executions;
        this.benchmarkPolicy = benchmarkPolicy;
        this.decisions = decisions;
    }

    public RunEntity requireReadAccess(UUID runId, User actor) {
        if (actor == null || !actor.isEnabled()) {
            throw new ForbiddenException("An active account is required to access gate review");
        }
        return authorization.requireRunView(runId, actor);
    }

    public ru.hgd.sdlc.application.execution.result.InputGatePermissionsResult inputPermissions(
            GateInstanceEntity gate, User actor) {
        RunEntity run = requireReadAccess(gate.getRunId(), actor);
        if (gate.getGateKind() != GateKind.HUMAN_INPUT) {
            throw new ru.hgd.sdlc.domain.shared.ValidationException("Gate is not human_input; use review permissions");
        }
        var node = decisions.requireNode(decisions.parseFlowSnapshot(run), gate.getNodeId());
        boolean view = allowed(() -> decisions.enforceGateReadRole(node, actor));
        boolean submit = allowed(() -> {
            requireInputAction(gate, run, node, actor);
            decisions.validateSubmitInputGateState(gate, gate.getResourceVersion());
        });
        boolean rework = allowed(() -> {
            requireInputAction(gate, run, node, actor);
            decisions.validateReworkGateState(gate, gate.getResourceVersion());
            String target = node.getHandlerTransition(ru.hgd.sdlc.domain.catalog.workflow.TransitionName.ON_REWORK);
            if (target == null) throw new ru.hgd.sdlc.domain.shared.ValidationException("on_rework is not configured");
            decisions.requireNode(decisions.parseFlowSnapshot(run), target);
        });
        return new ru.hgd.sdlc.application.execution.result.InputGatePermissionsResult(gate.getId(), run.getId(),
                gate.getGateKind(), gate.getStatus(), gate.getResourceVersion(),
                new ru.hgd.sdlc.application.execution.result.InputGatePermissionsResult.Permissions(view, submit, rework,
                        allowed(() -> requireDiscussionAction(gate, run, java.util.List.of(), actor))));
    }

    public void requireInputAction(GateInstanceEntity gate, RunEntity run,
            ru.hgd.sdlc.application.catalog.workflow.result.NodeModel node, User actor) {
        authorization.requireGateRespond(gate.getId(), actor);
        decisions.requireCurrentInput(run, gate, node);
        decisions.enforceGateRole(node, actor);
        benchmarkPolicy.enforceHumanInputAllowed(run, actor);
    }

    private boolean allowed(Runnable guard) {
        try { guard.run(); return true; }
        catch (ForbiddenException | ConflictException | NotFoundException
                | ru.hgd.sdlc.domain.shared.ValidationException ex) { return false; }
    }

    /** Known-gate mutations expose denied access as 403; absent runs still retain their 404. */
    public RunEntity requireMutationAccess(UUID runId, User actor) {
        try {
            return requireReadAccess(runId, actor);
        } catch (NotFoundException ex) {
            if (runs.findById(runId).isEmpty()) throw ex;
            throw new ForbiddenException("Actor cannot access this gate review");
        }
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

    private void requireAssignee(RunEntity run, TeamRole assignee, User actor) {
        requireHumanWriteAccess(run, actor);
        requireActiveProjectTeam(run);
        if (!authorization.isPlatformOperator(actor)
                && RoleAssignments.approvalAssigneeRoles(assignee).stream().noneMatch(actor::hasTeamRole)) {
            throw new ForbiddenException("Actor role is not allowed as gate assignee");
        }
    }

    private ru.hgd.sdlc.application.catalog.workflow.result.NodeModel assigneeNode(
            GateInstanceEntity gate, RunEntity run) {
        var node = decisions.requireNode(decisions.parseFlowSnapshot(run), gate.getNodeId());
        if (!"human_approval".equals(decisions.normalizeNodeKind(node))
                || !HumanApprovalContract.assignee(node).name().equals(gate.getAssigneeRole())) {
            throw new ru.hgd.sdlc.domain.shared.ValidationException("Approval gate does not match its launch snapshot");
        }
        return node;
    }

    public void requireReviewer(UUID runId, TeamRole reviewerRole, UUID ownerId, User actor) {
        RunEntity run = requireReadAccess(runId, actor);
        requireHumanWriteAccess(run, actor);
        UUID projectTeamId = requireActiveProjectTeam(run);
        if (!actor.isTeamUser() || !actor.belongsToTeam(projectTeamId) || actor.getId() == null) {
            throw new ForbiddenException("Reviewer must be a current member of the project team");
        }
        // A claimed slot remains attached to its user UUID, even after login or role changes.
        boolean eligible = ownerId == null ? actor.hasTeamRole(reviewerRole) : ownerId.equals(actor.getId());
        if (!eligible) {
            throw new ForbiddenException("Actor cannot claim or act in this reviewer slot");
        }
    }

    /** Fresh/pending writes enforce benchmark mode after completed-receipt replay is considered. */
    public void requireHumanWriteAccess(RunEntity run, User actor) {
        benchmarkPolicy.enforceHumanDecisionAllowed(run, actor);
    }

    public void requireAssigneeAction(GateInstanceEntity gate, RunEntity run, User actor) {
        approvalContract.requireRun(run);
        approvalContract.requireGate(gate);
        requireApprovalContext(gate, run);
        approvalContract.requireNoFinalizationIntent(gate);
        if (!HumanApprovalContract.isAssigneePhase(gate.getStatus())) {
            throw new ConflictException("Gate is not awaiting an assignee decision");
        }
        requireAssignee(gate, actor);
    }

    public void requireTakeoverAction(GateInstanceEntity gate, RunEntity run, User actor) {
        approvalContract.requireRun(run);
        approvalContract.requireGate(gate);
        requireApprovalContext(gate, run);
        approvalContract.requireNoFinalizationIntent(gate);
        if (!HumanApprovalContract.isAssigneePhase(gate.getStatus())
                && gate.getStatus() != GateStatus.TAKEOVER_IN_PROGRESS) {
            throw new ConflictException("Takeover is unavailable during review");
        }
        requireAssignee(gate, actor);
    }

    public void requireReviewerAction(GateInstanceEntity gate, RunEntity run,
            GateReviewSlotEntity slot, User actor) {
        approvalContract.requireRun(run);
        approvalContract.requireGate(gate);
        requireApprovalContext(gate, run);
        approvalContract.requireNoFinalizationIntent(gate);
        if (gate.getStatus() != GateStatus.REVIEW_IN_PROGRESS) {
            throw new ConflictException("Gate review is not in progress");
        }
        requireReviewer(run.getId(), slot.getReviewerRole(), slot.getReviewerUserId(), actor);
    }

    /** Discussion membership is independent of slot availability, ownership and personal verdict. */
    public void requireDiscussionAccess(GateInstanceEntity gate, RunEntity run,
            java.util.List<GateReviewSlotEntity> slots, User actor) {
        requireMutationAccess(run.getId(), actor);
        UUID teamId = requireActiveProjectTeam(run);
        if (authorization.isPlatformOperator(actor)) return;
        if (!actor.isTeamUser() || !actor.belongsToTeam(teamId) || actor.getId() == null) {
            throw new ForbiddenException("Discussion requires current project team membership");
        }
        var node = assigneeNode(gate, run);
        if (HumanApprovalContract.assigneeRoles(node).stream().anyMatch(actor::hasTeamRole)
                || slots.stream().anyMatch(slot -> actor.getId().equals(slot.getReviewerUserId()))) return;
        if (HumanApprovalContract.reviewers(node).stream()
                .anyMatch(role -> actor.hasTeamRole(TeamRole.valueOf(role)))) return;
        throw new ForbiddenException("Actor does not have a configured discussion role or owned reviewer slot");
    }

    /** History access does not require the input gate to remain current or writable. */
    public void requireDiscussionRead(GateInstanceEntity gate, RunEntity run, User actor) {
        requireReadAccess(run.getId(), actor);
        if (!Objects.equals(gate.getRunId(), run.getId())) {
            throw new NotFoundException("Gate does not belong to this run");
        }
        if (gate.getGateKind() == GateKind.HUMAN_INPUT) {
            var node = decisions.requireNode(decisions.parseFlowSnapshot(run), gate.getNodeId());
            if (!"human_input".equals(decisions.normalizeNodeKind(node))) {
                throw new ru.hgd.sdlc.domain.shared.ValidationException("Input gate does not match its launch snapshot");
            }
            decisions.enforceGateReadRole(node, actor);
        } else {
            approvalContract.requireGate(gate);
        }
    }

    public void requireDiscussionAction(GateInstanceEntity gate, RunEntity run,
            java.util.List<GateReviewSlotEntity> slots, User actor) {
        if (gate.getGateKind() == GateKind.HUMAN_INPUT) {
            requireMutationAccess(run.getId(), actor);
            var node = decisions.requireNode(decisions.parseFlowSnapshot(run), gate.getNodeId());
            requireInputAction(gate, run, node, actor);
            decisions.validateSubmitInputGateState(gate, gate.getResourceVersion());
            return;
        }
        approvalContract.requireRun(run);
        approvalContract.requireGate(gate);
        requireApprovalContext(gate, run);
        approvalContract.requireNoFinalizationIntent(gate);
        if (!HumanApprovalContract.isAssigneePhase(gate.getStatus()) && gate.getStatus() != GateStatus.REVIEW_IN_PROGRESS) {
            throw new ConflictException("Gate is unavailable for comments");
        }
        requireDiscussionAccess(gate, run, slots, actor);
        requireHumanWriteAccess(run, actor);
    }

    public void requireReviewExecution(GateInstanceEntity gate, RunEntity run) {
        var execution = executions.findById(gate.getNodeExecutionId())
                .orElseThrow(() -> new ConflictException("Approval gate execution is missing"));
        decisions.requireCurrentExecution(run, gate, execution);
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

    private UUID requireActiveProjectTeam(RunEntity run) {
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
