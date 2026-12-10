package ru.hgd.sdlc.application.externalgate.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.catalog.workflow.TransitionName;
import ru.hgd.sdlc.application.externalgate.config.ExternalGateProperties;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort.ExternalGateHttpResponse;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort.ProviderConfig;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateExchangeRepository;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateExecutionRepository;
import ru.hgd.sdlc.application.externalgate.port.out.OwnedExternalGateCallbackRepository;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExchangeDirection;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExchangeEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionStatus;
import ru.hgd.sdlc.domain.externalgate.ExternalAdapterConfigEntity;
import ru.hgd.sdlc.domain.externalgate.RunExternalGateBindingEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Транзакционное ядро внешнего гейта: парковка рана, журнал exchange с
 * redaction/retention, CAS-переходы статусов execution. Переходы — в REQUIRES_NEW;
 * журнал присоединяется к короткой транзакции callback или открывает свою.
 */
@Service
public class ExternalGateTxService {

    private final ExternalGateExecutionRepository executionRepository;
    private final ExternalGateExchangeRepository exchangeRepository;
    private final ExecutionRunRepository runRepository;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final AuditTxService auditTxService;
    private final ru.hgd.sdlc.application.webhook.service.AfterCommitHookDispatcher hookDispatcher;
    private final ObjectMapper objectMapper;
    private final ExternalGateProperties properties;
    private OwnedExternalGateCallbackRepository ownedCallbacks;
    private RunWorkerQueueRepository workerQueue;
    private ExecutionRunScheduleRepository schedules;

    @Autowired
    void configureOwnerQueue(RunWorkerQueueRepository workerQueue, ExecutionRunScheduleRepository schedules) {
        this.workerQueue = workerQueue;
        this.schedules = schedules;
    }

    @Autowired(required = false)
    void configureOwnedCallbacks(OwnedExternalGateCallbackRepository ownedCallbacks) {
        this.ownedCallbacks = ownedCallbacks;
    }

    public ExternalGateTxService(
            ExternalGateExecutionRepository executionRepository,
            ExternalGateExchangeRepository exchangeRepository,
            ExecutionRunRepository runRepository,
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            AuditTxService auditTxService,
            ru.hgd.sdlc.application.webhook.service.AfterCommitHookDispatcher hookDispatcher,
            ObjectMapper objectMapper,
            ExternalGateProperties properties
    ) {
        this.executionRepository = executionRepository;
        this.exchangeRepository = exchangeRepository;
        this.runRepository = runRepository;
        this.nodeExecutionRepository = nodeExecutionRepository;
        this.auditTxService = auditTxService;
        this.hookDispatcher = hookDispatcher;
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    public record GateOpened(ExternalGateExecutionEntity execution) {
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public GateOpened openExternalGate(
            RunEntity run,
            NodeExecutionEntity nodeExecution,
            RunExternalGateBindingEntity binding,
            ExternalAdapterConfigEntity adapter
    ) {
        return openGate(run, nodeExecution, binding, adapter, Instant.now(), false);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean openOwnedExternalGate(RunWork work, ExternalGateRunPreparation.PreparedGate prepared) {
        if (work.attemptId() == null || !workerQueue.lockForTransition(work, RunStatus.RUNNING)) return false;
        var run = runRepository.findById(work.runId()).orElseThrow();
        var attempt = nodeExecutionRepository.findByIdAndRunId(work.attemptId(), work.runId()).orElseThrow();
        var binding = prepared.binding();
        if (!work.runId().equals(binding.getRunId()) || !work.nodeId().equals(binding.getNodeId())
                || !binding.getAdapterId().equals(prepared.adapter().getId())
                || !run.getProjectId().equals(prepared.adapter().getProjectId())
                || attempt.getStatus() != NodeExecutionStatus.RUNNING || !NodeKind.EXTERNAL_GATE.equals(attempt.getNodeKind())
                || (run.usesPerAttemptCheckpoints() && !Boolean.TRUE.equals(attempt.getCurrentLine()))) return false;
        var now = ownedCallbacks == null ? Instant.now() : ownedCallbacks.databaseNow();
        openGate(run, attempt, binding, prepared.adapter(), now, true);
        if (run.getScheduleId() != null) {
            schedules.updateLastRunStatusIfLastRunMatches(run.getScheduleId(), run.getId(), "waiting_external_gate", now);
        }
        return true;
    }

    private GateOpened openGate(RunEntity run, NodeExecutionEntity nodeExecution, RunExternalGateBindingEntity binding,
            ExternalAdapterConfigEntity adapter, Instant now, boolean owned) {
        var settings = ExternalGateSettingsSnapshot.from(binding, adapter);
        java.time.Duration timeout = java.time.Duration.ofSeconds(settings.timeoutSeconds());
        UUID executionId = UUID.randomUUID();
        String callbackUrl = null;
        if (settings.mode() == ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode.CALLBACK) {
            // Внешней job передаётся URL; отдельный Callback-токен пользователь хранит в её секретах.
            callbackUrl = genericCallbackUrl(properties.getPublicBaseUrl(), run.getId(), executionId);
        }
        ExternalGateExecutionEntity execution = executionRepository.save(ExternalGateExecutionEntity.builder()
                .id(executionId)
                .runId(run.getId())
                .nodeExecutionId(nodeExecution.getId())
                .debugContinuationEpoch(run.getDebugContinuationEpoch())
                .nodeId(nodeExecution.getNodeId())
                .bindingId(binding.getId())
                .adapterId(binding.getAdapterId())
                .providerType(extractProviderType(binding.getAdapterId()))
                .completionMode(settings.mode())
                .pollIntervalSeconds(settings.pollSeconds())
                .status(ExternalGateExecutionStatus.DISPATCH_PENDING)
                .deadlineAt(now.plus(timeout))
                .externalPhase("QUEUE")
                .startedAt(now)
                .callbackUrl(callbackUrl)
                .build());

        nodeExecution.setStatus(NodeExecutionStatus.WAITING_EXTERNAL_GATE);
        nodeExecutionRepository.save(nodeExecution);

        run.setStatus(RunStatus.WAITING_EXTERNAL_GATE);
        runRepository.save(run);

        var event = Map.of(
                        "external_gate_id", execution.getId().toString(),
                        "adapter_id", binding.getAdapterId(),
                        "provider_type", execution.getProviderType(),
                        "completion_mode", settings.mode().name(),
                        "deadline_at", execution.getDeadlineAt().toString());
        if (owned) {
            auditTxService.appendAuditInCurrentTransaction(run.getId(), nodeExecution.getId(), null,
                    "external_gate_opened", ActorType.SYSTEM, "runtime", event);
        } else {
            auditTxService.appendAudit(run.getId(), nodeExecution.getId(), null,
                    "external_gate_opened", ActorType.SYSTEM, "runtime", event);
        }
        hookDispatcher.dispatch(run.getId(),
                ru.hgd.sdlc.domain.webhook.WebhookEvent.EXTERNAL_GATE_WAITING);
        return new GateOpened(execution);
    }

    /** URL generic-колбека /api/external-gates/callback/{runId}/{gateId} — тот, что UI показывает на адаптере. */
    public static String genericCallbackUrl(String publicBaseUrl, UUID runId, UUID gateId) {
        String base = publicBaseUrl == null ? "" : publicBaseUrl.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base + "/api/external-gates/callback/" + runId + "/" + gateId;
    }


    // Standalone writers start a short transaction; callback + exchange share their owning transaction.
    @Transactional
    public ExternalGateExchangeEntity appendExchange(AppendExchangeRequest request) {
        ExternalGateExecutionEntity execution = executionRepository.findByIdForUpdate(request.executionId())
                .orElseThrow(() -> new IllegalArgumentException("External gate not found: " + request.executionId()));
        // Дедупликация входящих событий по ключу
        if (request.dedupeKey() != null) {
            Optional<ExternalGateExchangeEntity> existing = exchangeRepository.findDuplicate(
                    request.executionId(), ExternalGateExchangeDirection.INBOUND, request.dedupeKey());
            if (request.direction() == ExternalGateExchangeDirection.INBOUND && existing.isPresent()) {
                ExternalGateExchangeEntity duplicate = existing.get();
                duplicate.setDuplicateCount(duplicate.getDuplicateCount() + 1);
                return exchangeRepository.save(duplicate);
            }
        }
        int sequenceNo = exchangeRepository.findMaxSequenceNo(request.executionId()) + 1;
        ExternalGateExchangeEntity exchange = exchangeRepository.save(ExternalGateExchangeEntity.builder()
                .id(UUID.randomUUID())
                .executionId(request.executionId())
                .sequenceNo(sequenceNo)
                .direction(request.direction())
                .exchangeType(request.exchangeType())
                .dedupeKey(request.dedupeKey())
                .requestMethod(request.requestMethod())
                .requestUrl(request.requestUrl())
                .requestHeadersJson(ExternalGateRedactor.cap(
                        toJson(ExternalGateRedactor.redactHeaders(request.requestHeaders())),
                        properties.getHeadersCapBytes()))
                .requestBody(ExternalGateRedactor.cap(
                        ExternalGateRedactor.redactBody(request.requestBody()), properties.getBodyCapBytes()))
                .responseCode(request.responseCode())
                .responseHeadersJson(ExternalGateRedactor.cap(
                        toJson(ExternalGateRedactor.redactHeaders(request.responseHeaders())),
                        properties.getHeadersCapBytes()))
                .responseBody(ExternalGateRedactor.cap(
                        ExternalGateRedactor.redactBody(request.responseBody()), properties.getBodyCapBytes()))
                .observation(request.observation())
                .errorCode(request.errorCode())
                .durationMs(request.durationMs())
                .createdAt(Instant.now())
                .build());
        pruneRetention(execution);
        return exchange;
    }

    /** Keep first/newest records plus terminal evidence that may still be used after this commit. */
    private void pruneRetention(ExternalGateExecutionEntity execution) {
        UUID executionId = execution.getId();
        UUID firstId = exchangeRepository.findFirstByExecutionId(executionId)
                .map(ExternalGateExchangeEntity::getId).orElse(null);
        List<ExternalGateExchangeEntity> all = exchangeRepository.findByExecutionIdOrderBySequenceNoDesc(executionId);
        boolean unsettled = execution.getStatus() != ExternalGateExecutionStatus.RESOLVED
                && execution.getStatus() != ExternalGateExecutionStatus.TIMED_OUT
                && execution.getStatus() != ExternalGateExecutionStatus.FAILED
                && execution.getStatus() != ExternalGateExecutionStatus.CANCELLED;
        var protectedIds = new java.util.HashSet<UUID>();
        protectedIds.add(firstId);
        protectedIds.add(execution.getTerminalExchangeId());
        if (!all.isEmpty()) protectedIds.add(all.getFirst().getId()); // never reuse a sequence number
        for (var exchange : all) {
            // The commit-to-claim window and evidence I/O must not invalidate a resolver's reference.
            if (unsettled && ("TERMINAL".equals(exchange.getObservation())
                    || ("TRIGGER".equals(exchange.getExchangeType()) && "PENDING".equals(exchange.getObservation())))) {
                protectedIds.add(exchange.getId());
            }
        }
        protectedIds.remove(null);
        int remaining = Math.max(0, Math.max(2, properties.getMaxExchanges()) - protectedIds.size());
        for (var exchange : all) {
            if (protectedIds.contains(exchange.getId())) continue;
            if (remaining > 0) { remaining--; continue; }
            exchangeRepository.deleteById(exchange.getId());
        }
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
        var runId = ownedCallbacks.findRunId(executionId).orElse(null);
        if (runId == null || runRepository.findByIdForUpdate(runId).isEmpty()) return null;
        return executionRepository.findByIdForUpdate(executionId)
                .filter(execution -> runId.equals(execution.getRunId())).orElse(null);
    }

    private boolean hasAcceptedCallback(UUID executionId) {
        return ownedCallbacks != null && ownedCallbacks.findResult(executionId).isPresent();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void completeOwnedCallback(ExternalGateExecutionEntity execution, String route, String summary, String errorCode) {
        boolean timedOut = TransitionName.ON_TIMEOUT.equals(route) && errorCode == null;
        execution.setStatus(timedOut ? ExternalGateExecutionStatus.TIMED_OUT
                : errorCode == null ? ExternalGateExecutionStatus.RESOLVED : ExternalGateExecutionStatus.FAILED);
        execution.setRoute(errorCode == null ? route : null);
        execution.setStepSummaryJson(summary);
        execution.setErrorCode(errorCode);
        execution.setFinishedAt(ownedCallbacks.databaseNow());
        execution.setNextPollAt(null);
        execution.setNextDispatchAt(null);
        var saved = executionRepository.save(execution);
        pruneRetention(saved);
        if (errorCode == null && !timedOut) {
            hookDispatcher.dispatch(execution.getRunId(),
                    ru.hgd.sdlc.domain.webhook.WebhookEvent.EXTERNAL_GATE_RESOLVED);
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    void recordAbandonedOwnedTrigger(UUID executionId, String reason) {
        exchangeRepository.findByExecutionIdOrderBySequenceNoDesc(executionId).stream()
                .filter(row -> "TRIGGER".equals(row.getExchangeType()))
                .findFirst()
                .filter(row -> "PENDING".equals(row.getObservation()))
                .ifPresent(row -> recordOwnedTriggerResponse(executionId, row.getId(), null,
                        "DELIVERY_UNKNOWN", "DELIVERY_UNKNOWN", reason, 0));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    void recordOwnedTriggerResponse(UUID executionId, UUID exchangeId, ExternalGateHttpResponse response,
            String observation, String errorCode, String message, long durationMs) {
        var exchange = exchangeRepository.findById(exchangeId)
                .filter(row -> executionId.equals(row.getExecutionId()) && "TRIGGER".equals(row.getExchangeType())
                        && "PENDING".equals(row.getObservation()))
                .orElseThrow(() -> new IllegalStateException("The fenced trigger request exchange is missing"));
        if (response != null) {
            exchange.setResponseCode(response.statusCode());
            exchange.setResponseHeadersJson(ExternalGateRedactor.cap(toJson(ExternalGateRedactor.redactHeaders(
                    response.headers())), properties.getHeadersCapBytes()));
        }
        exchange.setResponseBody(ExternalGateRedactor.cap(ExternalGateRedactor.redactBody(
                response == null ? message : response.body()), properties.getBodyCapBytes()));
        exchange.setObservation(observation);
        exchange.setErrorCode(errorCode);
        exchange.setDurationMs(durationMs);
        exchangeRepository.save(exchange);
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
        pruneRetention(saved);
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

    /**
     * Ручной повтор триггера после DELIVERY_UNKNOWN: оператор проверил внешнюю
     * систему и подтвердил, что job не запускался. Новый dispatch-тик с чистого
     * счётчика попыток; аудит фиксирует актора.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public ExternalGateExecutionEntity retryDispatch(UUID executionId, String actorId) {
        boolean managed = ownedCallbacks != null;
        var execution = managed ? lockCompetingResolution(executionId) : requireExecution(executionId);
        if (execution == null || hasAcceptedCallback(executionId)) {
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

    /** Joins the current owner's Stop transaction and leaves any accepted result pinned. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void cancelOwnedExternalGate(RunEntity run) {
        if (run.getCurrentNodeId() == null) return;
        nodeExecutionRepository.findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(run.getId(), run.getCurrentNodeId())
                .filter(attempt -> NodeKind.EXTERNAL_GATE.equals(attempt.getNodeKind()))
                .flatMap(attempt -> executionRepository.findByNodeExecutionId(attempt.getId()))
                .flatMap(gate -> executionRepository.findByIdForUpdate(gate.getId()))
                .filter(gate -> run.getId().equals(gate.getRunId())
                        && run.getCurrentNodeId().equals(gate.getNodeId())
                        && run.getDebugContinuationEpoch() == gate.getDebugContinuationEpoch() && !isTerminal(gate))
                .ifPresent(gate -> {
                    gate.setStatus(ExternalGateExecutionStatus.CANCELLED);
                    gate.setFinishedAt(ownedCallbacks == null ? Instant.now() : ownedCallbacks.databaseNow());
                    gate.setNextPollAt(null);
                    gate.setNextDispatchAt(null);
                    executionRepository.save(gate);
                });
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

    private static boolean isTerminal(ExternalGateExecutionEntity execution) {
        return execution.getStatus() == ExternalGateExecutionStatus.RESOLVED
                || execution.getStatus() == ExternalGateExecutionStatus.TIMED_OUT
                || execution.getStatus() == ExternalGateExecutionStatus.FAILED
                || execution.getStatus() == ExternalGateExecutionStatus.CANCELLED;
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

    private static String extractProviderType(String adapterId) {
        int at = adapterId.indexOf('@');
        return at > 0 ? adapterId.substring(0, at) : adapterId;
    }

    public record AppendExchangeRequest(
            UUID executionId,
            ExternalGateExchangeDirection direction,
            String exchangeType,
            String dedupeKey,
            String requestMethod,
            String requestUrl,
            Map<String, String> requestHeaders,
            String requestBody,
            Integer responseCode,
            Map<String, String> responseHeaders,
            String responseBody,
            String observation,
            String errorCode,
            Long durationMs
    ) {
    }
}
