package ru.hgd.sdlc.application.externalgate.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.domain.catalog.workflow.TransitionName;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateExchangeJournal.AppendExchangeRequest;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort.ExternalGateHttpResponse;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort.ProviderConfig;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateExchangeRepository;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateExecutionRepository;
import ru.hgd.sdlc.application.externalgate.port.out.OwnedExternalGateCallbackRepository;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExchangeEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionStatus;
import ru.hgd.sdlc.domain.externalgate.ExternalAdapterConfigEntity;
import ru.hgd.sdlc.domain.externalgate.RunExternalGateBindingEntity;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Транзакционное ядро исполнения внешнего гейта: парковка рана и CAS-переходы
 * статусов execution. Переходы — в REQUIRES_NEW.
 */
@Service
public class ExternalGateTxService {

    private final ExternalGateExecutionRepository executionRepository;
    private final ExternalGateExchangeRepository exchangeRepository;
    private final ExternalGateExchangeJournal exchangeJournal;
    private final ExecutionRunRepository runRepository;
    private final ExternalGateDispatchRetry dispatchRetry;
    private final AuditTxService auditTxService;
    private final ru.hgd.sdlc.application.webhook.service.AfterCommitHookDispatcher hookDispatcher;
    private final ObjectMapper objectMapper;
    private final ExternalGateOpenTxService opening;
    private OwnedExternalGateCallbackRepository ownedCallbacks;

    @Autowired(required = false)
    void configureOwnedCallbacks(OwnedExternalGateCallbackRepository ownedCallbacks) {
        this.ownedCallbacks = ownedCallbacks;
    }

    public ExternalGateTxService(
            ExternalGateExecutionRepository executionRepository,
            ExternalGateExchangeRepository exchangeRepository,
            ExecutionRunRepository runRepository,
            ExternalGateDispatchRetry dispatchRetry,
            AuditTxService auditTxService,
            ru.hgd.sdlc.application.webhook.service.AfterCommitHookDispatcher hookDispatcher,
            ObjectMapper objectMapper,
            ExternalGateOpenTxService opening,
            ExternalGateExchangeJournal exchangeJournal
    ) {
        this.executionRepository = executionRepository;
        this.exchangeRepository = exchangeRepository;
        this.exchangeJournal = exchangeJournal;
        this.runRepository = runRepository;
        this.dispatchRetry = dispatchRetry;
        this.auditTxService = auditTxService;
        this.hookDispatcher = hookDispatcher;
        this.objectMapper = objectMapper;
        this.opening = opening;
    }

    public record GateOpened(ExternalGateExecutionEntity execution) {
    }

    public GateOpened openExternalGate(RunEntity run, NodeExecutionEntity nodeExecution,
            RunExternalGateBindingEntity binding, ExternalAdapterConfigEntity adapter) {
        return new GateOpened(opening.openLegacyExternalGate(run, nodeExecution, binding, adapter));
    }

    public boolean openOwnedExternalGate(RunWork work, ExternalGateRunPreparation.PreparedGate prepared) {
        return opening.openOwnedExternalGate(work, prepared);
    }

    public ExternalGateExchangeEntity appendExchange(AppendExchangeRequest request) {
        return exchangeJournal.appendExchange(request);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public ExternalGateExecutionEntity triggerAccepted(
            UUID executionId,
            String queueUrl,
            Instant nextPollAt
    ) {
        ExternalGateExecutionEntity execution = requireExecution(executionId);
        if (execution.getStatus() != ExternalGateExecutionStatus.DISPATCHING
                && execution.getStatus() != ExternalGateExecutionStatus.DISPATCH_PENDING) {
            // cancelRun закрыл гейт, пока шёл HTTP-вызов триггера: не воскрешаем
            // (sweepRunsCancelled подстрахует, но и сам статус не переписываем)
            return execution;
        }
        execution.setStatus(ExternalGateExecutionStatus.WAITING);
        execution.setExternalPhase("QUEUE");
        execution.setExternalLocator(queueUrl);
        execution.setNextPollAt(nextPollAt);
        return executionRepository.save(execution);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean beginDispatch(UUID executionId) {
        var execution = ownedCallbacks == null ? requireExecution(executionId) : lockCompetingResolution(executionId);
        if (execution == null || hasAcceptedCallback(executionId)
                || execution.getStatus() != ExternalGateExecutionStatus.DISPATCH_PENDING) {
            return false;
        }
        execution.setStatus(ExternalGateExecutionStatus.DISPATCHING);
        executionRepository.save(execution);
        return true;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public ExternalGateExecutionEntity scheduleDispatchRetry(UUID executionId, Instant nextDispatchAt) {
        ExternalGateExecutionEntity execution = requireExecution(executionId);
        if (execution.getStatus() != ExternalGateExecutionStatus.DISPATCHING) {
            return execution;
        }
        execution.setStatus(ExternalGateExecutionStatus.DISPATCH_PENDING);
        execution.setDispatchAttempts(execution.getDispatchAttempts() + 1);
        execution.setNextDispatchAt(nextDispatchAt);
        return executionRepository.save(execution);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public ExternalGateExecutionEntity markDeliveryUnknown(UUID executionId, String reason) {
        ExternalGateExecutionEntity execution = requireExecution(executionId);
        if (execution.getStatus() != ExternalGateExecutionStatus.DISPATCHING
                && execution.getStatus() != ExternalGateExecutionStatus.DISPATCH_PENDING) {
            return execution;
        }
        execution.setStatus(ExternalGateExecutionStatus.DELIVERY_UNKNOWN);
        execution.setErrorCode("DELIVERY_UNKNOWN");
        execution.setNextDispatchAt(null);
        ExternalGateExecutionEntity saved = executionRepository.save(execution);
        String detail = reason == null || reason.isBlank() ? "trigger delivery could not be confirmed" : reason;
        auditTxService.appendAudit(execution.getRunId(), execution.getNodeExecutionId(), null,
                "external_gate_delivery_unknown", ActorType.SYSTEM, "runtime",
                Map.of("external_gate_id", executionId.toString(), "reason", detail));
        return saved;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recoverDispatchAfterRestart(UUID executionId) {
        ExternalGateExecutionEntity execution = requireExecution(executionId);
        if (execution.getStatus() == ExternalGateExecutionStatus.DISPATCHING) {
            markDeliveryUnknown(executionId, "backend restarted during trigger request");
        }
    }


    /** CAS → RESOLVING: ровно один поток владеет завершением. DISPATCH_PENDING
     * заявляется тоже — техническая ошибка может случиться ещё на триггере. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Optional<ExternalGateExecutionEntity> claimForResolving(UUID executionId) {
        return claimForResolving(lockCompetingResolution(executionId));
    }

    private Optional<ExternalGateExecutionEntity> claimForResolving(ExternalGateExecutionEntity execution) {
        if (execution == null || hasAcceptedCallback(execution.getId())) {
            return Optional.empty();
        }
        if (execution.getStatus() != ExternalGateExecutionStatus.WAITING
                && execution.getStatus() != ExternalGateExecutionStatus.DELIVERY_UNKNOWN
                && execution.getStatus() != ExternalGateExecutionStatus.DISPATCHING
                && execution.getStatus() != ExternalGateExecutionStatus.DISPATCH_PENDING) {
            return Optional.empty();
        }
        execution.setStatus(ExternalGateExecutionStatus.RESOLVING);
        return Optional.of(executionRepository.save(execution));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Optional<ExternalGateExecutionEntity> claimForTerminal(UUID executionId, UUID terminalExchangeId) {
        var execution = lockCompetingResolution(executionId);
        if (execution == null) return Optional.empty();
        var now = ownedCallbacks == null ? Instant.now() : ownedCallbacks.databaseNow();
        if (execution.getDeadlineAt() != null && !now.isBefore(execution.getDeadlineAt())) return Optional.empty();
        var claimed = claimForResolving(execution);
        claimed.ifPresent(value -> value.setTerminalExchangeId(terminalExchangeId));
        return claimed;
    }

    private ExternalGateExecutionEntity lockCompetingResolution(UUID executionId) {
        if (ownedCallbacks == null) return executionRepository.findByIdForUpdate(executionId).orElse(null);
        return ExternalGateDispatchRetry.lockWithRunForUpdate(runRepository, executionRepository, ownedCallbacks, executionId);
    }

    private boolean hasAcceptedCallback(UUID executionId) {
        return ownedCallbacks != null && ownedCallbacks.findResult(executionId).isPresent();
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public ExternalGateExecutionEntity completeResolved(
            UUID executionId,
            String route,
            String stepSummaryJson,
            UUID terminalExchangeId
    ) {
        ExternalGateExecutionEntity execution = executionRepository.findByIdForUpdate(executionId).orElseThrow();
        execution.setStatus(ExternalGateExecutionStatus.RESOLVED);
        execution.setRoute(route);
        execution.setStepSummaryJson(stepSummaryJson);
        execution.setTerminalExchangeId(terminalExchangeId);
        execution.setFinishedAt(Instant.now());
        execution.setNextPollAt(null);
        ExternalGateExecutionEntity saved = executionRepository.save(execution);
        exchangeJournal.pruneRetention(saved);
        hookDispatcher.dispatch(execution.getRunId(),
                ru.hgd.sdlc.domain.webhook.WebhookEvent.EXTERNAL_GATE_RESOLVED);
        return saved;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public ExternalGateExecutionEntity markTimedOut(UUID executionId, String stepSummaryJson) {
        ExternalGateExecutionEntity execution = requireExecution(executionId);
        execution.setStatus(ExternalGateExecutionStatus.TIMED_OUT);
        execution.setRoute("on_timeout");
        execution.setStepSummaryJson(stepSummaryJson);
        execution.setFinishedAt(Instant.now());
        execution.setNextPollAt(null);
        return executionRepository.save(execution);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public ExternalGateExecutionEntity markFailed(UUID executionId, String errorCode) {
        ExternalGateExecutionEntity execution = requireExecution(executionId);
        execution.setStatus(ExternalGateExecutionStatus.FAILED);
        execution.setErrorCode(errorCode);
        execution.setFinishedAt(Instant.now());
        execution.setNextPollAt(null);
        return executionRepository.save(execution);
    }

    public ExternalGateExecutionEntity retryDispatch(UUID executionId, String actorId) {
        return dispatchRetry.retryDispatch(executionId, actorId);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public ExternalGateExecutionEntity markCancelled(UUID executionId) {
        ExternalGateExecutionEntity execution = requireExecution(executionId);
        if (execution.getStatus() == ExternalGateExecutionStatus.RESOLVED
                || execution.getStatus() == ExternalGateExecutionStatus.TIMED_OUT
                || execution.getStatus() == ExternalGateExecutionStatus.CANCELLED) {
            return execution;
        }
        execution.setStatus(ExternalGateExecutionStatus.CANCELLED);
        execution.setFinishedAt(Instant.now());
        execution.setNextPollAt(null);
        return executionRepository.save(execution);
    }

    /**
     * Возврат осиротевшего RESOLVING-claim: процесс умер между claim и завершением
     * (рестарт во время evidence-сбора). Свипер берёт только строки старше грейса,
     * живые резолюции не затрагиваются. Возврат в WAITING возобновляет поллинг;
     * если claim был взят с ещё не триггернутого DISPATCH_PENDING (technicalFailure),
     * гейт деградирует до on_timeout по deadline — это ограничено и не зависает вечно.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recoverStuckResolving(UUID executionId, String reason) {
        ExternalGateExecutionEntity execution = executionRepository.findById(executionId).orElse(null);
        if (execution == null || execution.getStatus() != ExternalGateExecutionStatus.RESOLVING) {
            return;
        }
        execution.setStatus(ExternalGateExecutionStatus.WAITING);
        execution.setNextPollAt(Instant.now());
        execution.setNextDispatchAt(Instant.now());
        executionRepository.save(execution);
        auditTxService.appendAudit(execution.getRunId(), execution.getNodeExecutionId(), null,
                "external_gate_claim_recovered", ActorType.SYSTEM, "runtime",
                Map.of("external_gate_id", executionId.toString(), "reason", reason));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public ExternalGateExecutionEntity recordPollPending(
            UUID executionId,
            String phase,
            String locator,
            Instant nextPollAt
    ) {
        ExternalGateExecutionEntity execution = requireExecution(executionId);
        if (execution.getStatus() != ExternalGateExecutionStatus.WAITING) {
            return execution;
        }
        execution.setExternalPhase(phase);
        if (locator != null && !locator.isBlank()) {
            execution.setExternalLocator(locator);
        }
        execution.setPollCount(execution.getPollCount() + 1);
        execution.setNextPollAt(nextPollAt);
        return executionRepository.save(execution);
    }

    public ExternalGateExecutionEntity requireExecution(UUID executionId) {
        return executionRepository.findById(executionId)
                .orElseThrow(() -> new IllegalStateException("External gate execution not found: " + executionId));
    }

    public String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            return "{}";
        }
    }
}
