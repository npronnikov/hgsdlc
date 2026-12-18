package ru.hgd.sdlc.application.externalgate.service;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateExecutionRepository;
import ru.hgd.sdlc.application.externalgate.port.out.OwnedExternalGateCallbackRepository;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionStatus;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Service
public class ExternalGateDispatchRetry {
    private final ExternalGateExecutionRepository executionRepository;
    private final ExecutionRunRepository runRepository;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final AuditTxService auditTxService;
    private final OwnedExternalGateCallbackRepository ownedCallbacks;

    public ExternalGateDispatchRetry(ExternalGateExecutionRepository executionRepository, ExecutionRunRepository runRepository,
            ExecutionNodeExecutionRepository nodeExecutionRepository, AuditTxService auditTxService,
            Optional<OwnedExternalGateCallbackRepository> ownedCallbacks) {
        this.executionRepository = executionRepository;
        this.runRepository = runRepository;
        this.nodeExecutionRepository = nodeExecutionRepository;
        this.auditTxService = auditTxService;
        this.ownedCallbacks = ownedCallbacks.orElse(null);
    }

    /**
     * Ручной повтор триггера после DELIVERY_UNKNOWN: оператор проверил внешнюю
     * систему и подтвердил, что job не запускался. Новый dispatch-тик с чистого
     * счётчика попыток; аудит фиксирует актора.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public ExternalGateExecutionEntity retryDispatch(UUID executionId, String actorId) {
        boolean managed = ownedCallbacks != null;
        var execution = managed ? lockWithRunForUpdate(runRepository, executionRepository, ownedCallbacks, executionId)
                : executionRepository.findById(executionId).orElseThrow(() ->
                        new IllegalStateException("External gate execution not found: " + executionId));
        if (execution == null || (managed && ownedCallbacks.findResult(executionId).isPresent())) {
            throw new ValidationException("External Gate cannot be dispatched after its callback");
        }
        if (execution.getStatus() != ExternalGateExecutionStatus.DELIVERY_UNKNOWN
                && execution.getStatus() != ExternalGateExecutionStatus.DISPATCH_PENDING) {
            throw new ValidationException(
                    "Retry dispatch is allowed only for DELIVERY_UNKNOWN gate, got " + execution.getStatus());
        }

        Instant now = Instant.now();
        if (managed) {
            requireCurrentRetryAttempt(execution);
            now = ownedCallbacks.databaseNow();
            if (!now.isBefore(execution.getDeadlineAt())) {
                throw new ValidationException("External Gate cannot be dispatched after its deadline");
            }
        }
        execution.setStatus(ExternalGateExecutionStatus.DISPATCH_PENDING);
        execution.setErrorCode(null);
        execution.setDispatchAttempts(0);
        execution.setNextDispatchAt(now);
        var saved = executionRepository.save(execution);
        var actor = actorId == null ? "runtime" : actorId;
        var payload = Map.of("external_gate_id", executionId.toString());
        if (managed) {
            auditTxService.appendAuditInCurrentTransaction(execution.getRunId(), execution.getNodeExecutionId(), null,
                    "external_gate_dispatch_retried", ActorType.HUMAN, actor, payload);
        } else {
            auditTxService.appendAudit(execution.getRunId(), execution.getNodeExecutionId(), null,
                    "external_gate_dispatch_retried", ActorType.HUMAN, actor, payload);
        }
        return saved;
    }

    private void requireCurrentRetryAttempt(ExternalGateExecutionEntity execution) {
        var run = runRepository.findById(execution.getRunId()).orElseThrow(); // Run is already locked.
        if (run.getStatus() != RunStatus.WAITING_EXTERNAL_GATE || run.getClearedAt() != null
                || !execution.getNodeId().equals(run.getCurrentNodeId())
                || run.getDebugContinuationEpoch() != execution.getDebugContinuationEpoch()
                || nodeExecutionRepository.findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(run.getId(), execution.getNodeId())
                        .filter(attempt -> execution.getNodeExecutionId().equals(attempt.getId()))
                        .filter(attempt -> attempt.getStatus() == NodeExecutionStatus.WAITING_EXTERNAL_GATE)
                        .filter(attempt -> !run.usesPerAttemptCheckpoints() || Boolean.TRUE.equals(attempt.getCurrentLine()))
                        .isEmpty()) {
            throw new ValidationException("External Gate dispatch can only be retried for the current waiting attempt");
        }
    }

    static ExternalGateExecutionEntity lockWithRunForUpdate(ExecutionRunRepository runRepository,
            ExternalGateExecutionRepository executionRepository, OwnedExternalGateCallbackRepository ownedCallbacks,
            UUID executionId) {
        var runId = ownedCallbacks.findRunId(executionId).orElse(null);
        if (runId == null || runRepository.findByIdForUpdate(runId).isEmpty()) return null;
        return executionRepository.findByIdForUpdate(executionId)
                .filter(execution -> runId.equals(execution.getRunId())).orElse(null);
    }
}
