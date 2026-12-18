package ru.hgd.sdlc.application.externalgate.service;

import org.springframework.context.annotation.Conditional;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.externalgate.config.ExternalGateProperties;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort;
import ru.hgd.sdlc.application.externalgate.model.RequestParameterException;
import ru.hgd.sdlc.application.externalgate.port.ExternalHttpTransportPort;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalAdapterConfigRepository;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateExecutionRepository;
import ru.hgd.sdlc.application.externalgate.port.out.RunExternalGateBindingRepository;
import ru.hgd.sdlc.application.externalgate.port.out.SecretStorePort;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateExchangeJournal.AppendExchangeRequest;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalAdapterConfigEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionStatus;
import ru.hgd.sdlc.domain.externalgate.RunExternalGateBindingEntity;
import ru.hgd.sdlc.application.useractivity.service.IntegrationCallRecorder;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Dispatch worker: lease-free claim (single-JVM платформа, CAS через @Version),
 * построение trigger-запроса с контекстом рана, журнал TRIGGER, классификация
 * ошибок (сеть до отправки vs AUTH/CONFIG vs DELIVERY_UNKNOWN).
 */
@Conditional(WorkerExecutionMode.PreviousSchema.class)
@Service
public class ExternalGateDispatchWorker {

    private static final Logger log = LoggerFactory.getLogger(ExternalGateDispatchWorker.class);
    private static final int BATCH = 10;
    private volatile boolean recoveredInterruptedDispatches;

    private final ExternalGateExecutionRepository executionRepository;
    private final RunExternalGateBindingRepository bindingRepository;
    private final ExternalAdapterRuntimeAccess runtimeAccess;
    private final ExternalGateProviderRegistry providerRegistry;
    private final ExternalHttpTransportPort transport;
    private final ExternalGateTxService txService;
    private final ExternalGateResolutionService resolutionService;
    private final ExecutionRunRepository runRepository;
    private final ExternalGateProperties properties;
    private final ExternalGateRequestParameterService requestParameters;

    /** Журнал действий: необязательная зависимость — воркер собирается вручную в тестах. */
    @Autowired(required = false)
    private IntegrationCallRecorder integrationCalls;

    public ExternalGateDispatchWorker(
            ExternalGateExecutionRepository executionRepository,
            RunExternalGateBindingRepository bindingRepository,
            ExternalAdapterRuntimeAccess runtimeAccess,
            ExternalGateProviderRegistry providerRegistry,
            ExternalHttpTransportPort transport,
            ExternalGateTxService txService,
            ExternalGateResolutionService resolutionService,
            ExecutionRunRepository runRepository,
            ExternalGateProperties properties,
            ExternalGateRequestParameterService requestParameters
    ) {
        this.executionRepository = executionRepository;
        this.bindingRepository = bindingRepository;
        this.runtimeAccess = runtimeAccess;
        this.providerRegistry = providerRegistry;
        this.transport = transport;
        this.txService = txService;
        this.resolutionService = resolutionService;
        this.runRepository = runRepository;
        this.properties = properties;
        this.requestParameters = requestParameters;
    }

    @Scheduled(fixedDelayString = "${runtime.external-gate.dispatch-interval-ms:5000}")
    public void dispatchPending() {
        if (!recoverInterruptedDispatches()) {
            return;
        }
        List<ExternalGateExecutionEntity> claimable = executionRepository.findClaimableDispatch(Instant.now());
        for (ExternalGateExecutionEntity execution : claimable.stream().limit(BATCH).toList()) {
            try {
                dispatchOne(execution);
            } catch (OptimisticLockingFailureException ex) {
                log.info("external_gate_dispatch_cas_conflict executionId={}", execution.getId());
            } catch (RuntimeException ex) {
                log.error("external_gate_dispatch_failed executionId={}", execution.getId(), ex);
            }
        }
    }

    private synchronized boolean recoverInterruptedDispatches() {
        if (recoveredInterruptedDispatches) return true;
        boolean complete = true;
        for (ExternalGateExecutionEntity execution :
                executionRepository.findByStatusIn(List.of(ExternalGateExecutionStatus.DISPATCHING))) {
            try {
                txService.recoverDispatchAfterRestart(execution.getId());
            } catch (RuntimeException ex) {
                log.error("external_gate_dispatch_recovery_failed executionId={}", execution.getId(), ex);
                complete = false;
            }
        }
        recoveredInterruptedDispatches = complete;
        return complete;
    }

    private void dispatchOne(ExternalGateExecutionEntity execution) {
        RunEntity run = runRepository.findById(execution.getRunId()).orElse(null);
        if (run == null || run.getStatus().isTerminal()) {
            txService.markCancelled(execution.getId());
            return;
        }
        if (execution.getDispatchAttempts() >= properties.getMaxDispatchAttempts()) {
            resolutionService.technicalFailure(execution.getId(), "DISPATCH_EXHAUSTED",
                    "Trigger failed after " + execution.getDispatchAttempts() + " attempts");
            return;
        }
        RunExternalGateBindingEntity binding = bindingRepository.findById(execution.getBindingId()).orElse(null);
        if (binding == null) {
            resolutionService.technicalFailure(execution.getId(), "BINDING_MISSING",
                    "Run binding not found: " + execution.getBindingId());
            return;
        }
        ExternalGateProviderPort provider = providerRegistry.require(execution.getProviderType());
        ExternalGateProviderPort.ProviderConfig config;
        try {
            config = provider.parseAndValidate(binding.getConfigYaml());
        } catch (RuntimeException ex) {
            resolutionService.technicalFailure(execution.getId(), "CONFIG_INVALID", ex.getMessage());
            return;
        }
        String secret;
        ExternalGateCompletionMode completionMode = execution.getCompletionMode();
        try {
            var access = runtimeAccess.read(execution.getAdapterId(), completionMode);
            secret = access.secret();
            ExternalGateSettingsSnapshot.from(binding, access.adapter());
        } catch (RuntimeException ex) {
            String code = ex.getMessage() != null && ex.getMessage().contains(":")
                    ? ex.getMessage().split(":", 2)[0] : "CONFIG_INVALID";
            resolutionService.technicalFailure(execution.getId(), code, ex.getMessage());
            return;
        }
        String callbackUrl = completionMode == ExternalGateCompletionMode.CALLBACK
                ? execution.getCallbackUrl() : null;

        ExternalGateProviderPort.ExternalGateHttpRequest request;
        try {
            ExternalGateRequestParameters.validateCompletion(config, completionMode);
            request = provider.buildTriggerRequest(
                config,
                secret,
                new ExternalGateProviderPort.TriggerContext(
                        execution.getId(),
                        completionMode,
                        callbackUrl,
                        new ExternalGateProviderPort.RunContextParams(run.getId(), run.getWorkBranch(), Map.of()),
                        requestParameters.resolve(config, run, execution.getId(), callbackUrl)));
        } catch (RequestParameterException ex) {
            resolutionService.technicalFailure(execution.getId(), ex.code(), ex.getMessage());
            return;
        }

        // Crumb: авто-детект — один GET перед триггером, результат применяется к POST
        Optional<ExternalGateProviderPort.ExternalGateHttpRequest> crumbRequest =
                provider.buildCrumbRequest(config, secret);
        if (crumbRequest.isPresent()) {
            try {
                ExternalGateProviderPort.ExternalGateHttpResponse crumbResponse =
                        transport.execute(crumbRequest.get(), properties.getHttpTimeout());
                if (crumbResponse.statusCode() == 200) {
                    request = provider.applyCrumb(config, request, crumbResponse);
                }
            } catch (RequestParameterException ex) {
                resolutionService.technicalFailure(execution.getId(), ex.code(), ex.getMessage());
                return;
            } catch (RuntimeException ex) {
                log.info("external_gate_crumb_fetch_failed executionId={}: {}", execution.getId(), ex.getMessage());
            }
        }

        var journalRequest = ExternalGateRedactor.redactRequest(request);
        long started = System.nanoTime();
        if (!txService.beginDispatch(execution.getId())) {
            return;
        }
        try {
            ExternalGateProviderPort.ExternalGateHttpResponse response =
                    transport.execute(request, properties.getHttpTimeout());
            long durationMs = (System.nanoTime() - started) / 1_000_000;
            ExternalGateProviderPort.TriggerOutcome outcome =
                    provider.parseTriggerResponse(config, response);
            if (outcome.accepted()) {
                // Сначала фиксируем принятие: сбой журнала не должен оставлять execution
                // в DISPATCHING с неизвестной доставкой.
                Instant nextPollAt = completionMode == ExternalGateCompletionMode.POLLING
                        ? Instant.now().plus(ExternalGateProperties.POLL_INTERVAL)
                        : null;
                txService.triggerAccepted(execution.getId(), outcome.queueUrl(), nextPollAt);
                ExternalGateExchangeJournalHelper.appendTriggerQuietly(txService, execution, journalRequest, response,
                        "ACCEPTED", null, durationMs);
                recordCall(execution, run, true, "http_" + response.statusCode(), null);
            } else {
                ExternalGateExchangeJournalHelper.appendTriggerQuietly(txService, execution, journalRequest, response,
                        "ERROR", outcome.errorCode(), durationMs);
                if (response.statusCode() >= 500
                        || (response.statusCode() >= 200 && response.statusCode() < 300)) {
                    // POST мог создать job даже при 5xx или неполном успешном ответе.
                    txService.markDeliveryUnknown(execution.getId(), outcome.errorMessage());
                } else {
                    resolutionService.technicalFailure(execution.getId(),
                            outcome.errorCode(), outcome.errorMessage());
                    recordCall(execution, run, false, "http_" + response.statusCode(), outcome.errorMessage());
                }
            }
        } catch (ExternalHttpTransportPort.ExternalGateTransportException ex) {
            if (ex.isRequestPossiblySent()) {
                // Триггер мог дойти: повтор небезопасен (двойной запуск job), ждём deadline.
                // Сначала фиксируем DELIVERY_UNKNOWN; журнал ниже — best-effort.
                txService.markDeliveryUnknown(execution.getId(), ex.getMessage());
                ExternalGateExchangeJournalHelper.appendTriggerError(txService, execution, journalRequest,
                        ex.getMessage());
                recordCall(execution, run, false, "delivery_unknown", ex.getMessage());
            } else {
                try {
                    txService.appendExchange(new AppendExchangeRequest(
                            execution.getId(),
                            ru.hgd.sdlc.domain.externalgate.ExternalGateExchangeDirection.OUTBOUND,
                            "TRIGGER", null, journalRequest.method(), journalRequest.url(), journalRequest.headers(),
                            journalRequest.body(), null, null, ex.getMessage(), "ERROR",
                            "TRANSPORT_UNREACHABLE", null));
                } catch (RuntimeException journalFailure) {
                    log.warn("external_gate_trigger_journal_failed executionId={}", execution.getId(),
                            journalFailure);
                }
                recordCall(execution, run, false, "transport_error", ex.getMessage());
                txService.scheduleDispatchRetry(execution.getId(),
                        Instant.now().plus(properties.getDispatchRetryDelay()));
            }
        } catch (RuntimeException ex) {
            // После начала POST любой неожиданный сбой оставляет доставку неизвестной.
            txService.markDeliveryUnknown(execution.getId(), ex.getMessage() == null
                    ? ex.getClass().getSimpleName() : ex.getMessage());
            recordCall(execution, run, false, "delivery_unknown", ex.getMessage());
            throw ex;
        }
    }

    /** Отправка задания во внешний шлюз — событие журнала; имя адаптера без адреса и заголовков. */
    private void recordCall(ExternalGateExecutionEntity execution, RunEntity run,
                            boolean success, String status, String message) {
        if (integrationCalls != null) {
            integrationCalls.call("external_gate", execution.getAdapterId(), execution.getRunId(),
                    run == null ? null : run.getProjectId(), success, status, message);
        }
    }

    private String buildCallbackUrl(String providerType) {
        String base = properties.getPublicBaseUrl() == null ? "" : properties.getPublicBaseUrl().trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base + "/api/external-gates/callback/" + providerType;
    }

    /** URL generic-колбека: /api/external-gates/callback/{runId}/{gateId} — тот, что UI показывает на адаптере. */
    private String buildGenericCallbackUrl(ExternalGateExecutionEntity execution) {
        return ExternalGateCallbackUrl.forAttempt(
                properties.getPublicBaseUrl(), execution.getRunId(), execution.getId());
    }

    /** Малый helper для журналирования триггера, чтобы не раздувать dispatchOne. */
    static final class ExternalGateExchangeJournalHelper {
        private ExternalGateExchangeJournalHelper() {
        }

        /** Best-effort: сбой журнала не меняет исход dispatch-а. */
        static void appendTriggerQuietly(
                ExternalGateTxService txService,
                ExternalGateExecutionEntity execution,
                ExternalGateProviderPort.ExternalGateHttpRequest request,
                ExternalGateProviderPort.ExternalGateHttpResponse response,
                String observation,
                String errorCode,
                long durationMs
        ) {
            try {
            txService.appendExchange(new AppendExchangeRequest(
                    execution.getId(),
                    ru.hgd.sdlc.domain.externalgate.ExternalGateExchangeDirection.OUTBOUND,
                    "TRIGGER",
                    null,
                    request.method(),
                    request.url(),
                    request.headers(),
                    request.body(),
                    response.statusCode(),
                    response.headers(),
                    response.body(),
                    observation,
                    errorCode,
                    durationMs));
            } catch (RuntimeException journalEx) {
                log.warn("external_gate_trigger_journal_failed executionId={}", execution.getId(), journalEx);
            }
        }

        /**
         * Best-effort: DELIVERY_UNKNOWN уже зафиксирован до вызова, сбой записи журнала
         * только логируется и не выкидывает execution из обработанного состояния
         * (иначе dispatch-тик падал бы без журнала и без повторной фиксации).
         */
        static void appendTriggerError(
                ExternalGateTxService txService,
                ExternalGateExecutionEntity execution,
                ExternalGateProviderPort.ExternalGateHttpRequest request,
                String message
        ) {
            try {
                txService.appendExchange(new AppendExchangeRequest(
                        execution.getId(),
                        ru.hgd.sdlc.domain.externalgate.ExternalGateExchangeDirection.OUTBOUND,
                        "TRIGGER",
                        null,
                        request.method(),
                        request.url(),
                        request.headers(),
                        request.body(),
                        null,
                        null,
                        message,
                        "ERROR",
                        "DELIVERY_UNKNOWN",
                        null));
            } catch (RuntimeException journalEx) {
                log.warn("external_gate_trigger_journal_failed executionId={}", execution.getId(), journalEx);
            }
        }
    }
}
