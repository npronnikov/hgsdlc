package ru.hgd.sdlc.application.benchmark.suite;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.benchmark.eval.BenchJudgeService;
import ru.hgd.sdlc.application.benchmark.port.out.BenchSuiteRepository;
import ru.hgd.sdlc.application.execution.port.in.ExecutionCancelUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.domain.benchmark.BenchCellEntity;
import ru.hgd.sdlc.domain.benchmark.BenchCellStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Финализатор клеток: RUNNING + терминальный ран → freeze-once метрик (токены/время —
 * только информация) → EVALUATING; EVALUATING → конвейер судьи. Клетки отменённого
 * сюита дорабатывают (частичный итог). Рестарт-рекавери без startup-хука: первый тик
 * подберёт всё по состоянию таблиц.
 */
@Service
public class BenchCellFinalizerService {

    public static final String ERROR_RUN_MISSING = "run_missing";
    public static final String ERROR_WORKSPACE_CLEARED = "WORKSPACE_CLEARED_BEFORE_COLLECTION";
    public static final String ERROR_RUN_PUBLISH_STUCK = "run_publish_stuck";

    private static final Logger log = LoggerFactory.getLogger(BenchCellFinalizerService.class);

    private final BenchSuiteRepository suiteRepository;
    private final ExecutionRunRepository runRepository;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final BenchMetricsFreezer metricsFreezer;
    private final BenchJudgeService judgeService;
    private final BenchDispatchJob dispatchJob;
    private final ClockPort clockPort;
    private final ExecutionCancelUseCase cancelUseCase;
    private final TransactionTemplate transactionTemplate;
    private final long publishStuckMs;

    public BenchCellFinalizerService(
            BenchSuiteRepository suiteRepository,
            ExecutionRunRepository runRepository,
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            BenchMetricsFreezer metricsFreezer,
            BenchJudgeService judgeService,
            BenchDispatchJob dispatchJob,
            ClockPort clockPort,
            ExecutionCancelUseCase cancelUseCase,
            TransactionTemplate transactionTemplate,
            @Value("${bench.publish-stuck-ms:600000}") long publishStuckMs
    ) {
        this.suiteRepository = suiteRepository;
        this.runRepository = runRepository;
        this.nodeExecutionRepository = nodeExecutionRepository;
        this.metricsFreezer = metricsFreezer;
        this.judgeService = judgeService;
        this.dispatchJob = dispatchJob;
        this.clockPort = clockPort;
        this.cancelUseCase = cancelUseCase;
        this.transactionTemplate = transactionTemplate;
        this.publishStuckMs = publishStuckMs;
    }

    @Scheduled(
            fixedDelayString = "${bench.scheduler.finalize-interval-ms:10000}",
            initialDelayString = "${bench.scheduler.finalize-initial-delay-ms:12000}"
    )
    public void finalizePass() {
        List<BenchCellEntity> cells = suiteRepository.findCellsByStatusIn(
                List.of(BenchCellStatus.RUNNING, BenchCellStatus.EVALUATING));
        Set<UUID> touchedSuites = new LinkedHashSet<>();
        Set<UUID> fatalResourceSuites = new LinkedHashSet<>();
        for (BenchCellEntity snapshot : cells) {
            try {
                CellTouch touch = finalizeCell(snapshot);
                if (touch == CellTouch.NONE) {
                    continue;
                }
                touchedSuites.add(snapshot.getSuiteId());
                if (touch == CellTouch.TOUCHED_FATAL_RESOURCE) {
                    fatalResourceSuites.add(snapshot.getSuiteId());
                }
            } catch (OptimisticLockingFailureException ex) {
                log.warn("bench_cell_lock_conflict cell_id={}", snapshot.getId());
            } catch (RuntimeException ex) {
                log.error("bench_cell_finalize_failed cell_id={}", snapshot.getId(), ex);
            }
        }
        for (UUID suiteId : touchedSuites) {
            try {
                dispatchJob.advanceSuiteFate(suiteId, fatalResourceSuites.contains(suiteId));
            } catch (RuntimeException ex) {
                log.warn("bench_suite_fate_failed suite_id={}", suiteId, ex);
            }
        }
    }

    private CellTouch finalizeCell(BenchCellEntity snapshot) {
        BenchCellEntity cell = suiteRepository.findCellById(snapshot.getId()).orElse(null);
        // run_id=null — crash-окно диспетчера, финализатор не владелец
        if (cell == null || cell.getRunId() == null) {
            return CellTouch.NONE;
        }
        if (cell.getStatus() == BenchCellStatus.RUNNING) {
            return finalizeRunningCell(cell);
        }
        if (cell.getStatus() == BenchCellStatus.EVALUATING) {
            // конвейер судьи — свои точки персистентности, tx финализатора не держим
            return judgeService.evaluate(cell) ? CellTouch.TOUCHED : CellTouch.NONE;
        }
        return CellTouch.NONE;
    }

    private CellTouch finalizeRunningCell(BenchCellEntity snapshot) {
        RunEntity run = runRepository.findById(snapshot.getRunId()).orElse(null);
        if (run == null) {
            return failRunningCell(snapshot.getId(), ERROR_RUN_MISSING) ? CellTouch.TOUCHED : CellTouch.NONE;
        }
        // кроме retention-очищенных: ран с cleared_at никогда не промоется сам (в т.ч.
        // WAITING_GATE — retention чистит зависшие гейт-раны by design) — не вечное ожидание
        // (его закроет tx-ветка ниже идентичным WORKSPACE_CLEARED)
        if (!run.getStatus().isTerminal() && run.getClearedAt() == null) {
            return failPublishStuckCell(snapshot, run);
        }
        return transactionTemplate.execute(status -> {
            BenchCellEntity cell = suiteRepository.findCellById(snapshot.getId()).orElse(null);
            if (cell == null || cell.getStatus() != BenchCellStatus.RUNNING) {
                return CellTouch.NONE;
            }
            RunEntity freshRun = runRepository.findById(cell.getRunId()).orElse(null);
            if (freshRun == null) {
                cell.setStatus(BenchCellStatus.FAILED);
                cell.setErrorCode(ERROR_RUN_MISSING);
                suiteRepository.saveCell(cell);
                return CellTouch.TOUCHED;
            }
            RunStatus runStatus = freshRun.getStatus();
            if (!runStatus.isTerminal()) {
                if (freshRun.getClearedAt() != null) {
                    cell.setStatus(BenchCellStatus.FAILED);
                    cell.setErrorCode(ERROR_WORKSPACE_CLEARED);
                    suiteRepository.saveCell(cell);
                    return CellTouch.TOUCHED_FATAL_RESOURCE;
                }
                return CellTouch.NONE;
            }
            // freeze-once: дифф/факты собирает судья на своём тике (eager, вне tx)
            if (cell.getDurationMs() == null) {
                BenchMetricsFreezer.FrozenMetrics metrics = metricsFreezer.freeze(
                        freshRun,
                        nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(freshRun.getId()));
                cell.setTokIn(metrics.tokIn());
                cell.setTokOut(metrics.tokOut());
                cell.setTokCached(metrics.tokCached());
                cell.setDurationMs(metrics.durationMs());
            }
            // FAILED/CANCELLED/CRASHED-ран всё равно судится: дифф валиден, статус — в facts.json
            cell.setStatus(BenchCellStatus.EVALUATING);
            suiteRepository.saveCell(cell);
            return CellTouch.TOUCHED;
        });
    }

    // WAITING_PUBLISH/PUBLISH_FAILED не терминальны, а retry-publish в bench-конвейере нет:
    // без таймаута клетка вечно держит in-flight-слот, а ран — активный статус (блокирует
    // параллельные раны). Даём окно на ручной retry из /runs, затем фейлим клетку и гасим ран
    private CellTouch failPublishStuckCell(BenchCellEntity snapshot, RunEntity run) {
        if (run.getStatus() != RunStatus.WAITING_PUBLISH && run.getStatus() != RunStatus.PUBLISH_FAILED) {
            return CellTouch.NONE;
        }
        if (!publishWaitExpired(run)) {
            return CellTouch.NONE;
        }
        if (!failRunningCell(snapshot.getId(), ERROR_RUN_PUBLISH_STUCK)) {
            return CellTouch.NONE;
        }
        try {
            cancelUseCase.cancelRun(run.getId(), null);
        } catch (RuntimeException ex) {
            log.warn("bench_publish_stuck_cancel_failed run_id={} error={}", run.getId(), ex.getMessage());
        }
        return CellTouch.TOUCHED;
    }

    // вход в публикацию фиксирует finishedAt терминальной ноды (markRunWaitingPublish) — якорь ожидания
    private boolean publishWaitExpired(RunEntity run) {
        return nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(run.getId()).stream()
                .map(NodeExecutionEntity::getFinishedAt)
                .filter(Objects::nonNull)
                .max(Comparator.naturalOrder())
                .map(waitStartedAt -> !clockPort.now().isBefore(waitStartedAt.plusMillis(publishStuckMs)))
                .orElse(false);
    }

    private boolean failRunningCell(UUID cellId, String errorCode) {
        return Boolean.TRUE.equals(transactionTemplate.execute(status -> {
            BenchCellEntity cell = suiteRepository.findCellById(cellId).orElse(null);
            if (cell == null || cell.getStatus() != BenchCellStatus.RUNNING) {
                return false;
            }
            cell.setStatus(BenchCellStatus.FAILED);
            cell.setErrorCode(errorCode);
            suiteRepository.saveCell(cell);
            return true;
        }));
    }

    private enum CellTouch {
        NONE,
        TOUCHED,
        TOUCHED_FATAL_RESOURCE
    }
}
