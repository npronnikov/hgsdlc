package ru.hgd.sdlc.application.externalgate.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.externalgate.config.ExternalGateProperties;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort;
import ru.hgd.sdlc.application.externalgate.model.RequestParameterException;
import ru.hgd.sdlc.application.externalgate.port.ExternalHttpTransportPort;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalAdapterConfigRepository;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateExecutionRepository;
import ru.hgd.sdlc.application.externalgate.port.out.RunExternalGateBindingRepository;
import ru.hgd.sdlc.application.externalgate.port.out.SecretStorePort;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalAdapterConfigEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionStatus;
import ru.hgd.sdlc.domain.externalgate.RunExternalGateBindingEntity;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Dispatch worker: lease-free claim (single-JVM платформа, CAS через @Version),
 * построение trigger-запроса с контекстом рана, журнал TRIGGER, классификация
 * ошибок (сеть до отправки vs AUTH/CONFIG vs DELIVERY_UNKNOWN).
 */
@Service
public class ExternalGateDispatchWorker {

    private static final Logger log = LoggerFactory.getLogger(ExternalGateDispatchWorker.class);
    private static final int BATCH = 10;
    private volatile boolean recoveredInterruptedDispatches;

    private final ExternalGateExecutionRepository executionRepository;
    private final RunExternalGateBindingRepository bindingRepository;
    private final ExternalAdapterConfigRepository adapterConfigRepository;
    private final SecretStorePort secretStore;
    private final ExternalGateProviderRegistry providerRegistry;
    private final ExternalHttpTransportPort transport;
    private final ExternalGateTxService txService;
    private final ExternalGateResolutionService resolutionService;
    private final ExecutionRunRepository runRepository;
    private final RunRepositoryRepository runRepoRepository;
    private final ExternalGateProperties properties;
    private final ExternalGateRequestParameterService requestParameters;

    public ExternalGateDispatchWorker(
            ExternalGateExecutionRepository executionRepository,
            RunExternalGateBindingRepository bindingRepository,
            ExternalAdapterConfigRepository adapterConfigRepository,
            SecretStorePort secretStore,
            ExternalGateProviderRegistry providerRegistry,
            ExternalHttpTransportPort transport,
            ExternalGateTxService txService,
            ExternalGateResolutionService resolutionService,
            ExecutionRunRepository runRepository,
            RunRepositoryRepository runRepoRepository,
            ExternalGateProperties properties,
            ExternalGateRequestParameterService requestParameters
    ) {
        this.executionRepository = executionRepository;
        this.bindingRepository = bindingRepository;
        this.adapterConfigRepository = adapterConfigRepository;
        this.secretStore = secretStore;
        this.providerRegistry = providerRegistry;
        this.transport = transport;
        this.txService = txService;
        this.resolutionService = resolutionService;
        this.runRepository = runRepository;
        this.runRepoRepository = runRepoRepository;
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
        ExternalAdapterConfigEntity adapter = adapterConfigRepository.findById(execution.getAdapterId())
                .orElse(null);
        if (adapter == null) {
            resolutionService.technicalFailure(execution.getId(), "EXTERNAL_ADAPTER_MISSING",
                    "Adapter config not found: " + execution.getAdapterId());
            return;
        }
        String secret;
        try {
            secret = resolveSecret(adapter);
        } catch (RuntimeException ex) {
            // Секрет недоступен — техническая ошибка, а не retry: иначе execution
            // клеймился бы каждые 5с без инкремента попыток до самого deadline
            log.error("external_gate_dispatch_secret_failed executionId={}", execution.getId(), ex);
            resolutionService.technicalFailure(execution.getId(), "SECRET_UNAVAILABLE", ex.getMessage());
            return;
        }

        ExternalGateCompletionMode completionMode = adapter.getCompletionMode();
        // Двойной контракт: generic /callback/{runId}/{gateId} (шарится в UI
        // адаптера) и провайдеро-специфичный /callback/{providerType}.
        // Callback-токен хранится во внешней job; outbound trigger передаёт только URL и gate ID.
        String callbackUrl = completionMode == ExternalGateCompletionMode.CALLBACK
                ? buildGenericCallbackUrl(execution)
                : null;

        ExternalGateProviderPort.ExternalGateHttpRequest request;
        try {
            request = provider.buildTriggerRequest(
                config,
                secret,
                new ExternalGateProviderPort.TriggerContext(
                        execution.getId(),
                        completionMode,
                        callbackUrl,
                        runContextParams(run), requestParameters.resolve(config, run)));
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
                        ? Instant.now().plusSeconds(adapter.getPollIntervalSeconds())
                        : null;
                txService.triggerAccepted(execution.getId(), outcome.queueUrl(), nextPollAt);
                ExternalGateExchangeJournalHelper.appendTriggerQuietly(txService, execution, journalRequest, response,
                        "ACCEPTED", null, durationMs);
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
                }
            }
        } catch (ExternalHttpTransportPort.ExternalGateTransportException ex) {
            if (ex.isRequestPossiblySent()) {
                // Триггер мог дойти: повтор небезопасен (двойной запуск job), ждём deadline.
                // Сначала фиксируем DELIVERY_UNKNOWN; журнал ниже — best-effort.
                txService.markDeliveryUnknown(execution.getId(), ex.getMessage());
                ExternalGateExchangeJournalHelper.appendTriggerError(txService, execution, journalRequest,
                        ex.getMessage());
            } else {
                try {
                    txService.appendExchange(new ExternalGateTxService.AppendExchangeRequest(
                            execution.getId(),
                            ru.hgd.sdlc.domain.externalgate.ExternalGateExchangeDirection.OUTBOUND,
                            "TRIGGER", null, journalRequest.method(), journalRequest.url(), journalRequest.headers(),
                            journalRequest.body(), null, null, ex.getMessage(), "ERROR",
                            "TRANSPORT_UNREACHABLE", null));
                } catch (RuntimeException journalFailure) {
                    log.warn("external_gate_trigger_journal_failed executionId={}", execution.getId(),
                            journalFailure);
                }
                txService.scheduleDispatchRetry(execution.getId(),
                        Instant.now().plus(properties.getDispatchRetryDelay()));
            }
        } catch (RuntimeException ex) {
            // После начала POST любой неожиданный сбой оставляет доставку неизвестной.
            txService.markDeliveryUnknown(execution.getId(), ex.getMessage() == null
                    ? ex.getClass().getSimpleName() : ex.getMessage());
            throw ex;
        }
    }

    /** Контекст рана в параметрах триггера: внешняя система проверяет изменения этого рана. */
    private ExternalGateProviderPort.RunContextParams runContextParams(RunEntity run) {
        Map<String, String> repoBranches = new LinkedHashMap<>();
        try {
            List<RunRepositoryEntity> repos = runRepoRepository.findByRunIdOrderBySelectionOrderAscAliasAsc(run.getId());
            repoBranches = repos.stream()
                    .collect(Collectors.toMap(
                            RunRepositoryEntity::getAlias,
                            repo -> repo.getWorkBranch() == null ? "" : repo.getWorkBranch(),
                            (left, right) -> right,
                            LinkedHashMap::new));
        } catch (RuntimeException ex) {
            log.warn("external_gate_repo_branches_unavailable runId={}", run.getId());
        }
        String workBranch = run.getWorkBranch() == null ? "main" : run.getWorkBranch();
        return new ExternalGateProviderPort.RunContextParams(run.getId(), workBranch, repoBranches);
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
        return ExternalGateTxService.genericCallbackUrl(
                properties.getPublicBaseUrl(), execution.getRunId(), execution.getId());
    }

    private String resolveSecret(ExternalAdapterConfigEntity adapter) {
        try {
            return new String(secretStore.resolve(adapter.getSecretRef()), StandardCharsets.UTF_8);
        } catch (RuntimeException ex) {
            throw new IllegalStateException("SECRET_UNAVAILABLE: " + ex.getMessage(), ex);
        }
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
            txService.appendExchange(new ExternalGateTxService.AppendExchangeRequest(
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
                txService.appendExchange(new ExternalGateTxService.AppendExchangeRequest(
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
