package ru.hgd.sdlc.benchmark.dispatch;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.benchmark.eval.BenchJudgeService;
import ru.hgd.sdlc.application.benchmark.port.out.BenchSuiteRepository;
import ru.hgd.sdlc.application.benchmark.suite.BenchCellFinalizerService;
import ru.hgd.sdlc.application.benchmark.suite.BenchDispatchJob;
import ru.hgd.sdlc.application.benchmark.suite.BenchMetricsFreezer;
import ru.hgd.sdlc.application.execution.port.in.ExecutionCancelUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.benchmark.TxMocks;
import ru.hgd.sdlc.domain.benchmark.BenchCellEntity;
import ru.hgd.sdlc.domain.benchmark.BenchCellStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

class BenchCellFinalizerServiceTest {

    private static final UUID SUITE_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID CELL_ID = UUID.fromString("44444444-4444-4444-4444-444444444444");
    private static final UUID RUN_ID = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final Instant NOW = Instant.parse("2026-09-12T10:00:00Z");
    private static final long PUBLISH_STUCK_MS = 600_000L;

    private final BenchSuiteRepository suiteRepository = Mockito.mock(BenchSuiteRepository.class);
    private final ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
    private final ExecutionNodeExecutionRepository nodeExecutionRepository =
            Mockito.mock(ExecutionNodeExecutionRepository.class);
    private final BenchMetricsFreezer metricsFreezer = Mockito.mock(BenchMetricsFreezer.class);
    private final BenchJudgeService judgeService = Mockito.mock(BenchJudgeService.class);
    private final BenchDispatchJob dispatchJob = Mockito.mock(BenchDispatchJob.class);
    private final ClockPort clockPort = Mockito.mock(ClockPort.class);
    private final ExecutionCancelUseCase cancelUseCase = Mockito.mock(ExecutionCancelUseCase.class);

    private BenchCellFinalizerService service;
    private BenchCellEntity cell;
    private RunEntity run;

    @BeforeEach
    void setUp() {
        service = new BenchCellFinalizerService(
                suiteRepository, runRepository, nodeExecutionRepository, metricsFreezer,
                judgeService, dispatchJob, clockPort, cancelUseCase, TxMocks.passthrough(),
                PUBLISH_STUCK_MS);
        Mockito.when(clockPort.now()).thenReturn(NOW);
        cell = BenchCellEntity.builder()
                .id(CELL_ID).suiteId(SUITE_ID).variantKey("cand-a")
                .taskId(UUID.randomUUID()).attempt(1)
                .status(BenchCellStatus.RUNNING)
                .runId(RUN_ID)
                .build();
        run = new RunEntity();
        run.setId(RUN_ID);
        run.setStatus(RunStatus.RUNNING);
        Mockito.when(suiteRepository.findCellById(CELL_ID)).thenReturn(Optional.of(cell));
        Mockito.when(suiteRepository.findCellsByStatusIn(
                List.of(BenchCellStatus.RUNNING, BenchCellStatus.EVALUATING))).thenReturn(List.of(cell));
        Mockito.when(runRepository.findById(RUN_ID)).thenReturn(Optional.of(run));
    }

    @Test
    void publishFailedRunFailsCellAfterGraceAndCancelsRun() {
        run.setStatus(RunStatus.PUBLISH_FAILED);
        nodeExecutionFinishedAt(NOW.minusMillis(PUBLISH_STUCK_MS + 60_000));

        service.finalizePass();

        Mockito.verify(suiteRepository).saveCell(Mockito.argThat(fresh ->
                fresh.getStatus() == BenchCellStatus.FAILED
                        && BenchCellFinalizerService.ERROR_RUN_PUBLISH_STUCK.equals(fresh.getErrorCode())));
        Mockito.verify(cancelUseCase).cancelRun(RUN_ID, null);
        Mockito.verify(dispatchJob).advanceSuiteFate(SUITE_ID, false);
    }

    @Test
    void waitingPublishWithinGraceKeepsCellRunning() {
        run.setStatus(RunStatus.WAITING_PUBLISH);
        nodeExecutionFinishedAt(NOW.minusMillis(60_000));

        service.finalizePass();

        Mockito.verify(suiteRepository, Mockito.never()).saveCell(Mockito.any());
        Mockito.verify(cancelUseCase, Mockito.never()).cancelRun(Mockito.any(), Mockito.any());
        Mockito.verify(dispatchJob, Mockito.never()).advanceSuiteFate(Mockito.any(), Mockito.anyBoolean());
    }

    @Test
    void waitingPublishStuckBeyondGraceFailsCellAndCancelsRun() {
        run.setStatus(RunStatus.WAITING_PUBLISH);
        nodeExecutionFinishedAt(NOW.minusMillis(PUBLISH_STUCK_MS + 60_000));

        service.finalizePass();

        Mockito.verify(suiteRepository).saveCell(Mockito.argThat(fresh ->
                fresh.getStatus() == BenchCellStatus.FAILED
                        && BenchCellFinalizerService.ERROR_RUN_PUBLISH_STUCK.equals(fresh.getErrorCode())));
        Mockito.verify(cancelUseCase).cancelRun(RUN_ID, null);
        Mockito.verify(dispatchJob).advanceSuiteFate(SUITE_ID, false);
    }

    @Test
    void clearedRunFailsCellAsFatalResourceSignal() {
        run.setStatus(RunStatus.WAITING_GATE);
        run.setClearedAt(NOW.minusSeconds(3600));

        service.finalizePass();

        Mockito.verify(suiteRepository).saveCell(Mockito.argThat(fresh ->
                fresh.getStatus() == BenchCellStatus.FAILED
                        && BenchCellFinalizerService.ERROR_WORKSPACE_CLEARED.equals(fresh.getErrorCode())));
        Mockito.verify(cancelUseCase, Mockito.never()).cancelRun(Mockito.any(), Mockito.any());
        Mockito.verify(dispatchJob).advanceSuiteFate(SUITE_ID, true);
    }

    @Test
    void terminalRunFreezesMetricsAndMovesCellToEvaluating() {
        run.setStatus(RunStatus.COMPLETED);
        NodeExecutionEntity execution = new NodeExecutionEntity();
        Mockito.when(nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(RUN_ID)).thenReturn(List.of(execution));
        Mockito.when(metricsFreezer.freeze(run, List.of(execution)))
                .thenReturn(new BenchMetricsFreezer.FrozenMetrics(10L, 20L, 5L, 1000L));

        service.finalizePass();

        Mockito.verify(suiteRepository).saveCell(Mockito.argThat(fresh ->
                fresh.getStatus() == BenchCellStatus.EVALUATING
                        && fresh.getDurationMs() == 1000L
                        && fresh.getTokIn() == 10L
                        && fresh.getTokOut() == 20L));
        Mockito.verify(dispatchJob).advanceSuiteFate(SUITE_ID, false);
    }

    @Test
    void missingRunFailsCell() {
        Mockito.when(runRepository.findById(RUN_ID)).thenReturn(Optional.empty());

        service.finalizePass();

        Mockito.verify(suiteRepository).saveCell(Mockito.argThat(fresh ->
                fresh.getStatus() == BenchCellStatus.FAILED
                        && BenchCellFinalizerService.ERROR_RUN_MISSING.equals(fresh.getErrorCode())));
        Mockito.verify(dispatchJob).advanceSuiteFate(SUITE_ID, false);
    }

    @Test
    void activeRunOutsidePublishStaysUntouched() {
        run.setStatus(RunStatus.RUNNING);

        service.finalizePass();

        Mockito.verify(suiteRepository, Mockito.never()).saveCell(Mockito.any());
        Mockito.verify(dispatchJob, Mockito.never()).advanceSuiteFate(Mockito.any(), Mockito.anyBoolean());
    }

    private void nodeExecutionFinishedAt(Instant finishedAt) {
        NodeExecutionEntity execution = new NodeExecutionEntity();
        execution.setFinishedAt(finishedAt);
        Mockito.when(nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(RUN_ID))
                .thenReturn(List.of(execution));
    }
}
