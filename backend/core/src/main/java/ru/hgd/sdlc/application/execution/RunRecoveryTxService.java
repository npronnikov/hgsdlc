package ru.hgd.sdlc.application.execution;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.service.OwnedRunRecoveryState;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RunScheduleStatus;
import ru.hgd.sdlc.application.execution.support.RunStatusChangeLock;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateExecutionRepository;
import ru.hgd.sdlc.application.externalgate.port.out.OwnedExternalGateCallbackRepository;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.webhook.service.AfterCommitHookDispatcher;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.execution.AcpProcessStatus;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AuditEvent;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.execution.RunStopReason;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;
import ru.hgd.sdlc.domain.webhook.WebhookEvent;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/** Persists interrupted execution and Stop outcomes under the caller's Run or owner fence. */
@RequiredArgsConstructor
public class RunRecoveryTxService implements OwnedRunRecoveryState {
    private static final List<GateStatus> OPEN_GATE_STATUSES = List.of(
            GateStatus.AWAITING_INPUT,
            GateStatus.AWAITING_ASSIGNEE_DECISION,
            GateStatus.REVIEW_IN_PROGRESS,
            GateStatus.AWAITING_FINAL_ASSIGNEE_DECISION,
            GateStatus.TAKEOVER_IN_PROGRESS,
            GateStatus.FAILED_VALIDATION
    );

    private final ExecutionRunRepository runRepository;
    private final ExecutionRunScheduleRepository runScheduleRepository;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final ExecutionGateInstanceRepository gateInstanceRepository;
    private final RunRepositoryRepository runRepositoryRepository;
    private final RunWorkerQueueRepository workerQueue;
    private final ExternalGateExecutionRepository externalGateExecutions;
    private final ObjectProvider<OwnedExternalGateCallbackRepository> ownedCallbacks;
    private final AuditTxService audit;
    private final ClockPort clockPort;
    private final JsonPayloads jsonPayloads;
    private final AfterCommitHookDispatcher hookDispatcher;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity markRunCrashed(UUID runId, String reason) {
        RunEntity run = RunStatusChangeLock.lock(runRepository, runScheduleRepository, runId);
        if (run.getStatus() != RunStatus.RUNNING) {
            return run;
        }

        var attempt = nodeExecutionRepository.findByRunIdAndStatusInOrderByStartedAtDesc(
                runId, List.of(NodeExecutionStatus.CREATED, NodeExecutionStatus.RUNNING)).stream().findFirst();
        return recordInterruptedExecution(run, attempt, reason);
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean reconcileInterruptedOwnedExecution(RunWork work, RunStatus interruptedStatus) {
        return reconcileInterruptedOwnedExecution(work, interruptedStatus, "worker_restart_reconciliation");
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void reconcileShutdownOwnedExecution(RunWork work) {
        reconcileInterruptedOwnedExecution(work, RunStatus.RUNNING, "worker_shutdown");
    }

    private boolean reconcileInterruptedOwnedExecution(RunWork work, RunStatus interruptedStatus, String reason) {
        if (interruptedStatus != RunStatus.RUNNING && interruptedStatus != RunStatus.STOPPING) {
            throw new IllegalArgumentException("Expected a running or stopping Run");
        }
        if (!workerQueue.lockForTransition(work, interruptedStatus)) {
            return false;
        }

        var run = getRun(work.runId());
        if (interruptedStatus == RunStatus.STOPPING) {
            completeOwnedStop(run, work.workerId());
            return true;
        }

        var attempt = Optional.ofNullable(work.attemptId())
                .flatMap(id -> nodeExecutionRepository.findByIdAndRunId(id, work.runId()))
                .filter(row -> row.getStatus() == NodeExecutionStatus.RUNNING
                        || row.getStatus() == NodeExecutionStatus.CREATED);
        if (run.getAcpProcessPid() != null || run.getAcpProcessStatus() == AcpProcessStatus.ACTIVE
                || run.getAcpProcessStatus() == AcpProcessStatus.IDLE) {
            run.setAcpProcessPid(null);
            run.setAcpProcessStatus(AcpProcessStatus.SUSPENDED);
            run.setAcpProcessLastSeenAt(clockPort.now());
        }
        recordInterruptedExecution(run, attempt, reason);
        return true;
    }

    private RunEntity recordInterruptedExecution(RunEntity run, Optional<NodeExecutionEntity> attempt, String reason) {
        UUID runId = run.getId();
        Instant now = clockPort.now();
        run.setStatus(RunStatus.CRASHED);
        run.setErrorCode("RUNTIME_CRASHED");
        boolean workerShutdown = "worker_shutdown".equals(reason);
        run.setErrorMessage(workerShutdown
                ? "Run was interrupted by worker shutdown and requires manual recovery"
                : "Run crashed after backend restart reconciliation; manual recovery is required");
        run.setFinishedAt(now);
        runRepository.save(run);
        RunScheduleStatus.updateLastRunStatus(runScheduleRepository, run, clockPort);

        NodeExecutionEntity crashedExecution = attempt.map(execution -> {
            execution.setStatus(NodeExecutionStatus.CRASHED);
            execution.setErrorCode("RUNTIME_CRASHED");
            execution.setErrorMessage(workerShutdown ? "Execution was interrupted by worker shutdown"
                    : "Execution crashed after backend restart reconciliation");
            execution.setFinishedAt(now);
            return nodeExecutionRepository.save(execution);
        }).orElse(null);

        appendAuditInternal(
                runId,
                crashedExecution == null ? null : crashedExecution.getId(),
                null,
                AuditEvent.RUN_CRASHED,
                ActorType.SYSTEM,
                "runtime",
                jsonPayloads.mapOf(
                        "previous_run_status", RunStatus.RUNNING.name().toLowerCase(Locale.ROOT),
                        "current_node_id", run.getCurrentNodeId(),
                        "error_code", run.getErrorCode(),
                        "crashed_node_execution_id", crashedExecution == null ? null : crashedExecution.getId(),
                        "reason", TextUtil.trimToNull(reason) == null ? "backend_restart_reconciliation" : TextUtil.trimToNull(reason)
                )
        );
        return run;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void releaseRunRetryReservation(UUID runId) {
        runRepository.findById(runId).ifPresent(this::clearFailedRunRetryReservation);
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean releaseOwnedRetryReservation(RunWork work) {
        if (!workerQueue.lockForTransition(work, RunStatus.FAILED)) {
            return false;
        }
        clearFailedRunRetryReservation(getRun(work.runId()));
        return true;
    }

    private void clearFailedRunRetryReservation(RunEntity run) {
        if (run.getStatus() == RunStatus.FAILED && run.getExternalGateRetryReservedAt() != null) {
            run.setExternalGateRetryReservedAt(null);
            runRepository.save(run);
        }
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity cancelRun(UUID runId, String actorId) {
        RunEntity run = RunStatusChangeLock.lock(runRepository, runScheduleRepository, runId);
        if (run.getStatus().isStoppingOrCancelled()
                || run.getStatus() == RunStatus.COMPLETED || run.getStatus() == RunStatus.FAILED) {
            return run;
        }
        return completeCancellation(run, lockOpenGate(runId), ActorType.HUMAN, actorId);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void completeOwnedStop(RunEntity run, String workerId) {
        if (run.getStatus() != RunStatus.STOPPING) {
            throw new ConflictException("Run is no longer stopping");
        }
        if (run.getAcpProcessPid() != null || run.getAcpProcessStatus() != null) {
            run.setAcpProcessPid(null);
            run.setAcpProcessStatus(AcpProcessStatus.STOPPED);
            run.setAcpProcessLastSeenAt(clockPort.now());
        }
        cancelOwnedExternalGate(run);
        completeCancellation(run, lockOpenGate(run.getId()), ActorType.SYSTEM, workerId);
    }

    private Optional<GateInstanceEntity> lockOpenGate(UUID runId) {
        return gateInstanceRepository.findFirstByRunIdAndStatusInOrderByOpenedAtDesc(runId, OPEN_GATE_STATUSES)
                .flatMap(candidate -> gateInstanceRepository.findByIdForUpdate(candidate.getId()))
                .filter(candidate -> OPEN_GATE_STATUSES.contains(candidate.getStatus()));
    }

    private RunEntity completeCancellation(RunEntity run, Optional<GateInstanceEntity> gateToClose,
            ActorType actorType, String actorId) {
        UUID runId = run.getId();
        RunStatus fromStatus = run.getStatus();
        run.setStatus(RunStatus.CANCELLED);
        run.setQueuedGateId(null);
        run.setQueuedAt(null);
        run.setQueuedReason(null);
        Instant now = clockPort.now();
        run.setFinishedAt(now);
        boolean operatorStop = fromStatus == RunStatus.STOPPING
                && RunStopReason.WORKER_OPERATOR_SHUTDOWN.name().equals(run.getErrorCode());
        if (operatorStop && run.getPublishStatus() == RunPublishStatus.RUNNING) {
            run.setPublishStatus(RunPublishStatus.UNKNOWN);
            markUnconfirmedPublicationOutcomes(run);
        } else if (!operatorStop || run.getPublishStatus() == RunPublishStatus.PENDING) {
            run.setPublishStatus(RunPublishStatus.SKIPPED);
        }
        runRepository.save(run);
        RunScheduleStatus.updateLastRunStatus(runScheduleRepository, run, clockPort);
        gateToClose.ifPresent(gate -> {
            gate.setStatus(GateStatus.CANCELLED);
            gate.setClosedAt(now);
            gateInstanceRepository.save(gate);
        });

        List<NodeExecutionEntity> cancellableExecutions = nodeExecutionRepository.findByRunIdAndStatusInOrderByStartedAtDesc(
                runId,
                List.of(NodeExecutionStatus.CREATED, NodeExecutionStatus.RUNNING, NodeExecutionStatus.WAITING_GATE,
                        NodeExecutionStatus.WAITING_EXTERNAL_GATE)
        );
        for (NodeExecutionEntity execution : cancellableExecutions) {
            execution.setStatus(NodeExecutionStatus.CANCELLED);
            execution.setFinishedAt(now);
            nodeExecutionRepository.save(execution);
            appendAuditInternal(runId, execution.getId(), null, "node_execution_cancelled", actorType, actorId,
                    jsonPayloads.mapOf("node_id", execution.getNodeId(), "node_kind", execution.getNodeKind(),
                            "reason", operatorStop ? RunStopReason.WORKER_OPERATOR_SHUTDOWN.name()
                                    : "Run cancelled by user"));
        }

        var details = jsonPayloads.mapOf("from_status", fromStatus.name().toLowerCase(Locale.ROOT));
        if (operatorStop) {
            details.put("reason", RunStopReason.WORKER_OPERATOR_SHUTDOWN.name());
        }
        if (fromStatus == RunStatus.STOPPING) {
            // запуск останавливает нить, которой комментарий запроса не передавался: он взят из события запроса
            audit.lastPayloadText(runId, AuditEvent.RUN_STOP_REQUESTED, "comment")
                    .ifPresent(comment -> details.put("comment", comment));
        }
        appendAuditInternal(runId, null, null, AuditEvent.RUN_CANCELLED, actorType, actorId, details);
        return run;
    }

    private void markUnconfirmedPublicationOutcomes(RunEntity run) {
        for (var repository : runRepositoryRepository.findByRunIdOrderBySelectionOrderAscAliasAsc(run.getId())) {
            var push = repository.getPushStatus();
            var pr = repository.getPrStatus();
            boolean pushUnconfirmed = push == RunPublishStatus.RUNNING;
            boolean prUnconfirmed = pr == RunPublishStatus.RUNNING
                    || (run.getPublishMode() == RunPublishMode.PR && push == RunPublishStatus.SUCCEEDED
                        && pr == RunPublishStatus.PENDING);
            if (pushUnconfirmed || prUnconfirmed) {
                runRepositoryRepository.updatePublishState(run.getId(), repository.getAlias(), RunPublishStatus.UNKNOWN,
                        pushUnconfirmed ? RunPublishStatus.UNKNOWN : push,
                        prUnconfirmed ? RunPublishStatus.UNKNOWN : pr,
                        repository.getPublishCommitSha(), repository.getPrUrl(), repository.getPrNumber());
            }
        }
    }

    /** Joins the current owner's Stop transaction and leaves any accepted result pinned. */
    private void cancelOwnedExternalGate(RunEntity run) {
        if (run.getCurrentNodeId() == null) return;
        nodeExecutionRepository.findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(run.getId(), run.getCurrentNodeId())
                .filter(attempt -> NodeKind.EXTERNAL_GATE.equals(attempt.getNodeKind()))
                .flatMap(attempt -> externalGateExecutions.findByNodeExecutionId(attempt.getId()))
                .flatMap(gate -> externalGateExecutions.findByIdForUpdate(gate.getId()))
                .filter(gate -> run.getId().equals(gate.getRunId())
                        && run.getCurrentNodeId().equals(gate.getNodeId())
                        && run.getDebugContinuationEpoch() == gate.getDebugContinuationEpoch() && !isTerminal(gate))
                .ifPresent(gate -> {
                    gate.setStatus(ExternalGateExecutionStatus.CANCELLED);
                    var callbacks = ownedCallbacks.getIfAvailable();
                    gate.setFinishedAt(callbacks == null ? Instant.now() : callbacks.databaseNow());
                    gate.setNextPollAt(null);
                    gate.setNextDispatchAt(null);
                    externalGateExecutions.save(gate);
                });
    }

    private static boolean isTerminal(ExternalGateExecutionEntity execution) {
        return execution.getStatus() == ExternalGateExecutionStatus.RESOLVED
                || execution.getStatus() == ExternalGateExecutionStatus.TIMED_OUT
                || execution.getStatus() == ExternalGateExecutionStatus.FAILED
                || execution.getStatus() == ExternalGateExecutionStatus.CANCELLED;
    }

    private RunEntity getRun(UUID runId) {
        return runRepository.findById(runId)
                .orElseThrow(() -> new NotFoundException("Run not found: " + runId));
    }

    private void appendAuditInternal(UUID runId, UUID nodeExecutionId, UUID gateId, String eventType,
            ActorType actorType, String actorId, Object payload) {
        audit.appendAuditInCurrentTransaction(runId, nodeExecutionId, gateId, eventType, actorType, actorId,
                payload, clockPort.now());
        WebhookEvent.fromAuditEvent(eventType).ifPresent(event -> hookDispatcher.dispatch(runId, event));
    }
}
