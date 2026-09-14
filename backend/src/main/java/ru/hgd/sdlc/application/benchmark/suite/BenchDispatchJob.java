package ru.hgd.sdlc.application.benchmark.suite;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.benchmark.BenchTaskService;
import ru.hgd.sdlc.application.benchmark.port.out.BenchSuiteRepository;
import ru.hgd.sdlc.application.execution.command.ApproveGateCommand;
import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.application.execution.command.UserFilePayload;
import ru.hgd.sdlc.application.execution.port.in.ExecutionApproveUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionCancelUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionStartUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.project.port.out.ProjectRepositoryRefRepository;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.domain.benchmark.BenchCellEntity;
import ru.hgd.sdlc.domain.benchmark.BenchCellStatus;
import ru.hgd.sdlc.domain.benchmark.BenchGatesMode;
import ru.hgd.sdlc.domain.benchmark.BenchSuiteEntity;
import ru.hgd.sdlc.domain.benchmark.BenchSuiteStatus;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.ProjectRepositoryEntity;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Диспетчер клеток: crash-рекавери, повторный dispatch застрявших CREATED-ранов,
 * авто-аппрув гейтов (gates=AUTO_APPROVE, системный актор benchmark-system),
 * подача PENDING-клеток (tx1 CAS PENDING→RUNNING → канонический createRun(user=null,
 * launchSource=BENCHMARK) → tx2 CAS-линк → старт с base_pin; in-flight ≤
 * {@code bench.max-in-flight}, глобально на JVM), судьба сюита (терминальность /
 * фатальный ресурсный сбой → FAILED).
 */
@Service
public class BenchDispatchJob {

    public static final String ERROR_GATE_AUTO_APPROVE_FAILED = "gate_auto_approve_failed";
    public static final String ERROR_SUITE_FAILED = "suite_failed";
    public static final String ERROR_PLANNING = "planning_error";
    /** Фатальные ресурсные коды: планирование новых клеток остановлено, сюит FAILED. */
    public static final Set<String> FATAL_RESOURCE_ERROR_CODES =
            Set.of("BUDGET_EXCEEDED", "WORKSPACE_CLEARED_BEFORE_COLLECTION");

    public static final int DEFAULT_MAX_IN_FLIGHT = 4;

    private static final Logger log = LoggerFactory.getLogger(BenchDispatchJob.class);

    private static final String AI_SESSION_MODE_ISOLATED = "isolated_attempt_sessions";
    private static final String PUBLISH_MODE_LOCAL = "local";
    private static final String GATE_MODE_REQUIRE_ALL = "require_all_gates";

    private final BenchSuiteRepository suiteRepository;
    private final ExecutionRunRepository runRepository;
    private final BenchRunLauncher runLauncher;
    private final ExecutionStartUseCase executionStartUseCase;
    private final ExecutionCancelUseCase executionCancelUseCase;
    private final ProjectRepositoryRefRepository projectRepositoryRefRepository;
    private final ExecutionApproveUseCase approveUseCase;
    private final ExecutionGateInstanceRepository gateInstanceRepository;
    private final BenchSuiteService suiteService;
    private final ClockPort clockPort;
    private final TransactionTemplate transactionTemplate;
    private final int maxInFlight;
    private final long dispatchIntervalMs;

    public BenchDispatchJob(
            BenchSuiteRepository suiteRepository,
            ExecutionRunRepository runRepository,
            BenchRunLauncher runLauncher,
            ExecutionStartUseCase executionStartUseCase,
            ExecutionCancelUseCase executionCancelUseCase,
            ProjectRepositoryRefRepository projectRepositoryRefRepository,
            ExecutionApproveUseCase approveUseCase,
            ExecutionGateInstanceRepository gateInstanceRepository,
            BenchSuiteService suiteService,
            ClockPort clockPort,
            TransactionTemplate transactionTemplate,
            @Value("${bench.scheduler.dispatch-interval-ms:30000}") long dispatchIntervalMs,
            @Value("${bench.max-in-flight:4}") int maxInFlight
    ) {
        this.suiteRepository = suiteRepository;
        this.runRepository = runRepository;
        this.runLauncher = runLauncher;
        this.executionStartUseCase = executionStartUseCase;
        this.executionCancelUseCase = executionCancelUseCase;
        this.projectRepositoryRefRepository = projectRepositoryRefRepository;
        this.approveUseCase = approveUseCase;
        this.gateInstanceRepository = gateInstanceRepository;
        this.suiteService = suiteService;
        this.clockPort = clockPort;
        this.transactionTemplate = transactionTemplate;
        this.dispatchIntervalMs = dispatchIntervalMs;
        this.maxInFlight = maxInFlight;
    }

    @Scheduled(
            fixedDelayString = "${bench.scheduler.dispatch-interval-ms:30000}",
            initialDelayString = "${bench.scheduler.dispatch-initial-delay-ms:15000}"
    )
    public void dispatchBenchCells() {
        for (BenchSuiteEntity suite : suiteRepository.findSuites(BenchSuiteStatus.RUNNING, null)) {
            tickSuiteSafely(suite);
        }
    }

    private void tickSuiteSafely(BenchSuiteEntity suite) {
        try {
            tickSuite(suite);
        } catch (OptimisticLockingFailureException ex) {
            log.warn("bench_tick_lock_conflict suite_id={}", suite.getId());
        } catch (RuntimeException ex) {
            log.error("bench_tick_failed suite_id={}", suite.getId(), ex);
        }
    }

    private void tickSuite(BenchSuiteEntity suite) {
        // тику хватает мета-полей; байты вложений гидратируются только при подаче клетки
        BenchSuiteConfig config = BenchSuiteConfig.readMetaQuietly(suite.getConfigJson());
        if (config == null) {
            log.warn("bench_suite_config_unreadable suite_id={}", suite.getId());
            return;
        }
        List<BenchCellEntity> cells = suiteRepository.findCellsBySuiteId(suite.getId());
        // фатальный ресурсный сбой останавливает планирование до подачи новых клеток
        if (stopOnFatalResourceError(suite.getId(), cells)) {
            return;
        }
        recoverCrashedCells(suite, cells, config);
        redispatchStuckCreatedRuns(cells, config);
        autoApproveGates(suite, cells);
        submitPendingCells(suite, cells, config);
        suiteService.advanceSuite(suite.getId());
    }

    private boolean stopOnFatalResourceError(UUID suiteId, List<BenchCellEntity> cells) {
        if (!hasFatalResourceError(cells)) {
            return false;
        }
        failSuiteForFatalResource(suiteId);
        return true;
    }

    // только «свежий» сбой: фатальный код на ещё не закрытой клетке; исторические
    // FAILED-клетки прошлой жизни сьюта (до rerun-ревайва) подачу PENDING не глушат
    private boolean hasFatalResourceError(List<BenchCellEntity> cells) {
        return cells.stream().anyMatch(cell -> cell.getErrorCode() != null
                && !cell.getStatus().isTerminal()
                && FATAL_RESOURCE_ERROR_CODES.contains(cell.getErrorCode()));
    }

    /**
     * Crash-окно: клетка RUNNING без рана (крах между createRun и линком) — ран создаётся заново
     * на том же детерминированном workBranch; осиротевший CREATED-ран не толкался и ветку на remote не занял.
     */
    private void recoverCrashedCells(BenchSuiteEntity suite, List<BenchCellEntity> cells, BenchSuiteConfig config) {
        for (BenchCellEntity cell : cells) {
            if (cell.getStatus() == BenchCellStatus.RUNNING && cell.getRunId() == null) {
                createAndLinkRun(suite, cell, config);
            }
        }
    }

    // платформа глотает ошибки dispatchStartRun (log.error в taskExecutor) — детекция:
    // ран в CREATED дольше 2 тиков → повторный старт (startRun идемпотентен, base_pin one-shot)
    private void redispatchStuckCreatedRuns(List<BenchCellEntity> cells, BenchSuiteConfig config) {
        Instant stuckBefore = clockPort.now().minusMillis(2L * dispatchIntervalMs);
        for (BenchCellEntity cell : cells) {
            if (cell.getStatus() != BenchCellStatus.RUNNING || cell.getRunId() == null) {
                continue;
            }
            RunEntity run = runRepository.findById(cell.getRunId()).orElse(null);
            if (run == null || run.getStatus() != RunStatus.CREATED
                    || run.getCreatedAt() == null || run.getCreatedAt().isAfter(stuckBefore)) {
                continue;
            }
            log.warn("bench_created_run_redispatch run_id={} cell_id={}", run.getId(), cell.getId());
            runLauncher.startWithBasePin(run.getId(), baseSha(cell, config));
        }
    }

    private void autoApproveGates(BenchSuiteEntity suite, List<BenchCellEntity> cells) {
        if (suite.getGates() != BenchGatesMode.AUTO_APPROVE) {
            return;
        }
        Map<UUID, BenchCellEntity> cellByRunId = new LinkedHashMap<>();
        for (BenchCellEntity cell : cells) {
            if (cell.getRunId() != null) {
                cellByRunId.putIfAbsent(cell.getRunId(), cell);
            }
        }
        if (cellByRunId.isEmpty()) {
            return;
        }
        for (GateInstanceEntity gate : gateInstanceRepository
                .findByRunIdInOrderByOpenedAtDesc(List.copyOf(cellByRunId.keySet()))) {
            BenchCellEntity cell = cellByRunId.get(gate.getRunId());
            // human_input при AUTO_APPROVE исключён валидацией старта; если всё же дошёл
            // (гейт открылся до валидации/расхождение данных) — детерминированный тупик, фейлим
            if (gate.getGateKind() == GateKind.HUMAN_INPUT) {
                log.warn("bench_gate_unexpected_human_input gate_id={} run_id={}", gate.getId(), gate.getRunId());
                failCellAndStopRun(cell, ERROR_GATE_AUTO_APPROVE_FAILED);
                continue;
            }
            if (gate.getGateKind() != GateKind.HUMAN_APPROVAL) {
                continue;
            }
            if (gate.getStatus() == GateStatus.FAILED_VALIDATION) {
                // аппруву не подлежит — детерминированный тупик клетки
                failCellAndStopRun(cell, ERROR_GATE_AUTO_APPROVE_FAILED);
                continue;
            }
            if (gate.getStatus() != GateStatus.AWAITING_DECISION) {
                continue;
            }
            try {
                approveUseCase.approveGate(
                        gate.getId(),
                        new ApproveGateCommand(gate.getResourceVersion(), "bench gates=auto_approve", List.of()),
                        BenchGatePolicyService.benchmarkSystemUser());
                approveUseCase.dispatchProcessRunStep(gate.getRunId());
            } catch (ConflictException ex) {
                // гейт закрыт гонкой — skip; ран с очищенным воркспейсом закроет финализатор
                log.warn("bench_gate_auto_approve_race gate_id={} run_id={} error={}",
                        gate.getId(), gate.getRunId(), ex.getMessage());
            } catch (RuntimeException ex) {
                if (gateResolvedConcurrently(gate.getId())) {
                    log.warn("bench_gate_auto_approve_race gate_id={} run_id={} error={}",
                            gate.getId(), gate.getRunId(), ex.getMessage());
                } else {
                    log.warn("bench_gate_auto_approve_failed gate_id={} run_id={} reason={}",
                            gate.getId(), gate.getRunId(), ex.getMessage());
                    failCellAndStopRun(cell, ERROR_GATE_AUTO_APPROVE_FAILED);
                }
            }
        }
    }

    private boolean gateResolvedConcurrently(UUID gateId) {
        return gateInstanceRepository.findById(gateId)
                .map(gate -> gate.getStatus() != GateStatus.AWAITING_DECISION)
                .orElse(true);
    }

    private void submitPendingCells(BenchSuiteEntity suite, List<BenchCellEntity> cells, BenchSuiteConfig config) {
        for (BenchCellEntity cell : cells) {
            if (cell.getStatus() != BenchCellStatus.PENDING) {
                continue;
            }
            if (inFlight() >= maxInFlight) {
                return;
            }
            // CAS взятия: 0 строк = взята/отменена параллельно
            Integer taken = transactionTemplate.execute(status -> suiteRepository.casMarkCellRunning(cell.getId()));
            if (taken == null || taken == 0) {
                continue;
            }
            createAndLinkRun(suite, cell, config);
        }
    }

    private void createAndLinkRun(BenchSuiteEntity suite, BenchCellEntity cell, BenchSuiteConfig config) {
        RunEntity run;
        try {
            run = executionStartUseCase.createRun(cellRunCommand(suite, cell, config), null);
        } catch (RuntimeException ex) {
            log.warn("bench_cell_planning_failed cell_id={} error={}", cell.getId(), ex.getMessage());
            markFailedQuietly(cell.getId(), ERROR_PLANNING);
            return;
        }
        Integer linked = transactionTemplate.execute(status -> suiteRepository.casLinkCellRun(cell.getId(), run.getId()));
        if (linked == null || linked == 0) {
            // клетка отменена/перелинкована между tx1 и tx2 — ран-сирота не нужен
            cancelQuietly(run.getId());
            return;
        }
        runLauncher.startWithBasePin(run.getId(), baseSha(cell, config));
    }

    private CreateRunCommand cellRunCommand(BenchSuiteEntity suite, BenchCellEntity cell, BenchSuiteConfig config) {
        BenchSuiteConfig.TaskSnapshot task = config.taskOf(cell.getTaskId());
        BenchSuiteConfig.Variant variant = config.variantOf(cell.getVariantKey());
        if (task == null || variant == null) {
            throw new ValidationException("bench cell has no frozen task/variant snapshot: " + cell.getId());
        }
        String alias = requireSingleMainAlias(suite.getProjectId());
        List<UserFilePayload> userFiles = candidateUserFiles(suite, cell.getTaskId(), task);
        return new CreateRunCommand(
                suite.getProjectId(),
                task.baseRef(),
                variant.flowCanonicalName(),
                task.instruction(),
                RunLaunchSource.BENCHMARK.apiValue(),
                AI_SESSION_MODE_ISOLATED,
                PUBLISH_MODE_LOCAL,
                GATE_MODE_REQUIRE_ALL,
                BenchWorkBranches.cellWorkBranch(suite.getId(), cell.getId(), cell.getAttempt()),
                null,
                Map.of(),
                List.of(),
                false,
                null,
                null,
                List.of(alias),
                Map.of(),
                alias,
                Map.of(alias, task.baseRef()),
                variant.model(),
                false,
                List.of(),
                userFiles);
    }

    /**
     * Пак кандидата: байты вложений — из таблицы (один запрос по suite_id+task_id),
     * строки эталона (имена с префиксом reference/) вырезаны; legacy-сьюты до выноса
     * байтов из config_json читаются полным парсом конфига (фильтр тот же).
     */
    private List<UserFilePayload> candidateUserFiles(
            BenchSuiteEntity suite, UUID taskId, BenchSuiteConfig.TaskSnapshot task) {
        if (task.attachments() == null || task.attachments().isEmpty()) {
            return List.of();
        }
        List<BenchSuiteConfig.Attachment> attachments;
        List<BenchSuiteRepository.SuiteTaskAttachment> rows =
                suiteRepository.findSuiteTaskAttachments(suite.getId(), taskId);
        if (rows.isEmpty()) {
            BenchSuiteConfig full = BenchSuiteConfig.readQuietly(suite.getConfigJson());
            BenchSuiteConfig.TaskSnapshot fullTask = full == null ? null : full.taskOf(taskId);
            attachments = fullTask == null || fullTask.attachments() == null
                    ? List.of()
                    : fullTask.attachments();
        } else {
            attachments = rows.stream()
                    .map(row -> new BenchSuiteConfig.Attachment(row.fileName(), row.contentBase64()))
                    .toList();
        }
        return attachments.stream()
                .filter(attachment -> !attachment.name().startsWith(BenchTaskService.REFERENCE_PREFIX))
                .map(attachment -> new UserFilePayload(attachment.name(), attachment.contentBase64()))
                .toList();
    }

    // инвариант primary-репо alias=main: run-workspace материализует primary в <workspace>/main
    private String requireSingleMainAlias(UUID projectId) {
        List<ProjectRepositoryEntity> repositories =
                projectRepositoryRefRepository.findByProjectIdOrderByAliasAsc(projectId);
        if (repositories.size() != 1
                || !RunWorkspacePaths.PRIMARY_REPOSITORY_SLUG.equals(repositories.getFirst().getAlias())) {
            throw new ValidationException("bench suite requires a single-repository project with alias 'main': "
                    + projectId + " (repositories found: " + repositories.size() + ")");
        }
        return repositories.getFirst().getAlias();
    }

    private void cancelQuietly(UUID runId) {
        try {
            executionCancelUseCase.cancelRun(runId, null);
        } catch (RuntimeException ex) {
            log.warn("bench_orphan_run_cancel_failed run_id={} error={}", runId, ex.getMessage());
        }
    }

    private static String baseSha(BenchCellEntity cell, BenchSuiteConfig config) {
        BenchSuiteConfig.TaskSnapshot task = config == null ? null : config.taskOf(cell.getTaskId());
        return TextUtil.trimToNull(task == null ? null : task.baseSha());
    }

    // глобально на JVM: активные клетки всех сюитов (обратное давление — ACP-слоты)
    private long inFlight() {
        return suiteRepository
                .findCellsByStatusIn(List.of(BenchCellStatus.RUNNING, BenchCellStatus.EVALUATING))
                .size();
    }

    /** Терминальность/фатальный сбой — точка входа для внешних тиков (финализатор и т.п.). */
    public void advanceSuiteFate(UUID suiteId) {
        advanceSuiteFate(suiteId, false);
    }

    /** fatalResourceError=true — финализатор только что закрыл клетку фатальным ресурсным сбоем. */
    public void advanceSuiteFate(UUID suiteId, boolean fatalResourceError) {
        List<BenchCellEntity> cells = suiteRepository.findCellsBySuiteId(suiteId);
        if (cells.isEmpty()) {
            return;
        }
        if (fatalResourceError || hasFatalResourceError(cells)) {
            failSuiteForFatalResource(suiteId);
            return;
        }
        suiteService.advanceSuite(suiteId);
    }

    /**
     * Одна tx под пессимистичным локом сьюта (тот же, что rerunInTx/advanceSuite):
     * skip PENDING + переход FAILED атомарны — реран из окна либо честно съеден
     * teardown-wins (клетка SKIPPED, сьют FAILED), либо видит FAILED и реопенит сьют;
     * зомби-PENDING на терминальном сьюте невозможен.
     */
    private void failSuiteForFatalResource(UUID suiteId) {
        try {
            transactionTemplate.executeWithoutResult(status -> {
                BenchSuiteEntity suite = suiteRepository.findSuiteByIdForUpdate(suiteId).orElse(null);
                if (suite == null || suite.getStatus() != BenchSuiteStatus.RUNNING) {
                    return;
                }
                suiteRepository.casSkipPendingCells(suiteId, ERROR_SUITE_FAILED);
                suite.setStatus(BenchSuiteStatus.FAILED);
                suiteRepository.saveSuite(suite);
            });
        } catch (OptimisticLockingFailureException ex) {
            log.warn("bench_suite_fate_conflict suite_id={}", suiteId);
        }
    }

    // ── tx-хелпер клетки: гард → мутация → save ──────────────────────────────

    private void markFailedQuietly(UUID cellId, String errorCode) {
        try {
            transactionTemplate.executeWithoutResult(status -> {
                BenchCellEntity fresh = suiteRepository.findCellById(cellId).orElse(null);
                if (fresh == null || fresh.getStatus() != BenchCellStatus.RUNNING) {
                    return;
                }
                fresh.setStatus(BenchCellStatus.FAILED);
                fresh.setErrorCode(errorCode);
                suiteRepository.saveCell(fresh);
            });
        } catch (OptimisticLockingFailureException ex) {
            log.warn("bench_cell_fail_mark_conflict cell_id={}", cellId);
        }
    }

    /** Клетка фейлится из-за гейта — ран больше не дождётся решения, гасим и его. */
    private void failCellAndStopRun(BenchCellEntity cell, String errorCode) {
        if (cell == null) {
            return;
        }
        markFailedQuietly(cell.getId(), errorCode);
        if (cell.getRunId() != null) {
            cancelQuietly(cell.getRunId());
        }
    }
}
