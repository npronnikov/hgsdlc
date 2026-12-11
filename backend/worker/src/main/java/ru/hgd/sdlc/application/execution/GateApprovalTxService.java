package ru.hgd.sdlc.application.execution;

import jakarta.persistence.OptimisticLockException;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.command.GateApprovalTransitionCommand;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.result.GateActionResult;
import ru.hgd.sdlc.application.execution.support.GateDecisionExecution;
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

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Completes a verified approval and its receipt in the caller's transaction. */
@Service
@RequiredArgsConstructor
public class GateApprovalTxService {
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
