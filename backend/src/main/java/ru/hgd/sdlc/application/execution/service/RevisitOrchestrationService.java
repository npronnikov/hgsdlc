package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.support.GateDecisionExecution;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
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

    private final ObjectMapper objectMapper;
    private final RevisitWorkspaceService revisitWorkspaceService;
    private final RunStateTxService runStateTxService;
    private final AuditTxService auditTxService;
    private final JsonPayloads jsonPayloads;

    public RevisitOrchestrationService(
            ObjectMapper objectMapper,
            RevisitWorkspaceService revisitWorkspaceService,
            RunStateTxService runStateTxService,
            AuditTxService auditTxService,
            JsonPayloads jsonPayloads
    ) {
        this.objectMapper = objectMapper;
        this.revisitWorkspaceService = revisitWorkspaceService;
        this.runStateTxService = runStateTxService;
        this.auditTxService = auditTxService;
        this.jsonPayloads = jsonPayloads;
    }

    public boolean revisitOwned(RunWork work, RunEntity run, RevisitDecision decision, String stepSummaryJson) {
        var target = requireTargetNode(run, decision.targetNodeId());
        String targetKind = normalizeNodeKind(target);
        if (!NodeKind.AI.equals(targetKind) && !NodeKind.COMMAND.equals(targetKind)) {
            throw new ValidationException("revisit target must be ai or command: " + decision.targetNodeId());
        }
        var prepared = revisitWorkspaceService.prepareOwnedRevisit(run, work.attemptId(), decision.targetNodeId(),
                decision.keepChanges());
        return runStateTxService.completeOwnedRevisit(work, decision, targetKind, prepared, stepSummaryJson);
    }

    public void revisit(RunEntity run, UUID nodeExecutionId, UUID gateId, RevisitDecision decision) {
        String targetNodeId = TextUtil.trimToNull(decision.targetNodeId());
        if (targetNodeId == null) {
            throw new ValidationException("target_node_id is required for revisit");
        }
        NodeModel targetNode = requireTargetNode(run, targetNodeId);
        String targetNodeKind = normalizeNodeKind(targetNode);
        if (!NodeKind.AI.equals(targetNodeKind) && !NodeKind.COMMAND.equals(targetNodeKind)) {
            throw new ValidationException("revisit target must be ai or command: " + targetNodeId);
        }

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

    public RevisitWorkspaceService.RevisitCheckpoint restoreOwnedRetry(RunEntity run, UUID attemptId) {
        var checkpoint = revisitWorkspaceService.verifyCheckpoint(run, attemptId);
        revisitWorkspaceService.restoreCheckpoint(run, checkpoint);
        return checkpoint;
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

    public RevisitWorkspaceService.RevisitCheckpoint freezeRework(RunEntity run, String targetNodeId, boolean keepChanges) {
        return revisitWorkspaceService.freezeRevisit(run, targetNodeId, keepChanges);
    }

    public void revisitGateRework(RunEntity run, UUID nodeExecutionId, UUID gateId, RevisitDecision decision,
            String actorId, String reworkMode, String sessionPolicyRequested, List<UUID> reviewedArtifactVersionIds,
            String stepSummaryJson, long expectedGateVersion, GateStatus expectedGateStatus, GateKind expectedGateKind,
            long expectedRunVersion, long expectedNodeExecutionVersion, String expectedNodeKind, GateDecisionExecution actor,
            RevisitWorkspaceService.RevisitCheckpoint checkpoint) {
        var transition = prepareGateRework(run, nodeExecutionId, gateId, decision, actorId, reworkMode,
                sessionPolicyRequested, reviewedArtifactVersionIds, stepSummaryJson, expectedGateVersion,
                expectedGateStatus, expectedGateKind, expectedRunVersion, expectedNodeExecutionVersion, expectedNodeKind,
                checkpoint, null);
        commitGateRework(transition, actor);
    }

    RunStateTxService.GateReworkTransitionCommand prepareGateRework(RunEntity run, UUID nodeExecutionId, UUID gateId,
            RevisitDecision decision, String actorId, String reworkMode, String sessionPolicyRequested,
            List<UUID> reviewedArtifactVersionIds, String stepSummaryJson, long expectedGateVersion,
            GateStatus expectedGateStatus, GateKind expectedGateKind, long expectedRunVersion,
            long expectedNodeExecutionVersion, String expectedNodeKind,
            RevisitWorkspaceService.RevisitCheckpoint checkpoint, RevisitWorkspaceService.RevisitProgress progress) {
        String targetNodeId = TextUtil.trimToNull(decision.targetNodeId());
        if (targetNodeId == null) {
            throw new ValidationException("target_node_id is required for revisit");
        }
        NodeModel targetNode = requireTargetNode(run, targetNodeId);
        String targetNodeKind = normalizeNodeKind(targetNode);
        if (!NodeKind.AI.equals(targetNodeKind) && !NodeKind.COMMAND.equals(targetNodeKind)) {
            throw new ValidationException("revisit target must be ai or command: " + targetNodeId);
        }

        RevisitWorkspaceService.PreparedRevisit preparedRevisit;
        if (progress != null) {
            preparedRevisit = revisitWorkspaceService.prepareOwnedRevisit(run, nodeExecutionId, targetNodeId,
                    decision.keepChanges(), checkpoint, progress);
        } else if (expectedGateKind == GateKind.HUMAN_INPUT) {
            preparedRevisit = revisitWorkspaceService.prepareInputGateRework(run, nodeExecutionId, targetNodeId,
                    decision.keepChanges());
        } else {
            preparedRevisit = revisitWorkspaceService.prepareRevisit(run, nodeExecutionId, targetNodeId,
                    decision.keepChanges(), checkpoint);
        }
        return new RunStateTxService.GateReworkTransitionCommand(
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

    void commitGateRework(RunStateTxService.GateReworkTransitionCommand transition, GateDecisionExecution actor) {
        if (transition.expectedGateKind() == GateKind.HUMAN_INPUT) {
            runStateTxService.commitInputGateReworkTransition(transition, actor);
        } else {
            runStateTxService.commitGateReworkTransition(transition, actor);
        }
    }

    private NodeModel requireTargetNode(RunEntity run, String nodeId) {
        FlowModel flowModel;
        try {
            flowModel = objectMapper.readValue(run.getFlowSnapshotJson(), FlowModel.class);
        } catch (JsonProcessingException ex) {
            throw new ValidationException("Invalid run flow_snapshot_json");
        }
        if (flowModel.getNodes() == null || flowModel.getNodes().isEmpty()) {
            throw new ValidationException("Flow nodes are empty");
        }
        return flowModel.getNodes().stream()
                .filter(candidate -> nodeId.equals(candidate.getId()))
                .findFirst()
                .orElseThrow(() -> new ValidationException("Node not found in flow: " + nodeId));
    }

    private String normalizeNodeKind(NodeModel node) {
        String kind = TextUtil.trimToNull(node.getNodeKind());
        if (kind == null) {
            kind = TextUtil.trimToNull(node.getType());
        }
        if (kind == null && node.getGateKind() != null) {
            kind = node.getGateKind();
        }
        if (kind == null) {
            return "";
        }
        String normalized = TextUtil.normalize(kind);
        if (NodeKind.EXTERNAL_COMMAND.equals(normalized)) {
            return NodeKind.COMMAND;
        }
        return normalized;
    }
}
