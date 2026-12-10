package ru.hgd.sdlc.application.externalgate.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.port.in.RunWakeUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.externalgate.port.out.OwnedExternalGateCallbackRepository;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.application.externalgate.config.ExternalGateProperties;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateExecutionRepository;
import ru.hgd.sdlc.application.externalgate.port.out.RunExternalGateBindingRepository;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExchangeDirection;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionStatus;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Приём входящего callback. gate_id — корреляция, авторизация — токен адаптера
 * (сравнение hash constant-time). Дедупликация по event id (или
 * хешу тела), 202 — идемпотентный ответ для повторов доставки.
 */
@Service
public class ExternalGateCallbackService {

    private static final Logger log = LoggerFactory.getLogger(ExternalGateCallbackService.class);

    public enum AcceptResult {
        ACCEPTED,
        DUPLICATE,
        NON_TERMINAL
    }

    public static class CallbackRejectedException extends RuntimeException {
        private final int status;

        public CallbackRejectedException(int status, String message) {
            super(message);
            this.status = status;
        }

        public int status() {
            return status;
        }
    }

    private final ExternalGateExecutionRepository executionRepository;
    private final RunExternalGateBindingRepository bindingRepository;
    private final ExternalGateProviderRegistry providerRegistry;
    private final ExternalGateTxService txService;
    private final ExternalGateResolutionService resolutionService;
    private final ExternalGateProperties properties;
    private final ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository runRepository;
    private final ru.hgd.sdlc.application.externalgate.port.out.ExternalGateCallbackRepository callbackRepository;
    private final ru.hgd.sdlc.application.externalgate.port.out.ExternalGateExchangeRepository exchangeRepository;
    private final ru.hgd.sdlc.application.externalgate.port.out.ExternalAdapterConfigRepository adapterConfigRepository;
    private final ExternalGateCallbackTokenService callbackTokenService = new ExternalGateCallbackTokenService();
    private final com.fasterxml.jackson.databind.ObjectMapper objectMapper;
    private final org.springframework.transaction.support.TransactionTemplate recording;
    private OwnedExternalGateCallbackRepository ownedCallbacks;
    private ExecutionNodeExecutionRepository attempts;
    private RunWakeUseCase wake;

    @Value("${hgsdlc.application.role:standalone}")
    private String applicationRole = "standalone";

    @Autowired(required = false)
    void configureOwnedCallbacks(OwnedExternalGateCallbackRepository ownedCallbacks,
            ExecutionNodeExecutionRepository attempts, RunWakeUseCase wake) {
        this.ownedCallbacks = ownedCallbacks;
        this.attempts = attempts;
        this.wake = wake;
    }

    public ExternalGateCallbackService(
            ExternalGateExecutionRepository executionRepository,
            RunExternalGateBindingRepository bindingRepository,
            ExternalGateProviderRegistry providerRegistry,
            ExternalGateTxService txService,
            ExternalGateResolutionService resolutionService,
            ExternalGateProperties properties,
            ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository runRepository,
            ru.hgd.sdlc.application.externalgate.port.out.ExternalGateCallbackRepository callbackRepository,
            ru.hgd.sdlc.application.externalgate.port.out.ExternalGateExchangeRepository exchangeRepository,
            com.fasterxml.jackson.databind.ObjectMapper objectMapper,
            ru.hgd.sdlc.application.externalgate.port.out.ExternalAdapterConfigRepository adapterConfigRepository,
            org.springframework.transaction.PlatformTransactionManager transactionManager
    ) {
        this.recording = new org.springframework.transaction.support.TransactionTemplate(transactionManager);
        this.recording.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.executionRepository = executionRepository;
        this.runRepository = runRepository;
        this.bindingRepository = bindingRepository;
        this.providerRegistry = providerRegistry;
        this.txService = txService;
        this.resolutionService = resolutionService;
        this.properties = properties;
        this.callbackRepository = callbackRepository;
        this.exchangeRepository = exchangeRepository;
        this.objectMapper = objectMapper;
        this.adapterConfigRepository = adapterConfigRepository;
    }

    public record Accepted(AcceptResult result, UUID gateId, String route) {
    }

    public Accepted accept(
            String providerType,
            String authorizationHeader,
            String eventId,
            String body
    ) {
        UUID gateId = parseGateId(body);
        ExternalGateExecutionEntity execution = executionRepository.findById(gateId)
                .orElseThrow(() -> new CallbackRejectedException(404, "unknown gate"));

        admission(authorizationHeader, execution);
        if (!execution.getProviderType().equalsIgnoreCase(providerType)) {
            throw new CallbackRejectedException(404, "provider does not match gate");
        }
        requireAvailableCallbackPath();
        if (ownedCallbacks == null && checkTerminalOrDeadline(execution, dedupeKeyOf(eventId, body),
                "/api/external-gates/callback/" + providerType,
                exchangeRepository.findDuplicate(execution.getId(), ExternalGateExchangeDirection.INBOUND,
                        dedupeKeyOf(eventId, body)).isPresent())) {
            recordDelivery(authorizationHeader, null, null, duplicateRequest(execution.getId(),
                    dedupeKeyOf(eventId, body), "/api/external-gates/callback/" + providerType));
            return new Accepted(AcceptResult.DUPLICATE, execution.getId(), execution.getRoute());
        }

        ExternalGateProviderPort provider = providerRegistry.require(execution.getProviderType());
        String configYaml = bindingRepository.findById(execution.getBindingId())
                .orElseThrow(() -> new CallbackRejectedException(410, "binding lost"))
                .getConfigYaml();
        ExternalGateProviderPort.ProviderConfig config = provider.parseAndValidate(configYaml);

        // Колонка dedupe_key — varchar(200): чужой event-id произвольной длины не должен
        // ронять вставку констрейнтом (500 вместо идемпотентного 202)
        String dedupeKey = dedupeKeyOf(eventId, body);

        String route = "/api/external-gates/callback/" + providerType;
        if (ownedCallbacks != null && (acceptedExchange(gateId, dedupeKey)
                || callbackRepository.findByExecutionIdAndDedupeKey(gateId, dedupeKey).isPresent())) {
            var receipt = recordDelivery(authorizationHeader, null, null, duplicateRequest(gateId, dedupeKey, route));
            return new Accepted(AcceptResult.DUPLICATE, gateId, receipt.execution().getRoute());
        }

        ExternalGateProviderPort.CallbackOutcome outcome;
        try {
            outcome = provider.parseCallback(config, body, eventId);
        } catch (ValidationException ex) {
            throw new CallbackRejectedException(400, "invalid callback payload: " + ex.getMessage());
        } catch (ExternalGateProviderPort.ProtocolException ex) {
            // Зеркально poll-пути (ExternalGatePollingWorker): неретраебельная ошибка
            // протокола — техническая ошибка гейта (implicit failure), ретраебельная —
            // событие не завершает ожидание (страховка — deadline-сканер). Ни в одном
            // случае внешняя система не должна получать 500 и бесконечно ретраить.
            if (ex.isRetryable()) {
                return new Accepted(AcceptResult.NON_TERMINAL, execution.getId(), null);
            }
            if (ownedCallbacks != null) {
                var receipt = recordDelivery(authorizationHeader, null, null,
                        callbackRequest(gateId, dedupeKey, route, body, "ERROR", ex.code()),
                        ExternalGateCallbackResult.technicalError(ex.code(), ex.getMessage()));
                return new Accepted(receipt.terminalDuplicate() ? AcceptResult.DUPLICATE : AcceptResult.ACCEPTED,
                        gateId, "technical_failure");
            }
            journalCallbackProtocolError(execution, body, ex);
            try {
                resolutionService.technicalFailure(execution.getId(), ex.code(), ex.getMessage());
            } catch (RuntimeException failureEx) {
                // claim мог остаться висеть в RESOLVING — его вернёт sweepStuckResolving;
                // внешней системе уже отдан успешный приём: событие потреблено
                log.error("external_gate_callback_technical_failure_failed gateId={}", gateId, failureEx);
            }
            return new Accepted(AcceptResult.ACCEPTED, execution.getId(), "technical_failure");
        }

        if (outcome instanceof ExternalGateProviderPort.CallbackIgnored ignored) {
            var receiptIgnored = recordDelivery(authorizationHeader, null, null, new ExternalGateTxService.AppendExchangeRequest(
                    execution.getId(), ExternalGateExchangeDirection.INBOUND, "CALLBACK", dedupeKey,
                    "POST", "/api/external-gates/callback/" + providerType,
                    Map.of("Authorization", "<redacted>"), body,
                    202, Map.of(), "{\"accepted\":true}", "PENDING", null, null));
            boolean duplicateIgnored = receiptIgnored.terminalDuplicate()
                    || receiptIgnored.exchange().getDuplicateCount() > 0;
            return new Accepted(
                    duplicateIgnored ? AcceptResult.DUPLICATE : AcceptResult.NON_TERMINAL,
                    execution.getId(), null);
        }

        ExternalGateProviderPort.CallbackTerminal terminal =
                (ExternalGateProviderPort.CallbackTerminal) outcome;
        var receipt = recordDelivery(authorizationHeader, null, null,
                callbackRequest(gateId, dedupeKey, route, body, "TERMINAL", null),
                ExternalGateCallbackResult.terminal(terminal.terminal()));
        if (receipt.terminalDuplicate()) return new Accepted(AcceptResult.DUPLICATE, gateId, receipt.execution().getRoute());
        if (ownedCallbacks != null) return new Accepted(AcceptResult.ACCEPTED, gateId, "terminal");
        var exchange = receipt.exchange();
        boolean duplicate = exchange.getDuplicateCount() > 0;
        if (duplicate) {
            // Первая доставка зафиксировала exchange, но могла не доехать до
            // разрешения (сбой/рестарт между транзакциями). Гейт ещё не
            // терминальный — повторяем разрешение; идемпотентность даёт claim-CAS.
            ExternalGateExecutionEntity fresh = executionRepository.findById(gateId).orElse(execution);
            if (fresh.getStatus() == ExternalGateExecutionStatus.WAITING
                    || fresh.getStatus() == ExternalGateExecutionStatus.DISPATCH_PENDING
                    || fresh.getStatus() == ExternalGateExecutionStatus.DISPATCHING
                    || fresh.getStatus() == ExternalGateExecutionStatus.RESOLVING) {
                resolutionService.resolveTerminal(fresh.getId(), terminal.terminal(), "CALLBACK", exchange.getId());
                return new Accepted(AcceptResult.ACCEPTED, fresh.getId(), "terminal");
            }
            return new Accepted(AcceptResult.DUPLICATE, execution.getId(), execution.getRoute());
        }
        resolutionService.resolveTerminal(execution.getId(), terminal.terminal(), "CALLBACK", exchange.getId());
        return new Accepted(AcceptResult.ACCEPTED, execution.getId(), "terminal");
    }

    /**
     * Generic-колбек (провайдеро-независимый контракт, режим CALLBACK):
     * POST /api/external-gates/callback/{runId}/{gateId} с телом {status, details}.
     * status success/succeeded/ok → on_success, failure/failed/error → on_rework,
     * прочие (например running) — запись без перехода. Каждая доставка пишется в
     * external_gate_callback (runId, gateId, status, details — любой JSON).
     */
    public Accepted acceptGeneric(
            UUID runId,
            UUID gateId,
            String authorizationHeader,
            String eventId,
            String status,
            Object details,
            String rawBody
    ) {
        ExternalGateExecutionEntity execution = executionRepository.findById(gateId)
                .orElseThrow(() -> new CallbackRejectedException(404, "unknown gate"));
        String route = "/api/external-gates/callback/" + runId + "/" + gateId;
        String dedupeKey = dedupeKeyOf(eventId, rawBody);
        admission(authorizationHeader, execution);
        if (!execution.getRunId().equals(runId)) {
            throw new CallbackRejectedException(404, "gate does not belong to run");
        }
        requireAvailableCallbackPath();
        boolean knownDuplicate = (ownedCallbacks != null && acceptedExchange(gateId, dedupeKey))
                || callbackRepository.findByExecutionIdAndDedupeKey(gateId, dedupeKey).isPresent();
        if (ownedCallbacks == null ? checkTerminalOrDeadline(execution, dedupeKey, route, knownDuplicate) : knownDuplicate) {
            recordDelivery(authorizationHeader, "duplicate", null, duplicateRequest(gateId, dedupeKey, route));
            return new Accepted(AcceptResult.DUPLICATE, gateId, execution.getRoute());
        }
        if (status == null || status.isBlank()) {
            throw new CallbackRejectedException(400, "status is required");
        }
        String normalized = status.trim().toLowerCase(java.util.Locale.ROOT);

        ExternalGateProviderPort.GateOutcome outcome = switch (normalized) {
            case "success", "succeeded", "ok" -> ExternalGateProviderPort.GateOutcome.SUCCESS;
            case "failure", "failed", "error" -> ExternalGateProviderPort.GateOutcome.REWORK;
            default -> null;
        };

        var terminal = outcome == null ? null : new ExternalGateProviderPort.TerminalResult(outcome, normalized, null, null);
        var receipt = recordDelivery(authorizationHeader, normalized, details,
                callbackRequest(gateId, dedupeKey, route, rawBody, outcome == null ? "PENDING" : "TERMINAL", null),
                terminal == null ? null : ExternalGateCallbackResult.terminal(terminal));
        if (receipt.terminalDuplicate()) return new Accepted(AcceptResult.DUPLICATE, gateId, receipt.execution().getRoute());
        var exchange = receipt.exchange();
        boolean duplicate = exchange.getDuplicateCount() > 0;
        if (outcome == null) {
            return new Accepted(duplicate ? AcceptResult.DUPLICATE : AcceptResult.NON_TERMINAL, gateId, null);
        }
        if (ownedCallbacks != null) return new Accepted(AcceptResult.ACCEPTED, gateId, "terminal");
        if (duplicate) {
            // как в provider-пути: первая доставка могла не доехать до разрешения
            ExternalGateExecutionEntity fresh = executionRepository.findById(gateId).orElse(execution);
            if (fresh.getStatus() == ExternalGateExecutionStatus.WAITING
                    || fresh.getStatus() == ExternalGateExecutionStatus.DISPATCH_PENDING
                    || fresh.getStatus() == ExternalGateExecutionStatus.DISPATCHING
                    || fresh.getStatus() == ExternalGateExecutionStatus.RESOLVING) {
                resolutionService.resolveTerminal(fresh.getId(),
                        new ExternalGateProviderPort.TerminalResult(outcome, normalized, null, null),
                        "CALLBACK", exchange.getId());
                return new Accepted(AcceptResult.ACCEPTED, fresh.getId(), "terminal");
            }
            return new Accepted(AcceptResult.DUPLICATE, gateId, execution.getRoute());
        }
        resolutionService.resolveTerminal(gateId,
                new ExternalGateProviderPort.TerminalResult(outcome, normalized, null, null),
                "CALLBACK", exchange.getId());
        return new Accepted(AcceptResult.ACCEPTED, gateId, "terminal");
    }

    private void requireAvailableCallbackPath() {
        if (ownedCallbacks == null && "api".equalsIgnoreCase(applicationRole.trim())) {
            throw new CallbackRejectedException(503, "Durable External Gate callback storage is unavailable");
        }
    }

    private ExternalGateTxService.AppendExchangeRequest callbackRequest(UUID gateId, String dedupeKey,
            String route, String body, String observation, String errorCode) {
        return new ExternalGateTxService.AppendExchangeRequest(gateId, ExternalGateExchangeDirection.INBOUND,
                "CALLBACK", dedupeKey, "POST", route, Map.of("Authorization", "<redacted>"), body,
                202, Map.of(), "{\"accepted\":true}", observation, errorCode, null);
    }

    private boolean acceptedExchange(UUID executionId, String key) {
        return exchangeRepository.findDuplicate(executionId, ExternalGateExchangeDirection.INBOUND, key)
                .filter(exchange -> Integer.valueOf(202).equals(exchange.getResponseCode())).isPresent();
    }

    private ExternalGateTxService.AppendExchangeRequest duplicateRequest(UUID executionId, String key, String route) {
        return new ExternalGateTxService.AppendExchangeRequest(executionId, ExternalGateExchangeDirection.INBOUND,
                "CALLBACK", key, "POST", route, Map.of(), null, 202, Map.of(), null, "PENDING", null, null);
    }

    private record Receipt(ExternalGateExecutionEntity execution,
            ru.hgd.sdlc.domain.externalgate.ExternalGateExchangeEntity exchange,
            boolean terminalDuplicate, CallbackRejectedException rejection) {}

    /** Only DB admission and journal writes run under this lock; parsing, I/O and resolution stay outside. */
    private Receipt recordDelivery(String authorizationHeader, String genericStatus, Object details,
            ExternalGateTxService.AppendExchangeRequest request) {
        return recordDelivery(authorizationHeader, genericStatus, details, request, null);
    }

    private Receipt recordDelivery(String authorizationHeader, String genericStatus, Object details,
            ExternalGateTxService.AppendExchangeRequest request, ExternalGateCallbackResult result) {
        if (ownedCallbacks != null) {
            return recordOwnedDelivery(authorizationHeader, genericStatus, details, request, result);
        }
        Receipt receipt = recording.execute(transaction -> {
            var execution = executionRepository.findByIdForUpdate(request.executionId())
                    .orElseThrow(() -> new CallbackRejectedException(404, "unknown gate"));
            admission(authorizationHeader, execution);
            boolean duplicate = genericStatus != null
                    ? callbackRepository.findByExecutionIdAndDedupeKey(execution.getId(), request.dedupeKey()).isPresent()
                    : exchangeRepository.findDuplicate(execution.getId(), ExternalGateExchangeDirection.INBOUND,
                            request.dedupeKey()).isPresent();
            try {
                if (checkTerminalOrDeadline(execution, request.dedupeKey(), request.requestUrl(), duplicate)) {
                    // Increment the existing journal counter under the same lock, if retention kept it.
                    var existing = exchangeRepository.findDuplicate(execution.getId(), ExternalGateExchangeDirection.INBOUND,
                            request.dedupeKey());
                    var exchange = existing.isPresent() ? txService.appendExchange(request) : null;
                    return new Receipt(execution, exchange, true, null);
                }
            } catch (CallbackRejectedException rejection) {
                // Commit the late-event diagnostic, then return the existing HTTP rejection outside the transaction.
                return new Receipt(execution, null, false, rejection);
            }
            if (genericStatus != null) recordCallback(execution, request.dedupeKey(), genericStatus, details);
            return new Receipt(execution, txService.appendExchange(request), false, null);
        });
        if (receipt.rejection() != null) throw receipt.rejection();
        return receipt;
    }

    private Receipt recordOwnedDelivery(String authorizationHeader, String genericStatus, Object details,
            ExternalGateTxService.AppendExchangeRequest request, ExternalGateCallbackResult result) {
        var receipt = recording.execute(transaction -> {
            var runId = ownedCallbacks.findRunId(request.executionId())
                    .orElseThrow(() -> new CallbackRejectedException(404, "unknown gate"));
            var run = runRepository.findByIdForUpdate(runId)
                    .orElseThrow(() -> new CallbackRejectedException(404, "run not found"));
            var execution = executionRepository.findByIdForUpdate(request.executionId())
                    .filter(gate -> run.getId().equals(gate.getRunId()))
                    .orElseThrow(() -> new CallbackRejectedException(404, "unknown gate"));
            admission(authorizationHeader, execution, run);
            boolean journalDuplicate = acceptedExchange(execution.getId(), request.dedupeKey());
            boolean duplicate = journalDuplicate
                    || callbackRepository.findByExecutionIdAndDedupeKey(execution.getId(), request.dedupeKey()).isPresent();
            if (duplicate) {
                var exchange = journalDuplicate ? txService.appendExchange(request) : null;
                return new Receipt(execution, exchange, true, null);
            }
            if (!isCurrentAttempt(run, execution) || isTerminal(execution.getStatus())) {
                journalLateCallback(execution, request.dedupeKey(), "gate already terminal", request.requestUrl());
                return new Receipt(execution, null, false, new CallbackRejectedException(410, "gate already terminal"));
            }
            if (!ownedCallbacks.databaseNow().isBefore(execution.getDeadlineAt())) {
                journalLateCallback(execution, request.dedupeKey(), "deadline passed", request.requestUrl());
                return new Receipt(execution, null, false, new CallbackRejectedException(410, "gate deadline passed"));
            }
            boolean alreadyRecorded = ownedCallbacks.findResult(execution.getId()).isPresent();
            if (execution.getStatus() == ExternalGateExecutionStatus.RESOLVING && !alreadyRecorded) {
                journalLateCallback(execution, request.dedupeKey(), "gate already resolving", request.requestUrl());
                return new Receipt(execution, null, false, new CallbackRejectedException(410, "gate already resolving"));
            }
            if (genericStatus != null) recordCallback(execution, request.dedupeKey(), genericStatus, details);
            if (result != null && alreadyRecorded) {
                var ignored = callbackRequest(execution.getId(), request.dedupeKey(), request.requestUrl(),
                        request.requestBody(), "PENDING", request.errorCode());
                return new Receipt(execution, txService.appendExchange(ignored), true, null);
            }
            var exchange = txService.appendExchange(request);
            if (result != null && !ownedCallbacks.saveFirstResult(execution.getId(), exchange.getId(), encode(result))) {
                throw new IllegalStateException("The locked External Gate callback slot was already filled");
            }
            return new Receipt(execution, exchange, false, null);
        });
        if (receipt.rejection() != null) throw receipt.rejection();
        if (result != null && !receipt.terminalDuplicate()) {
            try {
                wake.wakeAfterCommit(receipt.execution().getRunId());
            } catch (RuntimeException failure) {
                log.warn("External Gate callback wake deferred for Run {}", receipt.execution().getRunId());
            }
        }
        return receipt;
    }

    private boolean isCurrentAttempt(RunEntity run, ExternalGateExecutionEntity execution) {
        if ((run.getStatus() != RunStatus.WAITING_EXTERNAL_GATE && run.getStatus() != RunStatus.STOPPING)
                || !Objects.equals(run.getCurrentNodeId(), execution.getNodeId())
                || run.getDebugContinuationEpoch() != execution.getDebugContinuationEpoch()) {
            return false;
        }
        return attempts.findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(run.getId(), execution.getNodeId())
                .filter(attempt -> execution.getNodeExecutionId().equals(attempt.getId()))
                .filter(attempt -> !run.usesPerAttemptCheckpoints() || Boolean.TRUE.equals(attempt.getCurrentLine()))
                .filter(attempt -> attempt.getStatus() == NodeExecutionStatus.WAITING_EXTERNAL_GATE).isPresent();
    }

    private static boolean isTerminal(ExternalGateExecutionStatus status) {
        return status == ExternalGateExecutionStatus.RESOLVED || status == ExternalGateExecutionStatus.TIMED_OUT
                || status == ExternalGateExecutionStatus.FAILED || status == ExternalGateExecutionStatus.CANCELLED;
    }

    private String encode(ExternalGateCallbackResult result) {
        try {
            return objectMapper.writeValueAsString(result);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Cannot encode the External Gate callback", failure);
        }
    }

    /** Авторизация токеном адаптера перед проверкой режима и состояния. */
    private void admission(String authorizationHeader, ExternalGateExecutionEntity execution) {
        admission(authorizationHeader, execution, null);
    }

    private void admission(String authorizationHeader, ExternalGateExecutionEntity execution, RunEntity lockedRun) {
        var adapter = adapterConfigRepository.findById(execution.getAdapterId()).orElse(null);
        if (adapter == null || !callbackTokenService.matches(
                authorizationHeader, adapter.getCallbackTokenHash())) {
            throw new CallbackRejectedException(401, "invalid callback token");
        }
        if (execution.getCompletionMode() != ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode.CALLBACK) {
            throw new CallbackRejectedException(409, "gate is not in CALLBACK mode");
        }
        if (adapter.getStatus() != ru.hgd.sdlc.domain.externalgate.ExternalAdapterStatus.ACTIVE) {
            throw new CallbackRejectedException(403, "adapter is not active");
        }
        String projectId = lockedRun == null ? runProjectIdOf(execution) : lockedRun.getProjectId().toString();
        if (!adapter.getProjectId().toString().equals(projectId)) {
            throw new CallbackRejectedException(403, "adapter belongs to another project");
        }
    }

    /** After authentication and path checks, repeat delivery stays idempotent. */
    private boolean checkTerminalOrDeadline(ExternalGateExecutionEntity execution, String dedupeKey,
            String route, boolean knownDuplicate) {
        if (execution.getStatus() == ExternalGateExecutionStatus.RESOLVED
                || execution.getStatus() == ExternalGateExecutionStatus.TIMED_OUT
                || execution.getStatus() == ExternalGateExecutionStatus.FAILED
                || execution.getStatus() == ExternalGateExecutionStatus.CANCELLED) {
            if (knownDuplicate) return true;
            journalLateCallback(execution, dedupeKey, "gate already terminal", route);
            throw new CallbackRejectedException(410, "gate already terminal");
        }
        // Deadline строг: результат после него не может «обогнать» on_timeout —
        // иначе гонка «поздний SUCCESS против сканера» решалась бы непредсказуемо.
        if (execution.getDeadlineAt() != null && !Instant.now().isBefore(execution.getDeadlineAt())) {
            journalLateCallback(execution, dedupeKey, "deadline passed", route);
            throw new CallbackRejectedException(410, "gate deadline passed");
        }
        return false;
    }

    /** Строка в external_gate_callback; true — доставка с таким dedupe-ключом уже была. */
    private boolean recordCallback(
            ExternalGateExecutionEntity execution, String dedupeKey, String status, Object details
    ) {
        if (callbackRepository.findByExecutionIdAndDedupeKey(execution.getId(), dedupeKey).isPresent()) {
            return true;
        }
        String detailsJson = null;
        if (details != null) {
            try {
                detailsJson = objectMapper.writeValueAsString(details);
            } catch (Exception ex) {
                detailsJson = null;
            }
            // details — произвольный JSON, но журнал не должен расти неограниченно
            if (detailsJson != null && detailsJson.length() > 16_384) {
                detailsJson = detailsJson.substring(0, 16_384);
            }
        }
        callbackRepository.save(ru.hgd.sdlc.domain.externalgate.ExternalGateCallbackEntity.builder()
                .id(UUID.randomUUID())
                .runId(execution.getRunId())
                .executionId(execution.getId())
                .status(status.length() > 64 ? status.substring(0, 64) : status)
                .detailsJson(detailsJson)
                .dedupeKey(dedupeKey)
                .createdAt(Instant.now())
                .build());
        return false;
    }

    /** Проект рана гейта должен совпадать с проектом адаптера. */
    private String runProjectIdOf(ExternalGateExecutionEntity execution) {
        return runRepository.findById(execution.getRunId())
                .map(run -> run.getProjectId().toString())
                .orElseThrow(() -> new CallbackRejectedException(404, "run not found"));
    }

    /** Колонка varchar(200): срезаем чужой event-id, для тела — sha256. */
    private static String dedupeKeyOf(String eventId, String body) {
        return eventId != null && !eventId.isBlank()
                ? eventId.substring(0, Math.min(eventId.length(), 200))
                : ExternalGateRedactor.sha256Hex(body == null ? "" : body);
    }

    /**
     * P2: первое позднее событие сохраняется в журнал с пометкой LATE (не
     * повторяя переход). Дублей не будет: дедуп-ключ тот же — счётчик растёт
     * на существующей строке; усечение журнала может вытеснить поздние записи,
     * но первая (терминальная) остаётся по правилу retention.
     */
    private void journalLateCallback(
            ExternalGateExecutionEntity execution, String dedupeKey, String reason, String route) {
        try {
            txService.appendExchange(new ExternalGateTxService.AppendExchangeRequest(
                    execution.getId(), ExternalGateExchangeDirection.INBOUND, "CALLBACK", dedupeKey,
                    "POST", route,
                    Map.of("Authorization", "<redacted>"), null,
                    410, Map.of(), "\"accepted\":false", "LATE", null, null));
        } catch (RuntimeException ex) {
            // журнал — best-effort: отказ журнала не должен менять код ответа
        }
    }

    /**
     * Журнал неретраебельной ошибки протокола (аналог journalPoll c observation
     * ERROR в poll-пути). Без dedupe-ключа: если и сама резолюция упадёт, повторная
     * доставка события должна снова дойти до technicalFailure, а не уйти в дубль.
     */
    private void journalCallbackProtocolError(
            ExternalGateExecutionEntity execution,
            String body,
            ExternalGateProviderPort.ProtocolException ex
    ) {
        try {
            txService.appendExchange(new ExternalGateTxService.AppendExchangeRequest(
                    execution.getId(), ExternalGateExchangeDirection.INBOUND, "CALLBACK", null,
                    "POST", "/api/external-gates/callback/" + execution.getProviderType(),
                    Map.of("Authorization", "<redacted>"), body,
                    202, Map.of(), "{\"accepted\":true}", "ERROR", ex.code(), null));
        } catch (RuntimeException journalEx) {
            // журнал — best-effort: отказ журнала не меняет обработку события
        }
    }


    private static UUID parseGateId(String body) {
        try {
            String raw = new com.fasterxml.jackson.databind.ObjectMapper()
                    .readTree(body == null ? "" : body)
                    .path("gate_id")
                    .asText(null);
            if (raw == null) {
                throw new CallbackRejectedException(404, "gate_id missing");
            }
            return UUID.fromString(raw);
        } catch (CallbackRejectedException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new CallbackRejectedException(400, "malformed payload");
        }
    }

}
