package ru.hgd.sdlc.application.execution;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.result.GateActionResult;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RunScheduleStatus;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.webhook.service.AfterCommitHookDispatcher;
import ru.hgd.sdlc.domain.catalog.workflow.TransitionName;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AuditEvent;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.webhook.WebhookEvent;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** Records a Gate input result while the caller owns the Run, Gate and attempt locks. */
@Service
@RequiredArgsConstructor
public class GateInputTxService {
    private final ExecutionRunRepository runRepository;
    private final ExecutionRunScheduleRepository runScheduleRepository;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final ExecutionGateInstanceRepository gateInstanceRepository;
    private final ClockPort clockPort;
    private final JsonPayloads jsonPayloads;
    private final AuditTxService audit;
    private final AfterCommitHookDispatcher hooks;

    @Transactional(propagation = Propagation.MANDATORY)
    public void saveGateRunState(RunEntity run, GateInstanceEntity gate, String event,
            ActorType actorType, String actor, Map<String, Object> details) {
        runRepository.save(run);
        RunScheduleStatus.updateLastRunStatus(runScheduleRepository, run, clockPort);
        appendAudit(run.getId(), gate.getNodeExecutionId(), gate.getId(), event, actorType, actor, details);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public GateActionResult completeGateInput(RunEntity run, GateInstanceEntity gate, NodeExecutionEntity execution,
            String target, String actorId, String comment, String summary, String payload) {
        Instant now = clockPort.now();
        gate.setStatus(GateStatus.SUBMITTED);
        gate.setClosedAt(now);
        gate.setPayloadJson(payload);
        gateInstanceRepository.save(gate);
        execution.setStatus(NodeExecutionStatus.SUCCEEDED);
        execution.setFinishedAt(now);
        execution.setStepSummaryJson(summary);
        nodeExecutionRepository.save(execution);
        queueForExecutor(run, now);
        run.setCurrentNodeId(target);
        runRepository.save(run);
        RunScheduleStatus.updateLastRunStatus(runScheduleRepository, run, clockPort);
        appendAudit(run.getId(), execution.getId(), gate.getId(), AuditEvent.GATE_INPUT_SUBMITTED,
                ActorType.HUMAN, actorId, jsonPayloads.mapOf("comment", comment));
        appendAudit(run.getId(), execution.getId(), null, "node_execution_succeeded", ActorType.SYSTEM,
                "runtime", Map.of("node_id", execution.getNodeId(), "node_kind", execution.getNodeKind()));
        appendAudit(run.getId(), null, gate.getId(), "transition_applied", ActorType.SYSTEM, "runtime",
                jsonPayloads.mapOf("transition", TransitionName.ON_SUBMIT, "target_node_id", target));
        runRepository.flush();
        return new GateActionResult(gate, run);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void queueForExecutor(RunEntity run, Instant now) {
        run.setStatus(RunStatus.QUEUED);
        run.setQueuedReason("executor_capacity");
        run.setQueuedAt(now);
        appendAudit(run.getId(), null, null, AuditEvent.RUN_QUEUED,
                ActorType.SYSTEM, "runtime", jsonPayloads.mapOf("reason", run.getQueuedReason()));
    }

    private void appendAudit(UUID runId, UUID nodeExecutionId, UUID gateId, String event,
            ActorType actorType, String actor, Object details) {
        audit.appendAuditInCurrentTransaction(runId, nodeExecutionId, gateId, event, actorType, actor, details,
                clockPort.now());
        WebhookEvent.fromAuditEvent(event).ifPresent(hook -> hooks.dispatch(runId, hook));
    }
}
