package ru.hgd.sdlc.leakrepro;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.benchmark.eval.BenchJudgeService;
import ru.hgd.sdlc.application.benchmark.eval.BenchWorkspaceFactsCollector;
import ru.hgd.sdlc.application.benchmark.eval.BenchWorkspaceFactsCollector.WorkspaceFacts;
import ru.hgd.sdlc.application.benchmark.port.out.BenchJudgeCacheRepository;
import ru.hgd.sdlc.application.benchmark.port.out.BenchSuiteRepository;
import ru.hgd.sdlc.application.benchmark.suite.BenchRunLauncher;
import ru.hgd.sdlc.application.benchmark.suite.BenchSuiteConfig;
import ru.hgd.sdlc.application.execution.port.in.ExecutionCancelUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionStartUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionArtifactVersionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.support.ArtifactPathResolver;
import ru.hgd.sdlc.application.execution.support.WorkspaceFs;
import ru.hgd.sdlc.application.project.port.out.ProjectRepositoryRefRepository;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.benchmark.TxMocks;
import ru.hgd.sdlc.domain.benchmark.BenchCellEntity;
import ru.hgd.sdlc.domain.benchmark.BenchCellStatus;
import ru.hgd.sdlc.domain.benchmark.BenchSuiteEntity;
import ru.hgd.sdlc.domain.benchmark.BenchSuiteStatus;
import ru.hgd.sdlc.domain.execution.ArtifactKind;
import ru.hgd.sdlc.domain.execution.ArtifactVersionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.ProjectRepositoryEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Репро + фикс мемори-лика №2/№5 (workflow wf_68069663): judgeAttempts не чистился
 * на терминальной неудаче судьи.
 *
 * <p>{@code BenchJudgeService} — singleton-бин, поле {@code judgeAttempts}
 * (ConcurrentHashMap&lt;UUID, Integer&gt;) живёт весь lifecycle JVM. До фикса удаления были
 * только на: успехе (после DONE-вердикта), ручном {@code resetAttempts} и свежей фазе
 * ({@code resetBudgetIfFreshPhase}). Терминальный же провал — {@code handleJudgeFailure} при
 * исчерпанном бюджете ({@code MAX_ATTEMPTS=3}) ставил клетке DONE + judge_failed=true и НЕ
 * удалял запись: каждая клетка, чей судья провалился 3 раза, навсегда оставляла UUID→Integer
 * в куче приложения, а 4-й {@code evaluate()} игнорирует DONE-клетку — автоматической
 * чистки не существовало.
 *
 * <p>Фикс: терминальная ветка {@code handleJudgeFailure} (и {@code failCell} — терминал
 * FAILED мимо бюджета) делает {@code judgeAttempts.remove(cellId)}: счётчик после
 * терминала бессмысленен. Тест пиннит контракт через публичный {@code evaluate(...)}
 * на моках: mid-budget записи (1→2) живут (легитимный ретрай-буккипинг), терминальная
 * неудача и успех записи удаляют.
 */
class BenchJudgeAttemptsRetainedLeakReproTest {

    private static final UUID SUITE_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID TASK_ID = UUID.fromString("55555555-5555-5555-5555-555555555555");
    private static final UUID FAIL_CELL_ID = UUID.fromString("99999999-9999-9999-9999-999999999999");
    private static final UUID OK_CELL_ID = UUID.fromString("77777777-7777-7777-7777-777777777777");
    private static final UUID FAIL_RUN_ID = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final UUID OK_RUN_ID = UUID.fromString("44444444-4444-4444-4444-444444444444");
    private static final UUID OK_JUDGE_RUN_1 = UUID.fromString("33333333-3333-3333-3333-333333333333");
    private static final UUID OK_JUDGE_RUN_2 = UUID.fromString("66666666-6666-6666-6666-666666666666");
    private static final Instant NOW = Instant.parse("2026-09-24T10:00:00Z");
    private static final String BASE_SHA = "0123456789abcdef0123456789abcdef01234567";
    private static final String VERDICT_SHA = "aaaa00000000000000000000000000000000000000000000000000000000aaaa";
    private static final String JUDGE_FLOW = "judge-flow@1.0";
    private static final String JUDGE_MODEL = "judge-model";

    private final BenchSuiteRepository suiteRepository = Mockito.mock(BenchSuiteRepository.class);
    private final ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
    private final BenchJudgeCacheRepository cacheRepository = Mockito.mock(BenchJudgeCacheRepository.class);
    private final ExecutionStartUseCase executionStartUseCase = Mockito.mock(ExecutionStartUseCase.class);
    private final ExecutionCancelUseCase executionCancelUseCase = Mockito.mock(ExecutionCancelUseCase.class);
    private final BenchRunLauncher runLauncher = Mockito.mock(BenchRunLauncher.class);
    private final ProjectRepositoryRefRepository refRepository =
            Mockito.mock(ProjectRepositoryRefRepository.class);
    private final ExecutionArtifactVersionRepository artifactVersionRepository =
            Mockito.mock(ExecutionArtifactVersionRepository.class);
    private final ArtifactPathResolver artifactPathResolver = Mockito.mock(ArtifactPathResolver.class);
    private final WorkspaceFs workspaceFs = Mockito.mock(WorkspaceFs.class);
    private final WorkspacePort workspacePort = Mockito.mock(WorkspacePort.class);
    private final BenchWorkspaceFactsCollector factsCollector = Mockito.mock(BenchWorkspaceFactsCollector.class);
    private final ClockPort clockPort = Mockito.mock(ClockPort.class);

    private BenchJudgeService service;
    private BenchCellEntity failCell;
    private BenchCellEntity okCell;

    private final WorkspaceFacts facts = new WorkspaceFacts(
            false, "completed", null, BASE_SHA, "diff-body", "diffchecksum", false, false, 3, 100, 20);

    @BeforeEach
    void setUp() throws Exception {
        service = new BenchJudgeService(
                suiteRepository, runRepository, cacheRepository, executionStartUseCase,
                executionCancelUseCase, runLauncher, refRepository, artifactVersionRepository,
                artifactPathResolver, workspaceFs, workspacePort, factsCollector, clockPort,
                TxMocks.passthrough());
        Mockito.when(clockPort.now()).thenReturn(NOW);

        // клетка-неудачник: EVALUATING, judge-рана ещё не было (budget тратится через провал сбора фактов)
        failCell = BenchCellEntity.builder()
                .id(FAIL_CELL_ID).suiteId(SUITE_ID).variantKey("cand-a").taskId(TASK_ID).attempt(1)
                .status(BenchCellStatus.EVALUATING).runId(FAIL_RUN_ID).build();
        // клетка-счастливчик: уже имеет judge-ран (attempt 1 провалится на статусе рана, attempt 2 — вердикт)
        okCell = BenchCellEntity.builder()
                .id(OK_CELL_ID).suiteId(SUITE_ID).variantKey("cand-b").taskId(TASK_ID).attempt(1)
                .status(BenchCellStatus.EVALUATING).runId(OK_RUN_ID)
                .judgeRunId(OK_JUDGE_RUN_1).judgePackHash("sha256:ok-key").build();

        BenchSuiteEntity suite = BenchSuiteEntity.builder()
                .id(SUITE_ID).status(BenchSuiteStatus.RUNNING)
                .judgeFlow(JUDGE_FLOW).build();
        BenchSuiteConfig config = new BenchSuiteConfig(
                BenchSuiteConfig.SCHEMA, List.of(),
                Map.of(TASK_ID.toString(), new BenchSuiteConfig.TaskSnapshot(
                        "fix-budget", "Fix budget rounding", "main",
                        BASE_SHA, "taskhash1", "сделай хорошо", List.of())),
                new BenchSuiteConfig.Judge(JUDGE_FLOW, "1.0", JUDGE_MODEL));
        suite.setConfigJson(BenchSuiteConfig.write(config));

        Mockito.when(suiteRepository.findCellById(FAIL_CELL_ID)).thenReturn(Optional.of(failCell));
        Mockito.when(suiteRepository.findCellById(OK_CELL_ID)).thenReturn(Optional.of(okCell));
        Mockito.when(suiteRepository.findSuiteById(SUITE_ID)).thenReturn(Optional.of(suite));
        Mockito.when(runRepository.findById(FAIL_RUN_ID))
                .thenReturn(Optional.of(run(FAIL_RUN_ID, RunStatus.COMPLETED)));
        Mockito.when(runRepository.findById(OK_RUN_ID))
                .thenReturn(Optional.of(run(OK_RUN_ID, RunStatus.COMPLETED)));
        Mockito.when(runRepository.findById(OK_JUDGE_RUN_1))
                .thenReturn(Optional.of(run(OK_JUDGE_RUN_1, RunStatus.FAILED)));
        Mockito.when(runRepository.findById(OK_JUDGE_RUN_2))
                .thenReturn(Optional.of(run(OK_JUDGE_RUN_2, RunStatus.COMPLETED)));

        // провал сбора фактов только у клетки-неудачника; у клетки-счастливчика факты собираются
        Mockito.when(factsCollector.collect(Mockito.argThat(r -> r != null && r.getId().equals(FAIL_RUN_ID))))
                .thenThrow(new ValidationException("Failed to read git diff"));
        Mockito.when(factsCollector.collect(Mockito.argThat(r -> r != null && r.getId().equals(OK_RUN_ID))))
                .thenReturn(facts);

        ProjectRepositoryEntity repoEntity = new ProjectRepositoryEntity();
        repoEntity.setAlias("main");
        Mockito.when(refRepository.findByProjectIdOrderByAliasAsc(Mockito.any()))
                .thenReturn(List.of(repoEntity));
        Mockito.when(artifactPathResolver.artifactKeyForPath(Mockito.anyString())).thenReturn("judge-out.json");

        // ретрай клетки-счастливчика: judge-ран создаётся и линкуется
        Mockito.<RunEntity>when(executionStartUseCase.createRun(Mockito.any(), Mockito.isNull()))
                .thenReturn(run(OK_JUDGE_RUN_2, RunStatus.CREATED));
        Mockito.when(suiteRepository.casLinkCellJudgeRun(OK_CELL_ID, OK_JUDGE_RUN_2)).thenReturn(1);

        stubVerdictArtifact(OK_JUDGE_RUN_2, "[{\"key\": \"ось\", \"score\": 4}]");
    }

    // ── ФИКС: терминальная неудача чистит judgeAttempts ───────────────────────

    /**
     * Три провала судьи → клетка DONE + judge_failed=true (терминал) → запись удалена:
     * счётчик после терминала не нужен, DONE-клетку evaluate() игнорирует. До фикса
     * (wf_68069663 #2/#5) запись UUID→3 жила в карте singleton-бина вечно.
     */
    @Test
    void terminalJudgeFailureRemovesAttemptsEntry() {
        Assertions.assertEquals(3, BenchJudgeService.MAX_ATTEMPTS, "бюджет = 1 попытка + 2 ретрая");

        // попытки 1-2: ретраи — mid-budget запись в карте легитимна (бюджет ещё жив)
        Assertions.assertTrue(service.evaluate(failCell));
        Assertions.assertTrue(judgeAttempts().containsKey(FAIL_CELL_ID),
                "mid-budget запись — легитимный ретрай-буккипинг, фиксом не трогается");
        Assertions.assertEquals(1, judgeAttempts().get(FAIL_CELL_ID));
        Assertions.assertTrue(service.evaluate(failCell));
        Assertions.assertEquals(2, judgeAttempts().get(FAIL_CELL_ID));

        // попытка 3: бюджет исчерпан → handleJudgeFailure уходит в терминал (DONE, judge_failed)
        Assertions.assertTrue(service.evaluate(failCell));
        Assertions.assertEquals(BenchCellStatus.DONE, failCell.getStatus());
        Assertions.assertTrue(failCell.isJudgeFailed(), "клетка терминально провалилась, ретраев больше нет");

        // ФИКС (wf_68069663 #2/#5): терминальная ветка handleJudgeFailure удалила запись
        Assertions.assertFalse(judgeAttempts().containsKey(FAIL_CELL_ID),
                "терминальная неудача обязана чистить judgeAttempts — удержание и было мемори-ликом");
        Assertions.assertNull(judgeAttempts().get(FAIL_CELL_ID));

        // клетка терминальна → evaluate больше не заходит в конвейер; запись не возвращается
        Assertions.assertFalse(service.evaluate(failCell), "DONE-клетка игнорируется конвейером");
        Assertions.assertFalse(judgeAttempts().containsKey(FAIL_CELL_ID),
                "после терминала запись не должна появиться вновь");
    }

    // ── контраст: успех чистит карту ──────────────────────────────────────────

    /** Та же карта, тот же handleJudgeFailure на attempt 1 — но успех вердикта удаляет запись. */
    @Test
    void successPathRemovesAttemptsEntry() {
        // attempt 1: judge-ран упал на статусе → merge в бюджет, ретрай разрешён
        Assertions.assertTrue(service.evaluate(okCell));
        Assertions.assertEquals(BenchCellStatus.EVALUATING, okCell.getStatus());
        Assertions.assertNull(okCell.getJudgeRunId(), "ретрай сбросил judge_run_id");
        Assertions.assertEquals(1, judgeAttempts().get(OK_CELL_ID), "запись появилась после провала");

        // attempt 2: judge-ран перевыпущен (casLinkCellJudgeRun в БД связал клетку с новым раном)
        Assertions.assertTrue(service.evaluate(okCell));
        Assertions.assertEquals(1, judgeAttempts().get(OK_CELL_ID), "в полёте запись ещё жива");
        okCell.setJudgeRunId(OK_JUDGE_RUN_2);

        // attempt 2 завершён вердиктом → DONE, кэш сохранён, judgeAttempts.remove() в finally
        Assertions.assertTrue(service.evaluate(okCell));
        Assertions.assertEquals(BenchCellStatus.DONE, okCell.getStatus());
        Assertions.assertFalse(okCell.isJudgeFailed());
        Mockito.verify(cacheRepository).save(Mockito.any());

        Assertions.assertFalse(judgeAttempts().containsKey(OK_CELL_ID),
                "успех удаляет запись — после фикса симметрично с терминальной неудачей");
    }

    // ── хелперы ───────────────────────────────────────────────────────────────

    /** Приватное инстанс-поле judgeAttempts — единственный способ наблюдать карту извне. */
    @SuppressWarnings("unchecked")
    private Map<UUID, Integer> judgeAttempts() {
        try {
            Field field = BenchJudgeService.class.getDeclaredField("judgeAttempts");
            field.setAccessible(true);
            return (Map<UUID, Integer>) field.get(service);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("judgeAttempts reflection read failed", ex);
        }
    }

    private void stubVerdictArtifact(UUID judgeRunId, String content) throws Exception {
        Path path = Path.of("/ws/judge-out.json");
        Mockito.when(artifactVersionRepository.findFirstByRunIdAndArtifactKeyOrderByCreatedAtDesc(
                judgeRunId, "judge-out.json")).thenReturn(Optional.of(artifact(judgeRunId, path)));
        Mockito.when(workspaceFs.fileChecksumOrNull(path)).thenReturn(VERDICT_SHA);
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        Mockito.when(workspacePort.readFileSecurely(Mockito.eq(path.getParent()), Mockito.eq(path),
                Mockito.anyLong()))
                .thenReturn(new WorkspacePort.SecureReadResult(bytes.length, bytes));
    }

    private static ArtifactVersionEntity artifact(UUID judgeRunId, Path path) {
        ArtifactVersionEntity artifact = new ArtifactVersionEntity();
        artifact.setRunId(judgeRunId);
        artifact.setArtifactKey("judge-out.json");
        artifact.setPath(path.toString());
        artifact.setKind(ArtifactKind.PRODUCED);
        artifact.setChecksum(VERDICT_SHA);
        return artifact;
    }

    private static RunEntity run(UUID id, RunStatus status) {
        RunEntity run = new RunEntity();
        run.setId(id);
        run.setStatus(status);
        return run;
    }
}
