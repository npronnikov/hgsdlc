package ru.hgd.sdlc.application.execution.service;

import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.command.GateReworkTransitionCommand;
import ru.hgd.sdlc.application.execution.support.GateDecisionExecution;
import ru.hgd.sdlc.application.execution.support.GateReworkWorkspacePreparation;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RevisitCheckpoint;
import ru.hgd.sdlc.application.execution.support.RevisitWorkspaceService;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RevisitDecision;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

@Service
public class RevisitOrchestrationService {

    private final GateReworkWorkspacePreparation gateReworkWorkspace;
    private final RevisitWorkspaceService revisitWorkspaceService;
    private final RunStateTxService runStateTxService;
    private final AuditTxService auditTxService;
    private final JsonPayloads jsonPayloads;

    public RevisitOrchestrationService(
            GateReworkWorkspacePreparation gateReworkWorkspace,
            RevisitWorkspaceService revisitWorkspaceService,
            RunStateTxService runStateTxService,
            AuditTxService auditTxService,
            JsonPayloads jsonPayloads
    ) {
        this.gateReworkWorkspace = gateReworkWorkspace;
        this.revisitWorkspaceService = revisitWorkspaceService;
        this.runStateTxService = runStateTxService;
        this.auditTxService = auditTxService;
        this.jsonPayloads = jsonPayloads;
    }

    public void revisit(RunEntity run, UUID nodeExecutionId, UUID gateId, RevisitDecision decision) {
        String targetNodeId = TextUtil.trimToNull(decision.targetNodeId());
        if (targetNodeId == null) {
            throw new ValidationException("target_node_id is required for revisit");
        }
        String targetNodeKind = gateReworkWorkspace.requireExecutableTargetKind(run, targetNodeId);

        RunEntity transitionRun = run.usesPerAttemptCheckpoints()
                ? runStateTxService.preparePerAttemptRevisit(run.getId(), nodeExecutionId) : run;
        RevisitWorkspaceService.RevisitWorkspaceResult workspaceResult = revisitWorkspaceService.apply(
                transitionRun,
                nodeExecutionId,
                targetNodeId,
                decision.keepChanges()
        );
        String preAttemptSha = workspaceResult.preAttemptSha();
        if (!run.usesPerAttemptCheckpoints() && !decision.keepChanges() && preAttemptSha != null) {
            auditTxService.appendAudit(
                    run.getId(),
                    nodeExecutionId,
                    gateId,
                    "workspace_rollback_applied",
                    ActorType.SYSTEM,
                    "runtime",
                    jsonPayloads.mapOf(
                            "target_node_id", targetNodeId,
                            "target_node_kind", targetNodeKind,
                            "pre_attempt_sha", preAttemptSha,
                            "checkpoint_ref", workspaceResult.checkpointRef(),
                            "invalidated_execution_ids", workspaceResult.invalidatedExecutionIds(),
                            "invalidated_node_ids", workspaceResult.invalidatedNodeIds()
                    )
            );
        }

        if (run.usesPerAttemptCheckpoints()) {
            runStateTxService.applyPerAttemptRevisitTransition(run.getId(), transitionRun.getResourceVersion(),
                    nodeExecutionId, gateId, targetNodeId, decision.sourceRoute(),
                    decision.keepChanges(), workspaceResult.preAttemptSha(), workspaceResult.checkpointRef(),
                    workspaceResult.selection(), jsonPayloads.mapOf(
                            "source_node_id", decision.sourceNodeId(),
                            "target_node_kind", targetNodeKind,
                            "session_policy", decision.sessionPolicy() == null ? null : decision.sessionPolicy().apiValue(),
                            "rework_instruction", decision.reworkInstruction(), "comment", decision.comment()));
            return;
        }
        runStateTxService.applyTransition(
                run.getId(),
                nodeExecutionId,
                gateId,
                targetNodeId,
                decision.sourceRoute(),
                jsonPayloads.mapOf(
                        "source_node_id", decision.sourceNodeId(),
                        "source_route", decision.sourceRoute(),
                        "target_node_id", targetNodeId,
                        "keep_changes", decision.keepChanges(),
                        "session_policy", decision.sessionPolicy() == null ? null : decision.sessionPolicy().apiValue(),
                        "rework_instruction", decision.reworkInstruction(),
                        "comment", decision.comment(),
                        "pre_attempt_sha", preAttemptSha,
                        "checkpoint_ref", workspaceResult.checkpointRef(),
                        "invalidated_execution_ids", workspaceResult.invalidatedExecutionIds(),
                        "invalidated_node_ids", workspaceResult.invalidatedNodeIds()
                )
        );
        auditTxService.appendAudit(
                run.getId(),
                nodeExecutionId,
                gateId,
                "revisit_requested",
                ActorType.SYSTEM,
                "runtime",
                jsonPayloads.mapOf(
                        "source_node_id", decision.sourceNodeId(),
                        "source_route", decision.sourceRoute(),
                        "target_node_id", targetNodeId,
                        "target_node_kind", targetNodeKind,
                        "keep_changes", decision.keepChanges(),
                        "session_policy", decision.sessionPolicy() == null ? null : decision.sessionPolicy().apiValue(),
                        "rework_instruction", decision.reworkInstruction(),
                        "comment", decision.comment(),
                        "pre_attempt_sha", preAttemptSha,
                        "checkpoint_ref", workspaceResult.checkpointRef(),
                        "invalidated_execution_ids", workspaceResult.invalidatedExecutionIds(),
                        "invalidated_node_ids", workspaceResult.invalidatedNodeIds()
                )
        );
    }

    public void retryFailedExecution(RunEntity run, UUID failedExecutionId) {
        if (!run.usesPerAttemptCheckpoints()) {
            throw new ValidationException("Per-attempt retry requires a per-attempt run");
        }
        RunEntity freshRun = runStateTxService.preparePerAttemptRetry(run.getId(), failedExecutionId);
        RevisitWorkspaceService.RevisitWorkspaceResult restored = revisitWorkspaceService.rollbackFailedExecution(
                freshRun, failedExecutionId);
        auditTxService.appendAudit(freshRun.getId(), failedExecutionId, null,
                "workspace_rollback_applied", ActorType.SYSTEM, "runtime", jsonPayloads.mapOf(
                        "target_node_id", freshRun.getCurrentNodeId(),
                        "target_node_kind", NodeKind.AI,
                        "pre_attempt_sha", restored.preAttemptSha(),
                        "checkpoint_ref", restored.checkpointRef(),
                        "excluded_execution_ids", List.of(failedExecutionId)));
        runStateTxService.applyPerAttemptRetryTransition(freshRun.getId(), freshRun.getResourceVersion(),
                failedExecutionId, restored.preAttemptSha(), restored.checkpointRef());
    }

    public void revisitGateRework(
            RunEntity run,
            UUID nodeExecutionId,
            UUID gateId,
            RevisitDecision decision,
            String actorId,
            String reworkMode,
            String sessionPolicyRequested,
            List<UUID> reviewedArtifactVersionIds,
            String stepSummaryJson,
            long expectedGateVersion,
            GateStatus expectedGateStatus,
            GateKind expectedGateKind,
            long expectedRunVersion,
            long expectedNodeExecutionVersion,
            String expectedNodeKind
    ) {
        revisitGateRework(run, nodeExecutionId, gateId, decision, actorId, reworkMode, sessionPolicyRequested,
                reviewedArtifactVersionIds, stepSummaryJson, expectedGateVersion, expectedGateStatus, expectedGateKind,
                expectedRunVersion, expectedNodeExecutionVersion, expectedNodeKind,
                GateDecisionExecution.human(actorId));
    }

    public void revisitGateRework(
            RunEntity run,
            UUID nodeExecutionId,
            UUID gateId,
            RevisitDecision decision,
            String actorId,
            String reworkMode,
            String sessionPolicyRequested,
            List<UUID> reviewedArtifactVersionIds,
            String stepSummaryJson,
            long expectedGateVersion,
            GateStatus expectedGateStatus,
            GateKind expectedGateKind,
            long expectedRunVersion,
            long expectedNodeExecutionVersion,
            String expectedNodeKind,
            GateDecisionExecution actor
    ) {
        revisitGateRework(run, nodeExecutionId, gateId, decision, actorId, reworkMode, sessionPolicyRequested,
                reviewedArtifactVersionIds, stepSummaryJson, expectedGateVersion, expectedGateStatus, expectedGateKind,
                expectedRunVersion, expectedNodeExecutionVersion, expectedNodeKind, actor, null);
    }

    public RevisitCheckpoint freezeRework(RunEntity run, String targetNodeId, boolean keepChanges) {
        return revisitWorkspaceService.freezeRevisit(run, targetNodeId, keepChanges);
    }

    public void revisitGateRework(RunEntity run, UUID nodeExecutionId, UUID gateId, RevisitDecision decision,
            String actorId, String reworkMode, String sessionPolicyRequested, List<UUID> reviewedArtifactVersionIds,
            String stepSummaryJson, long expectedGateVersion, GateStatus expectedGateStatus, GateKind expectedGateKind,
            long expectedRunVersion, long expectedNodeExecutionVersion, String expectedNodeKind, GateDecisionExecution actor,
            RevisitCheckpoint checkpoint) {
        var transition = prepareGateRework(run, nodeExecutionId, gateId, decision, actorId, reworkMode,
                sessionPolicyRequested, reviewedArtifactVersionIds, stepSummaryJson, expectedGateVersion,
                expectedGateStatus, expectedGateKind, expectedRunVersion, expectedNodeExecutionVersion, expectedNodeKind,
                checkpoint, null);
        commitGateRework(transition, actor);
    }

    GateReworkTransitionCommand prepareGateRework(RunEntity run, UUID nodeExecutionId, UUID gateId,
            RevisitDecision decision, String actorId, String reworkMode, String sessionPolicyRequested,
            List<UUID> reviewedArtifactVersionIds, String stepSummaryJson, long expectedGateVersion,
            GateStatus expectedGateStatus, GateKind expectedGateKind, long expectedRunVersion,
            long expectedNodeExecutionVersion, String expectedNodeKind,
            RevisitCheckpoint checkpoint, RevisitWorkspaceService.RevisitProgress progress) {
        var preparation = gateReworkWorkspace.prepare(run, nodeExecutionId, decision, expectedGateKind,
                checkpoint, progress);
        var preparedRevisit = preparation.workspace();
        String targetNodeId = preparation.targetNodeId();
        String targetNodeKind = preparation.targetNodeKind();
        return new GateReworkTransitionCommand(
                        run.getId(),
                        gateId,
                        nodeExecutionId,
                        decision.sourceNodeId(),
                        decision.sourceRoute(),
                        targetNodeId,
                        targetNodeKind,
                        actorId,
                        reworkMode,
                        decision.comment(),
                        decision.reworkInstruction(),
                        decision.keepChanges(),
                        sessionPolicyRequested,
                        decision.sessionPolicy() == null ? null : decision.sessionPolicy().apiValue(),
                        reviewedArtifactVersionIds,
                        stepSummaryJson,
                        preparedRevisit.preAttemptSha(),
                        preparedRevisit.checkpointRef(),
                        preparedRevisit.invalidatedExecutionIds(),
                        preparedRevisit.invalidatedNodeIds(),
                        preparedRevisit.selection(),
                        expectedGateVersion,
                        expectedGateStatus,
                        expectedGateKind,
                        expectedRunVersion,
                        expectedNodeExecutionVersion,
                        expectedNodeKind
                );
    }

    void commitGateRework(GateReworkTransitionCommand transition, GateDecisionExecution actor) {
        if (transition.expectedGateKind() == GateKind.HUMAN_INPUT) {
            runStateTxService.commitInputGateReworkTransition(transition, actor);
        } else {
            runStateTxService.commitGateReworkTransition(transition, actor);
        }
    }
}
