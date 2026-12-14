package ru.hgd.sdlc.application.execution.support;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.command.ApproveGateCommand;
import ru.hgd.sdlc.application.execution.command.GateApprovalTransitionCommand;
import ru.hgd.sdlc.application.execution.command.GateReworkTransitionCommand;
import ru.hgd.sdlc.application.execution.command.ReworkGateCommand;
import ru.hgd.sdlc.domain.catalog.workflow.TransitionName;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RevisitDecision;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class GateDecisionPreparation {
    private final GateDecisionPolicyService gateDecisionPolicyService;
    private final GateApproveCommitService gateApproveCommitService;
    private final GateStepSummaryBuilder gateStepSummaryBuilder;
    private final GateReworkWorkspacePreparation gateReworkWorkspace;
    private final JsonPayloads jsonPayloads;

    public GateApprovalTransitionCommand prepareApproval(RunEntity run, GateInstanceEntity gate, NodeModel node,
            NodeExecutionEntity gateExecution, ApproveGateCommand command, GateDecisionExecution actor,
            GateCommitIdentityResolver.ApprovalIdentity approvalIdentity, GateApproveCommitService.AcceptedReview review) {
        String transitionTarget = node.getHandlerTransition(TransitionName.ON_APPROVE);
        gateDecisionPolicyService.validateTransition(run, transitionTarget, TransitionName.ON_APPROVE);
        String approverUsername = approvalLogin(actor);
        String commitActor = approverUsername == null ? actor.actorId() : approverUsername;
        var approveCommits = review == null
                ? gateApproveCommitService.commitApproveRepositories(run, gate, command.comment(), commitActor, approvalIdentity)
                : gateApproveCommitService.commitApproveRepositories(run, gate, command.comment(), commitActor, approvalIdentity, review);
        String approveCommitSha = approveCommits.stream()
                .filter(result -> TextUtil.trimToNull(result.commitSha()) != null)
                .map(GateApproveCommitService.RepositoryCommitResult::commitSha)
                .findFirst()
                .orElse(null);
        Map<String, Object> approveCommitAuditPayload = jsonPayloads.mapOf(
                "commit_sha", approveCommitSha,
                "repositories", approveCommits.stream()
                        .map(result -> jsonPayloads.mapOf(
                                "alias", result.alias(),
                                "status", result.status(),
                                "commit_sha", result.commitSha()
                        ))
                        .toList()
        );
        var summary = gateStepSummaryBuilder.buildGateApproveStepSummary(
                node, gateExecution, TextUtil.trimToNull(command.comment()));
        actor.appendAudit(summary);
        if (actor.actorType() == ActorType.SYSTEM) summary.put("actions", List.of("system_approved"));
        return new GateApprovalTransitionCommand(
                run.getId(),
                gate.getId(),
                gate.getNodeExecutionId(),
                gate.getNodeId(),
                command.expectedGateVersion(),
                gate.getStatus(),
                gate.getGateKind(),
                run.getResourceVersion(),
                gateExecution.getResourceVersion(),
                gateExecution.getNodeKind(),
                actor.actorId(),
                TextUtil.trimToNull(command.comment()),
                command.reviewedArtifactVersionIds(),
                approveCommitAuditPayload,
                jsonPayloads.toJson(summary),
                transitionTarget
        );
    }

    public GateReworkTransitionCommand prepareRework(RunEntity run, GateInstanceEntity gate, NodeModel node,
            NodeExecutionEntity execution, ReworkGateCommand command, GateDecisionExecution actor, String instruction,
            String sessionPolicyRequested, RevisitCheckpoint checkpoint,
            RevisitWorkspaceService.RevisitProgress progress) {
        String target = node.getHandlerTransition(TransitionName.ON_REWORK);
        if (target == null) {
            throw new ValidationException("on_rework transition is not configured for this gate node: " + node.getId());
        }
        var plan = gateDecisionPolicyService.resolveReworkPlan(run, gateDecisionPolicyService.parseFlowSnapshot(run),
                target, command);
        var summary = gateStepSummaryBuilder.buildGateReworkStepSummary(node, execution,
                plan.keepChanges(), plan.sessionPolicyEffective().apiValue(), instruction, TextUtil.trimToNull(command.comment()));
        actor.appendAudit(summary);
        if (actor.actorType() == ActorType.SYSTEM) summary.put("actions", List.of("system_requested_rework"));
        var decision = new RevisitDecision(gate.getNodeId(), TransitionName.ON_REWORK, target, plan.keepChanges(),
                plan.sessionPolicyEffective(), instruction, TextUtil.trimToNull(command.comment()));
        return gateReworkWorkspace.prepareTransition(run, gate.getNodeExecutionId(), gate.getId(), decision,
                actor.actorId(), plan.effectiveMode(), sessionPolicyRequested, command.reviewedArtifactVersionIds(),
                jsonPayloads.toJson(summary), command.expectedGateVersion(), gate.getStatus(), gate.getGateKind(),
                run.getResourceVersion(), execution.getResourceVersion(), execution.getNodeKind(), checkpoint, progress);
    }

    public String approvalLogin(GateDecisionExecution actor) {
        if (actor.actorType() == ActorType.HUMAN || actor.cycleId() != null) {
            if (TextUtil.trimToNull(actor.initiatedByUsername()) == null) {
                throw new ValidationException("Human approval username is required");
            }
            return actor.initiatedByUsername();
        }
        return null;
    }
}
