package ru.hgd.sdlc.application.execution;

import jakarta.persistence.OptimisticLockException;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.command.GateApprovalTransitionCommand;
import ru.hgd.sdlc.application.execution.command.GateReworkTransitionCommand;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.result.GateActionResult;
import ru.hgd.sdlc.application.execution.support.GateDecisionExecution;
import ru.hgd.sdlc.application.execution.support.GateFinalizationIntent;
import ru.hgd.sdlc.application.execution.support.GateReviewRequestReceiptService;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RunScheduleStatus;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.domain.catalog.workflow.TransitionName;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AuditEvent;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Completes a verified Gate decision and its receipt in the caller's transaction. */
@Service
@RequiredArgsConstructor
public class GateDecisionTxService {
    private final ExecutionRunRepository runRepository;
    private final ExecutionRunScheduleRepository runScheduleRepository;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final ExecutionGateInstanceRepository gateInstanceRepository;
    private final ClockPort clockPort;
    private final JsonPayloads jsonPayloads;
    private final RunNodeTransitionTxService nodeTransitions;
    private final GateInputTxService gateInputTransactions;
    private final GateReviewRequestReceiptService finalizationReceipts;

    /** The caller verifies the exact accepted command under the owner, Run, Gate and attempt guards. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void completeAcceptedGateApproval(RunEntity run, GateInstanceEntity gate, NodeExecutionEntity execution,
            GateApprovalTransitionCommand command, GateDecisionExecution actor, String payload) {
        gate.setPayloadJson(payload);
        finishGateApproval(run, gate, execution, command, actor);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public GateActionResult finishGateApproval(RunEntity run, GateInstanceEntity gate, NodeExecutionEntity execution,
            GateApprovalTransitionCommand command, GateDecisionExecution actor) {
        try {
            Instant now = clockPort.now();
            gate.setStatus(GateStatus.APPROVED);
            gate.setClosedAt(now);
            gate.setPayloadJson(mergeDecisionPayload(gate, actor, jsonPayloads.mapOf(
                    "comment", command.comment(),
                    "reviewed_artifact_version_ids",
                    command.reviewedArtifactVersionIds() == null ? List.of() : command.reviewedArtifactVersionIds()
            )));
            gateInstanceRepository.save(gate);

            execution.setStatus(NodeExecutionStatus.SUCCEEDED);
            execution.setFinishedAt(now);
            execution.setStepSummaryJson(command.stepSummaryJson());
            nodeExecutionRepository.save(execution);

            nodeTransitions.appendAuditInternal(command.runId(), command.nodeExecutionId(), command.gateId(),
                    "gate_approve_commit_created", ActorType.SYSTEM, "runtime", command.approveCommitAuditPayload());
            nodeTransitions.appendAuditInternal(command.runId(), command.nodeExecutionId(), command.gateId(),
                    AuditEvent.GATE_APPROVED, actor.actorType(), actor.actorId(),
                    decisionAudit(actor, jsonPayloads.mapOf(
                            "comment", command.comment(),
                            "reviewed_artifact_version_ids",
                            command.reviewedArtifactVersionIds() == null ? List.of() : command.reviewedArtifactVersionIds()
                    )));
            nodeTransitions.appendAuditInternal(command.runId(), command.nodeExecutionId(), null,
                    "node_execution_succeeded", ActorType.SYSTEM, "runtime",
                    Map.of("node_id", execution.getNodeId(), "node_kind", execution.getNodeKind()));

            gateInputTransactions.queueForExecutor(run, now);
            run.setCurrentNodeId(command.transitionTargetNodeId());
            run.setErrorCode(null);
            run.setErrorMessage(null);
            runRepository.save(run);
            RunScheduleStatus.updateLastRunStatus(runScheduleRepository, run, clockPort);
            nodeTransitions.appendAuditInternal(command.runId(), null, command.gateId(),
                    "transition_applied", ActorType.SYSTEM, "runtime",
                    jsonPayloads.mapOf(
                            "transition", TransitionName.ON_APPROVE,
                            "target_node_id", command.transitionTargetNodeId()
                    ));
            runRepository.flush();
            var result = new GateActionResult(gate, run);
            finalizationReceipts.completeFinalization(actor.receipt(), result);
            return result;
        } catch (OptimisticLockingFailureException | OptimisticLockException ex) {
            throw new ConflictException("Gate approval conflicted with another update");
        }
    }

    /** The caller verifies the exact accepted command under the owner, Run, Gate and attempt guards. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void completeAcceptedGateRework(RunEntity run, GateInstanceEntity gate, NodeExecutionEntity execution,
            GateReworkTransitionCommand command, GateDecisionExecution actor, String payload) {
        gate.setPayloadJson(payload);
        finishGateRework(run, gate, execution, command, actor);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public RunEntity finishGateRework(RunEntity run, GateInstanceEntity gate, NodeExecutionEntity gateExecution,
            GateReworkTransitionCommand command, GateDecisionExecution actor) {
        List<UUID> invalidatedExecutionIds = command.invalidatedExecutionIds() == null
                ? List.of()
                : command.invalidatedExecutionIds();
        List<String> invalidatedNodeIds = command.invalidatedNodeIds() == null
                ? List.of()
                : command.invalidatedNodeIds();

        try {
            Instant now = clockPort.now();
            gate.setStatus(GateStatus.REWORK_REQUESTED);
            gate.setClosedAt(now);
            gate.setPayloadJson(mergeDecisionPayload(gate, actor, jsonPayloads.mapOf(
                    "mode", command.reworkMode(),
                    "comment", command.comment(),
                    "instruction", command.reworkInstruction(),
                    "session_policy_requested", command.sessionPolicyRequested(),
                    "session_policy_effective", command.sessionPolicyEffective(),
                    "reviewed_artifact_version_ids",
                    command.reviewedArtifactVersionIds() == null ? List.of() : command.reviewedArtifactVersionIds()
            )));
            gateInstanceRepository.save(gate);
            Map<String, Object> revisitPayload = jsonPayloads.mapOf(
                    "source_node_id", command.sourceNodeId(),
                    "source_route", command.sourceRoute(),
                    "target_node_id", command.targetNodeId(),
                    "target_node_kind", command.targetNodeKind(),
                    "keep_changes", command.keepChanges(),
                    "session_policy", command.sessionPolicyEffective(),
                    "rework_instruction", command.reworkInstruction(),
                    "comment", command.comment(),
                    "pre_attempt_sha", command.preAttemptSha(),
                    "checkpoint_ref", command.checkpointRef(),
                    "invalidated_execution_ids", invalidatedExecutionIds,
                    "invalidated_node_ids", invalidatedNodeIds);
            if (run.usesPerAttemptCheckpoints()) {
                revisitPayload.put("target_execution_id", command.selection().targetExecutionId());
                revisitPayload.put("excluded_execution_ids", command.selection().excludedExecutionIds());
            }
            nodeTransitions.appendAuditInternal(
                    command.runId(),
                    command.gateNodeExecutionId(),
                    command.gateId(),
                    AuditEvent.GATE_REWORK_REQUESTED,
                    actor.actorType(),
                    actor.actorId(),
                    decisionAudit(actor, jsonPayloads.mapOf(
                            "mode", command.reworkMode(),
                            "comment", command.comment(),
                            "instruction", command.reworkInstruction(),
                            "session_policy_requested", command.sessionPolicyRequested(),
                            "session_policy_effective", command.sessionPolicyEffective(),
                            "reviewed_artifact_version_ids",
                            command.reviewedArtifactVersionIds() == null ? List.of() : command.reviewedArtifactVersionIds()
                    ))
            );

            gateExecution.setStatus(NodeExecutionStatus.SUCCEEDED);
            gateExecution.setFinishedAt(now);
            gateExecution.setStepSummaryJson(command.stepSummaryJson());
            nodeExecutionRepository.save(gateExecution);
            nodeTransitions.appendAuditInternal(
                    command.runId(),
                    command.gateNodeExecutionId(),
                    null,
                    "node_execution_succeeded",
                    ActorType.SYSTEM,
                    "runtime",
                    Map.of("node_id", command.sourceNodeId(), "node_kind", gateExecution.getNodeKind())
            );

            if (run.usesPerAttemptCheckpoints()) {
                nodeTransitions.validateAndExcludeReworkSelection(command.runId(), command.targetNodeId(),
                        command.gateNodeExecutionId(), command.selection(), command.preAttemptSha(),
                        command.checkpointRef());
            } else {
                for (UUID invalidatedExecutionId : invalidatedExecutionIds) {
                    NodeExecutionEntity invalidatedExecution = getNodeExecution(command.runId(), invalidatedExecutionId);
                    invalidatedExecution.setPreAttemptSha(null);
                    invalidatedExecution.setCheckpointRef(null);
                    invalidatedExecution.setPreAttemptCreatedAt(null);
                    nodeExecutionRepository.save(invalidatedExecution);
                }
            }

            run.setCurrentNodeId(command.targetNodeId());
            gateInputTransactions.queueForExecutor(run, now);
            runRepository.save(run);
            RunScheduleStatus.updateLastRunStatus(runScheduleRepository, run, clockPort);

            if (!command.keepChanges() && command.preAttemptSha() != null) {
                if (run.usesPerAttemptCheckpoints()) {
                    nodeTransitions.appendPerAttemptRestoreAudit(command.runId(), command.gateId(),
                            command.targetNodeId(), command.selection());
                } else if (actor.receipt() != null) {
                    var raw = jsonPayloads.parseMap(gate.getPayloadJson()).get(GateFinalizationIntent.PAYLOAD_KEY);
                    var intent = jsonPayloads.parse(jsonPayloads.toJson(raw), GateFinalizationIntent.class);
                    nodeTransitions.appendAuditInternal(command.runId(), intent.checkpoint().executionId(), command.gateId(),
                            "revisit_workspace_restored", ActorType.SYSTEM, "runtime", jsonPayloads.mapOf(
                                    "target_node_id", command.targetNodeId(), "repositories", intent.checkpoint().repositories().stream()
                                            .map(repository -> jsonPayloads.mapOf("alias", repository.alias(), "pre_attempt_sha", repository.commitSha(),
                                                    "checkpoint_ref", repository.checkpointRef(), "project_root", repository.projectRoot())).toList()));
                }
                nodeTransitions.appendAuditInternal(
                        command.runId(),
                        command.gateNodeExecutionId(),
                        command.gateId(),
                        "workspace_rollback_applied",
                        ActorType.SYSTEM,
                        "runtime",
                        jsonPayloads.mapOf(
                                "target_node_id", command.targetNodeId(),
                                "target_node_kind", command.targetNodeKind(),
                                "pre_attempt_sha", command.preAttemptSha(),
                                "checkpoint_ref", command.checkpointRef(),
                                "invalidated_execution_ids", invalidatedExecutionIds,
                                "invalidated_node_ids", invalidatedNodeIds
                        )
                );
            }

            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("transition", command.sourceRoute());
            payload.put("source_node_id", command.sourceNodeId());
            payload.put("source_route", command.sourceRoute());
            payload.put("target_node_id", command.targetNodeId());
            payload.put("keep_changes", command.keepChanges());
            payload.put("session_policy", command.sessionPolicyEffective());
            payload.put("rework_instruction", command.reworkInstruction());
            payload.put("comment", command.comment());
            payload.put("pre_attempt_sha", command.preAttemptSha());
            payload.put("checkpoint_ref", command.checkpointRef());
            payload.put("invalidated_execution_ids", invalidatedExecutionIds);
            payload.put("invalidated_node_ids", invalidatedNodeIds);
            if (run.usesPerAttemptCheckpoints()) {
                payload.put("target_execution_id", command.selection().targetExecutionId());
                payload.put("excluded_execution_ids", command.selection().excludedExecutionIds());
            }
            nodeTransitions.appendAuditInternal(
                    command.runId(),
                    command.gateNodeExecutionId(),
                    command.gateId(),
                    "transition_applied",
                    ActorType.SYSTEM,
                    "runtime",
                    payload
            );
            nodeTransitions.appendAuditInternal(
                    command.runId(),
                    command.gateNodeExecutionId(),
                    command.gateId(),
                    "revisit_requested",
                    ActorType.SYSTEM,
                    "runtime",
                    revisitPayload
            );
            runRepository.flush();
            finalizationReceipts.completeFinalization(actor.receipt(), new GateActionResult(gate, run));
            return run;
        } catch (OptimisticLockingFailureException | OptimisticLockException ex) {
            throw new ConflictException("Gate rework conflicted with another update");
        }
    }

    private NodeExecutionEntity getNodeExecution(UUID runId, UUID executionId) {
        return nodeExecutionRepository.findByIdAndRunId(executionId, runId)
                .orElseThrow(() -> new NotFoundException("Node execution not found: " + executionId));
    }

    private Map<String, Object> decisionAudit(GateDecisionExecution actor, Map<String, Object> details) {
        actor.appendAudit(details);
        return details;
    }

    private String mergeDecisionPayload(GateInstanceEntity gate, GateDecisionExecution actor, Map<String, Object> details) {
        Map<String, Object> payload = new LinkedHashMap<>(jsonPayloads.parseMap(gate.getPayloadJson()));
        payload.putAll(decisionAudit(actor, details));
        return jsonPayloads.toJson(payload);
    }
}
