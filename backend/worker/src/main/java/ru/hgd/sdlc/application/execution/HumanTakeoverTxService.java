package ru.hgd.sdlc.application.execution;

import jakarta.persistence.OptimisticLockException;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.result.GateActionResult;
import ru.hgd.sdlc.application.execution.support.HumanApprovalContract;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RunScheduleStatus;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.webhook.service.AfterCommitHookDispatcher;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.catalog.workflow.TransitionName;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AuditEvent;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;
import ru.hgd.sdlc.domain.webhook.WebhookEvent;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class HumanTakeoverTxService {
    private final ExecutionRunRepository runRepository;
    private final ExecutionRunScheduleRepository runScheduleRepository;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final ExecutionGateInstanceRepository gateInstanceRepository;
    private final RunWorkerQueueRepository workerQueue;
    private final JsonPayloads jsonPayloads;
    private final ClockPort clockPort;
    private final AfterCommitHookDispatcher hookDispatcher;
    private final HumanApprovalContract approvalContract;
    private final RunNodeTransitionTxService nodeTransitions;
    private final GateInputTxService gateInputTransactions;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public GateActionResult startHumanTakeover(HumanTakeoverStartCommand command) {
        return startHumanTakeover(null, command);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public GateActionResult startHumanTakeover(RunWork work, HumanTakeoverStartCommand command) {
        requireTakeoverFence(work, command.runId(), RunStatus.WAITING_GATE);
        RunEntity run = getRun(command.runId());
        GateInstanceEntity gate = getGate(command.gateId());
        NodeExecutionEntity execution = nodeExecutionRepository.findById(command.nodeExecutionId())
                .orElseThrow(() -> new NotFoundException("Node execution not found: " + command.nodeExecutionId()));
        if (run.getStatus() != RunStatus.WAITING_GATE) {
            throw new ConflictException("Human takeover is allowed only for waiting-gate runs");
        }
        if (run.getResourceVersion() != command.expectedRunVersion()) {
            throw new ConflictException("Run changed during human takeover start");
        }
        if (!Objects.equals(gate.getRunId(), command.runId())) {
            throw new ConflictException("Gate does not belong to run");
        }
        if (gate.getGateKind() != GateKind.HUMAN_APPROVAL) {
            throw new ConflictException("Gate is not human approval");
        }
        if (gate.getResourceVersion() != command.expectedGateVersion()) {
            throw new ConflictException("expected_gate_version mismatch");
        }
        if (!HumanApprovalContract.isAssigneePhase(gate.getStatus())) {
            throw new ConflictException("Gate is not awaiting decision");
        }
        if (!Objects.equals(gate.getNodeExecutionId(), command.nodeExecutionId())) {
            throw new ConflictException("Gate does not belong to node execution");
        }
        if (!Objects.equals(execution.getRunId(), command.runId())) {
            throw new ConflictException("Node execution does not belong to run");
        }
        if (!Objects.equals(gate.getNodeId(), execution.getNodeId())) {
            throw new ConflictException("Gate and node execution node mismatch");
        }
        if (!Objects.equals(run.getCurrentNodeId(), gate.getNodeId())) {
            throw new ConflictException("Run is not waiting at the gate node");
        }
        if (!NodeKind.HUMAN_APPROVAL.equals(execution.getNodeKind())) {
            throw new ConflictException("Node execution is not human approval");
        }
        if (execution.getStatus() != NodeExecutionStatus.WAITING_GATE) {
            throw new ConflictException("Node execution is not waiting at gate");
        }
        if (execution.getResourceVersion() != command.expectedNodeExecutionVersion()) {
            throw new ConflictException("Node execution changed during human takeover start");
        }

        try {
            Map<String, Object> takeoverPayload = new java.util.LinkedHashMap<>(jsonPayloads.parseMap(gate.getPayloadJson()));
            // Replace session metadata, including fields omitted by the sanitized new session.
            // Keep the approval/review snapshot outside the takeover_ session namespace.
            takeoverPayload.keySet().removeIf(key -> key.startsWith("takeover_"));
            takeoverPayload.putAll(command.takeoverPayload());
            takeoverPayload.put("takeover", Map.of("origin_approval_phase", gate.getStatus().name()));
            String takeoverPayloadJson = jsonPayloads.toJson(takeoverPayload);
            if (!nodeExecutionRepository.incrementResourceVersion(
                    execution.getId(),
                    command.expectedNodeExecutionVersion()
            )) {
                throw new ConflictException("Node execution changed during human takeover start");
            }
            gate.setStatus(GateStatus.TAKEOVER_IN_PROGRESS);
            gate.setPayloadJson(takeoverPayloadJson);
            gateInstanceRepository.save(gate);

            run.setStatus(RunStatus.HUMAN_TAKEOVER);
            runRepository.save(run);
            syncScheduleLastRunStatus(run);
            nodeTransitions.appendAuditInternal(
                    command.runId(),
                    command.nodeExecutionId(),
                    command.gateId(),
                    AuditEvent.HUMAN_TAKEOVER_STARTED,
                    ActorType.HUMAN,
                    command.actorId(),
                    command.auditPayload()
            );
            runRepository.flush();
        } catch (OptimisticLockingFailureException | OptimisticLockException ex) {
            throw new ConflictException("Human takeover start conflicted with another update");
        }
        return new GateActionResult(gate, run);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity completeHumanTakeover(UUID runId, boolean resumeRun) {
        RunEntity run = getRun(runId);
        if (run.getStatus() != RunStatus.HUMAN_TAKEOVER) {
            throw new ConflictException("Human takeover completion is allowed only for takeover runs");
        }
        run.setStatus(resumeRun ? RunStatus.RUNNING : RunStatus.WAITING_GATE);
        run.setErrorCode(null);
        run.setErrorMessage(null);
        runRepository.save(run);
        syncScheduleLastRunStatus(run);
        return run;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public GateActionResult returnHumanTakeoverToGate(
            UUID runId,
            UUID gateId,
            UUID nodeExecutionId,
            long expectedGateVersion,
            Map<String, Object> completedPayload,
            String actorId,
            Map<String, Object> auditPayload
    ) {
        return returnHumanTakeoverToGate(null, runId, gateId, nodeExecutionId, expectedGateVersion, completedPayload,
                actorId, auditPayload);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public GateActionResult returnHumanTakeoverToGate(
            RunWork work,
            UUID runId,
            UUID gateId,
            UUID nodeExecutionId,
            long expectedGateVersion,
            Map<String, Object> completedPayload,
            String actorId,
            Map<String, Object> auditPayload
    ) {
        requireTakeoverFence(work, runId, RunStatus.HUMAN_TAKEOVER);
        RunEntity run = getRun(runId);
        GateInstanceEntity gate = getGate(gateId);
        NodeExecutionEntity execution = nodeExecutionRepository.findById(nodeExecutionId)
                .orElseThrow(() -> new NotFoundException("Node execution not found: " + nodeExecutionId));
        validateHumanTakeoverCompletionContext(runId, nodeExecutionId, expectedGateVersion, run, gate, execution);
        GateStatus origin = approvalContract.takeoverOrigin(gate.getPayloadJson());
        Map<String, Object> restoredPayload = new java.util.LinkedHashMap<>(jsonPayloads.parseMap(gate.getPayloadJson()));
        restoredPayload.putAll(completedPayload);
        restoredPayload.put("takeover", Map.of("origin_approval_phase", origin.name()));
        gate.setStatus(origin);
        gate.setPayloadJson(jsonPayloads.toJson(restoredPayload));
        gate.setClosedAt(null);
        gateInstanceRepository.save(gate);

        run.setStatus(RunStatus.WAITING_GATE);
        run.setErrorCode(null);
        run.setErrorMessage(null);
        runRepository.save(run);
        syncScheduleLastRunStatus(run);

        nodeTransitions.appendAuditInternal(
                runId,
                nodeExecutionId,
                gateId,
                AuditEvent.HUMAN_TAKEOVER_COMPLETED,
                ActorType.HUMAN,
                actorId,
                auditPayload
        );
        flushTakeoverCompletion();
        hookDispatcher.dispatch(runId, WebhookEvent.GATE_WAITING);
        return new GateActionResult(gate, run);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public GateActionResult approveHumanTakeover(HumanTakeoverApprovalCommand command) {
        return approveHumanTakeover(null, command);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public GateActionResult approveHumanTakeover(RunWork work, HumanTakeoverApprovalCommand command) {
        requireTakeoverFence(work, command.runId(), RunStatus.HUMAN_TAKEOVER);
        RunEntity run = getRun(command.runId());
        GateInstanceEntity gate = getGate(command.gateId());
        NodeExecutionEntity execution = nodeExecutionRepository.findById(command.nodeExecutionId())
                .orElseThrow(() -> new NotFoundException("Node execution not found: " + command.nodeExecutionId()));
        validateHumanTakeoverCompletionContext(
                command.runId(),
                command.nodeExecutionId(),
                command.expectedGateVersion(),
                run,
                gate,
                execution
        );
        if (TextUtil.trimToNull(command.transitionTargetNodeId()) == null) {
            throw new ConflictException("Approval transition target is missing");
        }

        Instant now = clockPort.now();
        gate.setStatus(GateStatus.APPROVED);
        Map<String, Object> completedPayload = new java.util.LinkedHashMap<>(jsonPayloads.parseMap(gate.getPayloadJson()));
        completedPayload.putAll(command.completedPayload());
        gate.setPayloadJson(jsonPayloads.toJson(completedPayload));
        gate.setClosedAt(now);
        gateInstanceRepository.save(gate);

        execution.setStatus(NodeExecutionStatus.SUCCEEDED);
        execution.setFinishedAt(now);
        execution.setStepSummaryJson(command.stepSummaryJson());
        nodeExecutionRepository.save(execution);

        nodeTransitions.appendAuditInternal(
                command.runId(),
                command.nodeExecutionId(),
                command.gateId(),
                "gate_approve_commit_created",
                ActorType.SYSTEM,
                "runtime",
                command.approveCommitAuditPayload()
        );
        nodeTransitions.appendAuditInternal(
                command.runId(),
                command.nodeExecutionId(),
                command.gateId(),
                AuditEvent.GATE_APPROVED,
                ActorType.HUMAN,
                command.actorId(),
                command.gateApprovalAuditPayload()
        );
        nodeTransitions.appendAuditInternal(
                command.runId(),
                command.nodeExecutionId(),
                null,
                "node_execution_succeeded",
                ActorType.SYSTEM,
                "runtime",
                jsonPayloads.mapOf("node_id", execution.getNodeId(), "node_kind", execution.getNodeKind())
        );

        gateInputTransactions.queueForExecutor(run, now);
        run.setCurrentNodeId(command.transitionTargetNodeId());
        run.setErrorCode(null);
        run.setErrorMessage(null);
        runRepository.save(run);
        syncScheduleLastRunStatus(run);

        nodeTransitions.appendAuditInternal(
                command.runId(),
                null,
                command.gateId(),
                "transition_applied",
                ActorType.SYSTEM,
                "runtime",
                jsonPayloads.mapOf(
                        "transition", TransitionName.ON_APPROVE,
                        "target_node_id", command.transitionTargetNodeId()
                )
        );
        nodeTransitions.appendAuditInternal(
                command.runId(),
                command.nodeExecutionId(),
                command.gateId(),
                AuditEvent.HUMAN_TAKEOVER_COMPLETED,
                ActorType.HUMAN,
                command.actorId(),
                command.completionAuditPayload()
        );
        flushTakeoverCompletion();
        return new GateActionResult(gate, run);
    }

    private void requireTakeoverFence(RunWork work, UUID runId, RunStatus status) {
        if (work != null && (!work.runId().equals(runId) || !workerQueue.lockForTransition(work, status))) {
            throw new ConflictException("Run changed during human takeover");
        }
    }

    private void flushTakeoverCompletion() {
        try {
            runRepository.flush();
        } catch (OptimisticLockingFailureException | OptimisticLockException ex) {
            throw new ConflictException("Human takeover completion conflicted with another update");
        }
    }

    private void validateHumanTakeoverCompletionContext(
            UUID runId,
            UUID nodeExecutionId,
            long expectedGateVersion,
            RunEntity run,
            GateInstanceEntity gate,
            NodeExecutionEntity execution
    ) {
        if (run.getStatus() != RunStatus.HUMAN_TAKEOVER) {
            throw new ConflictException("Human takeover completion is allowed only for takeover runs");
        }
        if (!Objects.equals(gate.getRunId(), runId)) {
            throw new ConflictException("Gate does not belong to run");
        }
        if (gate.getGateKind() != GateKind.HUMAN_APPROVAL) {
            throw new ConflictException("Gate is not human approval");
        }
        if (gate.getResourceVersion() != expectedGateVersion) {
            throw new ConflictException("expected_gate_version mismatch");
        }
        if (gate.getStatus() != GateStatus.TAKEOVER_IN_PROGRESS) {
            throw new ConflictException("Gate is not in takeover");
        }
        if (!Objects.equals(gate.getNodeExecutionId(), nodeExecutionId)) {
            throw new ConflictException("Gate does not belong to node execution");
        }
        if (!Objects.equals(execution.getRunId(), runId)) {
            throw new ConflictException("Node execution does not belong to run");
        }
        if (!Objects.equals(gate.getNodeId(), execution.getNodeId())) {
            throw new ConflictException("Gate and node execution node mismatch");
        }
        if (execution.getStatus() != NodeExecutionStatus.WAITING_GATE) {
            throw new ConflictException("Node execution is not waiting at gate");
        }
    }

    private void syncScheduleLastRunStatus(RunEntity run) {
        RunScheduleStatus.updateLastRunStatus(runScheduleRepository, run, clockPort);
    }

    private RunEntity getRun(UUID runId) {
        return runRepository.findById(runId)
                .orElseThrow(() -> new NotFoundException("Run not found: " + runId));
    }

    private GateInstanceEntity getGate(UUID gateId) {
        return gateInstanceRepository.findById(gateId)
                .orElseThrow(() -> new NotFoundException("Gate not found: " + gateId));
    }

    public record HumanTakeoverApprovalCommand(
            UUID runId,
            UUID gateId,
            UUID nodeExecutionId,
            long expectedGateVersion,
            Map<String, Object> completedPayload,
            String actorId,
            Map<String, Object> gateApprovalAuditPayload,
            Map<String, Object> approveCommitAuditPayload,
            Map<String, Object> completionAuditPayload,
            String stepSummaryJson,
            String transitionTargetNodeId
    ) {
    }

    public record HumanTakeoverStartCommand(
            UUID runId,
            UUID gateId,
            UUID nodeExecutionId,
            long expectedGateVersion,
            long expectedRunVersion,
            long expectedNodeExecutionVersion,
            Map<String, Object> takeoverPayload,
            String actorId,
            Map<String, Object> auditPayload
    ) {
    }
}
