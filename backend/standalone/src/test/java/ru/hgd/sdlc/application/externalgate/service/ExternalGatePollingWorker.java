package ru.hgd.sdlc.application.externalgate.service;

import org.springframework.context.annotation.Conditional;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.externalgate.config.ExternalGateProperties;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort;
import ru.hgd.sdlc.application.externalgate.port.ExternalHttpTransportPort;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalAdapterConfigRepository;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateExecutionRepository;
import ru.hgd.sdlc.application.externalgate.port.out.RunExternalGateBindingRepository;
import ru.hgd.sdlc.application.externalgate.port.out.SecretStorePort;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateExchangeJournal.AppendExchangeRequest;
import ru.hgd.sdlc.domain.externalgate.ExternalAdapterConfigEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExchangeEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExchangeDirection;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionStatus;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Polling worker + deadline-сканер. Поллинг работает только для POLLING-гейтов;
 * deadline-сканер — единственная защита callback-гейтов: именно он применяет
 * on_timeout. Здесь же закрываются гейты отменённых ранов (без возобновления Flow).
 */
@Conditional(WorkerExecutionMode.PreviousSchema.class)
@Service
public class ExternalGatePollingWorker {

    private static final Logger log = LoggerFactory.getLogger(ExternalGatePollingWorker.class);
    private static final List<ExternalGateExecutionStatus> ACTIVE_STATUSES = List.of(
            ExternalGateExecutionStatus.DISPATCH_PENDING,
            ExternalGateExecutionStatus.DISPATCHING,
            ExternalGateExecutionStatus.WAITING,
            ExternalGateExecutionStatus.DELIVERY_UNKNOWN);
    /** Живая резолюция укладывается в секунды (evidence-таймауты); старше — сирота после рестарта. */
    private static final java.time.Duration RESOLVING_GRACE = java.time.Duration.ofMinutes(5);
    private static final java.time.Duration TERMINAL_ORPHAN_GRACE = java.time.Duration.ofMinutes(2);
    private volatile boolean startupRecovered;

    private final ExternalGateExecutionRepository executionRepository;
    private final RunExternalGateBindingRepository bindingRepository;
    private final ExternalAdapterRuntimeAccess runtimeAccess;
    private final ExecutionRunRepository runRepository;
    private final ExternalGateProviderRegistry providerRegistry;
    private final ExternalHttpTransportPort transport;
    private final ExternalGateTxService txService;
    private final ExternalGateResolutionService resolutionService;
    private final ExternalGateProperties properties;

    public ExternalGatePollingWorker(
            ExternalGateExecutionRepository executionRepository,
            RunExternalGateBindingRepository bindingRepository,
            ExternalAdapterRuntimeAccess runtimeAccess,
            ExecutionRunRepository runRepository,
            ExternalGateProviderRegistry providerRegistry,
            ExternalHttpTransportPort transport,
            ExternalGateTxService txService,
            ExternalGateResolutionService resolutionService,
            ExternalGateProperties properties
    ) {
        this.executionRepository = executionRepository;
        this.bindingRepository = bindingRepository;
        this.runtimeAccess = runtimeAccess;
        this.runRepository = runRepository;
        this.providerRegistry = providerRegistry;
        this.transport = transport;
        this.txService = txService;
        this.resolutionService = resolutionService;
        this.properties = properties;
    }

    @Scheduled(fixedDelayString = "${runtime.external-gate.poll-interval-ms:5000}")
    public void tick() {
        if (!startupRecovered) return;
        // deadline-свип до опроса: в пределах тика просроченный гейт должен
        // уйти в on_timeout раньше, чем опрос увидит опоздавший результат
        validateCallbackTokens();
        sweepDeadlines();
        pollDue();
        sweepStuckResolving();
        sweepStuckTerminal();
        sweepRunsCancelled();
    }

    private void pollDue() {
        List<ExternalGateExecutionEntity> due = executionRepository.findDuePolls(Instant.now());
        for (ExternalGateExecutionEntity execution : due) {
            try {
                pollOne(execution);
            } catch (OptimisticLockingFailureException ex) {
                log.info("external_gate_poll_cas_conflict executionId={}", execution.getId());
            } catch (RuntimeException ex) {
                log.error("external_gate_poll_failed executionId={}", execution.getId(), ex);
            }
        }
    }

    /** Startup recovery of interrupted result processing. */
    public synchronized void recoverAfterRestart() {
        for (ExternalGateExecutionEntity execution :
                executionRepository.findByStatusIn(List.of(ExternalGateExecutionStatus.RESOLVING))) {
            try {
                txService.recoverStuckResolving(execution.getId(), "backend restarted during gate resolution");
            } catch (RuntimeException ex) {
                log.error("external_gate_resolving_recovery_failed executionId={}", execution.getId(), ex);
            }
        }
        for (ExternalGateExecutionEntity execution :
                executionRepository.findResolvedWithoutTransition(Instant.now())) {
            try {
                resolutionService.recoverOrphanedTerminal(execution.getId());
            } catch (RuntimeException ex) {
                log.error("external_gate_terminal_recovery_failed executionId={}", execution.getId(), ex);
            }
        }
        validateCallbackTokens();
        startupRecovered = true;
    }

    private void pollOne(ExternalGateExecutionEntity execution) {
        ExternalGateProviderPort provider = providerRegistry.require(execution.getProviderType());
        ExternalGateProviderPort.ProviderConfig config;
        int pollInterval;
        String secret;
        try {
            var binding = bindingRepository.findById(execution.getBindingId())
                    .orElseThrow(() -> new IllegalStateException("Binding not found: " + execution.getBindingId()));
            config = provider.parseAndValidate(binding.getConfigYaml());
            var access = runtimeAccess.read(execution.getAdapterId(), execution.getCompletionMode());
            secret = access.secret();
            pollInterval = ExternalGateSettingsSnapshot.pollSeconds(execution, binding, access.adapter());
        } catch (RuntimeException setupFailure) {
            // Пропавший секрет/битый конфиг — техническая ошибка гейта: без этого
            // опрос молча ретраился бы каждый тик до deadline (лог-шум и зависший ран)
            log.error("external_gate_poll_setup_failed executionId={}", execution.getId(), setupFailure);
            resolutionService.technicalFailure(execution.getId(),
                    setupFailure instanceof IllegalStateException
                            && setupFailure.getMessage() != null
                            && setupFailure.getMessage().startsWith("SECRET_UNAVAILABLE")
                            ? "SECRET_UNAVAILABLE" : "CONFIG_INVALID",
                    setupFailure.getMessage());
            return;
        }
        ExternalGateProviderPort.ExternalGateHttpRequest request = provider.buildPollRequest(
                config,
                new ExternalGateProviderPort.ProviderExecutionState(
                        execution.getExternalPhase(),
                        execution.getExternalLocator()),
                secret);
        try {
            ExternalGateProviderPort.ExternalGateHttpResponse response =
                    transport.execute(request, properties.getHttpTimeout());
            ExternalGateProviderPort.PollOutcome outcome;
            try {
                outcome = provider.parsePollResponse(config, response);
            } catch (ExternalGateProviderPort.ProtocolException ex) {
                if (ex.isRetryable()) {
                    reschedule(execution, pollInterval, 1);
                    return;
                }
                if ("LOCATOR_LOST".equals(ex.code())) {
                    // 404 queue item (гонка GC Jenkins): job мог уже выполняться —
                    // гасить нельзя, повторяем опрос с удвоенным интервалом
                    reschedule(execution, pollInterval, 2);
                    return;
                }
                journalPoll(execution, request, response, "ERROR", ex.code());
                resolutionService.technicalFailure(execution.getId(), ex.code(), ex.getMessage());
                return;
            }
            if (outcome instanceof ExternalGateProviderPort.PollPending pending) {
                journalPoll(execution, request, response, "PENDING", null);
                txService.recordPollPending(execution.getId(), pending.phase(), pending.locator(),
                        Instant.now().plusSeconds(pollInterval));
            } else if (outcome instanceof ExternalGateProviderPort.PollTerminal terminal) {
                ExternalGateExchangeEntity exchange = journalPoll(execution, request, response, "TERMINAL", null);
                resolutionService.resolveTerminal(execution.getId(), terminal.terminal(), "POLL",
                        exchange == null ? null : exchange.getId());
            }
        } catch (ExternalHttpTransportPort.ExternalGateTransportException ex) {
            log.warn("external_gate_poll_transport_failed executionId={}: {}",
                    execution.getId(), ex.getMessage());
            reschedule(execution, pollInterval, 1);
        }
    }

    private void reschedule(
            ExternalGateExecutionEntity execution,
            int pollIntervalSeconds,
            int multiplier
    ) {
        try {
            txService.recordPollPending(execution.getId(), execution.getExternalPhase(), null,
                    Instant.now().plusSeconds((long) pollIntervalSeconds * multiplier));
        } catch (RuntimeException ex) {
            log.warn("external_gate_reschedule_failed executionId={}", execution.getId());
        }
    }

    private ExternalGateExchangeEntity journalPoll(
            ExternalGateExecutionEntity execution,
            ExternalGateProviderPort.ExternalGateHttpRequest request,
            ExternalGateProviderPort.ExternalGateHttpResponse response,
            String observation,
            String errorCode
    ) {
        try {
            return txService.appendExchange(new AppendExchangeRequest(
                    execution.getId(),
                    ExternalGateExchangeDirection.OUTBOUND,
                    "QUEUE".equals(execution.getExternalPhase()) ? "QUEUE_POLL" : "BUILD_POLL",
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
                    null));
        } catch (RuntimeException ex) {
            log.warn("external_gate_journal_failed executionId={}", execution.getId());
            return null;
        }
    }

    /** Deadline-сканер: единая точка on_timeout для POLLING и CALLBACK режимов. */
    private void sweepDeadlines() {
        List<ExternalGateExecutionEntity> expired =
                executionRepository.findExpired(ACTIVE_STATUSES, Instant.now());
        for (ExternalGateExecutionEntity execution : expired) {
            try {
                resolutionService.applyTimeout(execution.getId());
            } catch (OptimisticLockingFailureException ex) {
                log.info("external_gate_timeout_cas_conflict executionId={}", execution.getId());
            } catch (RuntimeException ex) {
                log.error("external_gate_timeout_failed executionId={}", execution.getId(), ex);
            }
        }
    }

    /**
     * Осиротевшие RESOLVING-claim: процесс умер между claim и завершением
     * (рестарт во время evidence-сбора). Без возврата такой гейт не подобрал бы
     * ни deadline-сканер, ни claim — ран висел бы в WAITING_EXTERNAL_GATE вечно.
     */
    private void sweepStuckResolving() {
        List<ExternalGateExecutionEntity> stuck = executionRepository.findStuckResolving(
                Instant.now().minus(RESOLVING_GRACE));
        for (ExternalGateExecutionEntity execution : stuck) {
            try {
                txService.recoverStuckResolving(execution.getId(), "resolving claim stuck over grace");
            } catch (RuntimeException ex) {
                log.warn("external_gate_resolving_recovery_failed executionId={}", execution.getId(), ex);
            }
        }
    }

    /**
     * P0/P1: терминальный гейт (RESOLVED/TIMED_OUT/FAILED), чей ран застрял в
     * WAITING_EXTERNAL_GATE (процесс умер между транзакцией статуса гейта и
     * транзакцией перехода рана: applyTimeout/technicalFailure/resolveTerminal
     * пишут их отдельными REQUIRES_NEW). Grace 2 минуты — заведомо больше окна
     * коммитов живого резолвера. Репозиторий подаёт только ПОСЛЕДНЮЮ попытку
     * рана: терминальные гейты прошлых попыток/узлов игнорируются, иначе recovery
     * терминировал бы здоровый ран, ждущий живой гейт.
     */
    private void sweepStuckTerminal() {
        List<ExternalGateExecutionEntity> stuck = executionRepository.findResolvedWithoutTransition(
                Instant.now().minus(TERMINAL_ORPHAN_GRACE));
        for (ExternalGateExecutionEntity execution : stuck) {
            try {
                resolutionService.recoverOrphanedTerminal(execution.getId());
            } catch (RuntimeException ex) {
                log.warn("external_gate_terminal_orphan_recovery_failed executionId={}", execution.getId(), ex);
            }
        }
    }

    /**
     * Гейты ранов, ушедших в терминал (например, CANCELLED), закрываются молча:
     * cancelRun уже погасил node execution, здесь гасим execution гейта.
     */
    private void sweepRunsCancelled() {
        List<ExternalGateExecutionEntity> active =
                executionRepository.findByStatusIn(ACTIVE_STATUSES);
        for (ExternalGateExecutionEntity execution : active) {
            Optional<ru.hgd.sdlc.domain.execution.RunEntity> run =
                    runRepository.findById(execution.getRunId());
            if (run.isPresent() && run.get().getStatus().isTerminal()) {
                try {
                    txService.markCancelled(execution.getId());
                } catch (RuntimeException ex) {
                    log.warn("external_gate_cancel_sweep_failed executionId={}", execution.getId());
                }
            }
        }
    }

    /**
     * P2: отмена рана гасит и внешнюю job (best-effort). Неудача /stop не мешает
     * отмене: job могла уже завершиться, Jenkins может быть недоступен —
     * внешний сайд-эффект останется, но состояние рана консистентно.
     */
    private void bestEffortCancelExternalJob(ExternalGateExecutionEntity execution) {
        try {
            if (execution.getExternalLocator() == null || execution.getExternalLocator().isBlank()) {
                return;
            }
            var provider = providerRegistry.require(execution.getProviderType());
            var config = provider.parseAndValidate(bindingRepository
                    .findById(execution.getBindingId())
                    .orElseThrow(() -> new IllegalStateException("Binding not found: " + execution.getBindingId()))
                    .getConfigYaml());
            var request = provider.buildCancelRequest(
                    config,
                    new ExternalGateProviderPort.ProviderExecutionState(
                            execution.getExternalPhase(), execution.getExternalLocator()),
                    runtimeAccess.read(execution.getAdapterId(), execution.getCompletionMode()).secret());
            if (request.isPresent()) {
                transport.execute(request.get(), properties.getHttpTimeout());
            }
        } catch (RuntimeException ex) {
            log.info("external_gate_cancel_job_best_effort_failed executionId={}", execution.getId(), ex);
        }
    }

    private void validateCallbackTokens() {
        for (var execution : executionRepository.findByStatusIn(ACTIVE_STATUSES)) {
            if (execution.getCompletionMode() != ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode.CALLBACK) continue;
            try {
                runtimeAccess.validateCallbackToken(execution.getAdapterId(), execution.getCompletionMode());
            } catch (RuntimeException ex) {
                resolutionService.technicalFailure(execution.getId(), "CALLBACK_TOKEN_MISSING", ex.getMessage());
            }
        }
    }
}
