package ru.hgd.sdlc.benchmark.suite;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.benchmark.eval.BenchJudgeService;
import ru.hgd.sdlc.application.benchmark.port.out.BenchSuiteRepository;
import ru.hgd.sdlc.application.benchmark.suite.BenchSuiteService;
import ru.hgd.sdlc.application.execution.port.in.ExecutionCancelUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.benchmark.TxMocks;
import ru.hgd.sdlc.domain.benchmark.BenchCellEntity;
import ru.hgd.sdlc.domain.benchmark.BenchCellStatus;
import ru.hgd.sdlc.domain.benchmark.BenchSuiteEntity;
import ru.hgd.sdlc.domain.benchmark.BenchSuiteStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * rerun/отмена: одна tx под локом сьюта, реопен терминального сьюта, гварды рана кандидата.
 * Моки чтений РАЗДЕЛЕНЫ (пин #15): lockedSuites — findSuiteByIdForUpdate, staleSuites —
 * findSuiteById; тесты реруна/advanceSuite кладут сьют только в locked — рефакторинг
 * обратно на безлочное чтение падает NotFoundException, а не проходит молча.
 */
class BenchSuiteRerunTest {

    private static final UUID SUITE_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID CELL_ID = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final UUID RUN_ID = UUID.fromString("33333333-3333-3333-3333-333333333333");

    private final Map<UUID, BenchSuiteEntity> lockedSuites = new LinkedHashMap<>();
    private final Map<UUID, BenchSuiteEntity> staleSuites = new LinkedHashMap<>();
    private final Map<UUID, BenchCellEntity> cells = new LinkedHashMap<>();
    private final Map<UUID, RunEntity> runs = new LinkedHashMap<>();

    private final BenchSuiteRepository suiteRepository = Mockito.mock(BenchSuiteRepository.class);
    private final ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
    private final BenchJudgeService judgeService = Mockito.mock(BenchJudgeService.class);
    private final ExecutionCancelUseCase executionCancelUseCase = Mockito.mock(ExecutionCancelUseCase.class);

    private BenchSuiteService service;

    @BeforeEach
    void setUp() {
        Mockito.when(suiteRepository.findSuiteByIdForUpdate(Mockito.any(UUID.class)))
                .thenAnswer(inv -> Optional.ofNullable(lockedSuites.get(inv.getArgument(0))));
        Mockito.when(suiteRepository.findSuiteById(Mockito.any(UUID.class)))
                .thenAnswer(inv -> Optional.ofNullable(staleSuites.get(inv.getArgument(0))));
        Mockito.when(suiteRepository.saveSuite(Mockito.any(BenchSuiteEntity.class)))
                .thenAnswer(inv -> {
                    BenchSuiteEntity suite = inv.getArgument(0);
                    lockedSuites.put(suite.getId(), suite);
                    return suite;
                });
        Mockito.when(suiteRepository.findCellBySuiteIdAndId(Mockito.any(UUID.class), Mockito.any(UUID.class)))
                .thenAnswer(inv -> {
                    BenchCellEntity cell = cells.get(inv.getArgument(1));
                    return cell != null && cell.getSuiteId().equals(inv.getArgument(0))
                            ? Optional.of(cell)
                            : Optional.empty();
                });
        Mockito.when(suiteRepository.findCellById(Mockito.any(UUID.class)))
                .thenAnswer(inv -> Optional.ofNullable(cells.get(inv.getArgument(0))));
        Mockito.when(suiteRepository.saveCell(Mockito.any(BenchCellEntity.class)))
                .thenAnswer(inv -> {
                    BenchCellEntity cell = inv.getArgument(0);
                    cells.put(cell.getId(), cell);
                    return cell;
                });
        Mockito.when(suiteRepository.findCellsBySuiteId(Mockito.any(UUID.class)))
                .thenAnswer(inv -> cells.values().stream()
                        .filter(cell -> cell.getSuiteId().equals(inv.getArgument(0)))
                        .toList());
        Mockito.when(runRepository.findById(Mockito.any(UUID.class)))
                .thenAnswer(inv -> Optional.ofNullable(runs.get(inv.getArgument(0))));
        service = new BenchSuiteService(suiteRepository, runRepository, null, null, null, null, null, null,
                judgeService, null, executionCancelUseCase, null, TxMocks.passthrough());
    }

    private BenchSuiteEntity suite(BenchSuiteStatus status) {
        return BenchSuiteEntity.builder()
                .id(SUITE_ID)
                .name("s")
                .status(status)
                .configJson("{}")
                .judgeFlow("bench-judge@1.0")
                .build();
    }

    private BenchCellEntity cell(BenchCellStatus status) {
        return BenchCellEntity.builder()
                .id(CELL_ID)
                .suiteId(SUITE_ID)
                .variantKey("cand-a")
                .taskId(UUID.randomUUID())
                .attempt(1)
                .status(status)
                .runId(RUN_ID)
                .judgeRunId(UUID.randomUUID())
                .judgePackHash("sha256:pack-1")
                .judgeOut("[{\"key\":\"Корректность\",\"score\":4.0}]")
                .build();
    }

    private RunEntity run(Instant clearedAt) {
        return RunEntity.builder().id(RUN_ID).clearedAt(clearedAt).build();
    }

    // ── пин #1: advanceSuite не закрывает сьют поверх PENDING-клетки при реопене ──

    @Test
    void rerunCellReopensTerminalSuiteAndAdvanceSuiteKeepsItRunning() {
        lockedSuites.put(SUITE_ID, suite(BenchSuiteStatus.COMPLETED));
        cells.put(CELL_ID, cell(BenchCellStatus.FAILED));

        service.rerunCell(SUITE_ID, CELL_ID, "test");

        Assertions.assertEquals(BenchCellStatus.PENDING, cells.get(CELL_ID).getStatus());
        Assertions.assertEquals(2, cells.get(CELL_ID).getAttempt());
        Assertions.assertNull(cells.get(CELL_ID).getRunId());
        Assertions.assertEquals(BenchSuiteStatus.RUNNING, lockedSuites.get(SUITE_ID).getStatus());
        // пессимистичный лок — обязательная часть механизма: только ForUpdate, не безлочное чтение
        Mockito.verify(suiteRepository).findSuiteByIdForUpdate(SUITE_ID);
        Mockito.verify(suiteRepository, Mockito.never()).findSuiteById(Mockito.any());

        // гонка из находки #1: тик advanceSuite сразу после реруна не должен закрыть сьют
        service.advanceSuite(SUITE_ID);
        Assertions.assertEquals(BenchSuiteStatus.RUNNING, lockedSuites.get(SUITE_ID).getStatus(),
                "advanceSuite must not close the suite over a just-rerun PENDING cell");
    }

    @Test
    void advanceSuiteCompletesWhenAllCellsAreTerminal() {
        lockedSuites.put(SUITE_ID, suite(BenchSuiteStatus.RUNNING));
        cells.put(CELL_ID, cell(BenchCellStatus.DONE));

        service.advanceSuite(SUITE_ID);

        Assertions.assertEquals(BenchSuiteStatus.COMPLETED, lockedSuites.get(SUITE_ID).getStatus());
        Mockito.verify(suiteRepository).findSuiteByIdForUpdate(SUITE_ID);
        Mockito.verify(suiteRepository, Mockito.never()).findSuiteById(Mockito.any());
    }

    @Test
    void rerunCellConflictsOnNonTerminalCell() {
        lockedSuites.put(SUITE_ID, suite(BenchSuiteStatus.RUNNING));
        cells.put(CELL_ID, cell(BenchCellStatus.RUNNING));

        Assertions.assertThrows(ConflictException.class, () -> service.rerunCell(SUITE_ID, CELL_ID, "test"));
        Assertions.assertEquals(BenchCellStatus.RUNNING, cells.get(CELL_ID).getStatus());
    }

    // ── rerun судьи: реопен + гвард retention-очищенного воркспейса (#9) ────────

    @Test
    void rerunJudgeReopensTerminalSuiteAndResetsOnlyJudgeFields() {
        lockedSuites.put(SUITE_ID, suite(BenchSuiteStatus.COMPLETED));
        staleSuites.put(SUITE_ID, lockedSuites.get(SUITE_ID));
        cells.put(CELL_ID, cell(BenchCellStatus.DONE));
        runs.put(RUN_ID, run(null));

        service.rerunJudge(SUITE_ID, CELL_ID, "test");

        BenchCellEntity fresh = cells.get(CELL_ID);
        Assertions.assertEquals(BenchCellStatus.EVALUATING, fresh.getStatus());
        Assertions.assertEquals(RUN_ID, fresh.getRunId(), "freeze-once: ран кандидата не трогаем");
        Assertions.assertNull(fresh.getJudgeOut());
        Assertions.assertNull(fresh.getJudgeRunId());
        Assertions.assertNull(fresh.getJudgePackHash());
        Assertions.assertEquals(BenchSuiteStatus.RUNNING, lockedSuites.get(SUITE_ID).getStatus());
        Mockito.verify(judgeService).invalidate("sha256:pack-1", "bench-judge@1.0");
        Mockito.verify(judgeService).resetAttempts(CELL_ID);
    }

    @Test
    void rerunJudgeConflictsWhenCandidateWorkspaceCleared() {
        lockedSuites.put(SUITE_ID, suite(BenchSuiteStatus.COMPLETED));
        staleSuites.put(SUITE_ID, lockedSuites.get(SUITE_ID));
        cells.put(CELL_ID, cell(BenchCellStatus.DONE));
        runs.put(RUN_ID, run(Instant.now()));

        ConflictException ex = Assertions.assertThrows(ConflictException.class,
                () -> service.rerunJudge(SUITE_ID, CELL_ID, "test"));
        Assertions.assertTrue(ex.getMessage().contains("candidate workspace cleared"), ex.getMessage());
        Assertions.assertEquals(BenchCellStatus.DONE, cells.get(CELL_ID).getStatus(),
                "валидный вердикт должен остаться на месте");
        Assertions.assertNotNull(cells.get(CELL_ID).getJudgeOut());
        Mockito.verifyNoInteractions(judgeService);
    }

    // ── отмена: актёр доезжает до аудита ранов (#12) ───────────────────────────

    @Test
    void cancelCancelsRunsWithActingUser() {
        // Один инстанс в обеих мапах: внешний pre-check cancel читает безлочно (staleSuites),
        // мутация внутри tx идёт под FOR UPDATE (lockedSuites) — как rerunInTx/advanceSuite.
        BenchSuiteEntity running = suite(BenchSuiteStatus.RUNNING);
        staleSuites.put(SUITE_ID, running);
        lockedSuites.put(SUITE_ID, running);
        cells.put(CELL_ID, cell(BenchCellStatus.RUNNING));

        service.cancel(SUITE_ID, "alice");

        Assertions.assertEquals(BenchSuiteStatus.CANCELLED, lockedSuites.get(SUITE_ID).getStatus());
        Mockito.verify(executionCancelUseCase).cancelRun(Mockito.eq(RUN_ID), Mockito.argThat(
                user -> user != null && "alice".equals(user.getUsername())));
    }
}
