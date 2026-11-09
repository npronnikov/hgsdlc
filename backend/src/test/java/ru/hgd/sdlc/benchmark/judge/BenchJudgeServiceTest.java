package ru.hgd.sdlc.benchmark.judge;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;
import ru.hgd.sdlc.application.benchmark.eval.BenchJudgeOut;
import ru.hgd.sdlc.application.benchmark.eval.BenchJudgeService;
import ru.hgd.sdlc.application.benchmark.eval.BenchWorkspaceFactsCollector;
import ru.hgd.sdlc.application.benchmark.eval.BenchWorkspaceFactsCollector.WorkspaceFacts;
import ru.hgd.sdlc.application.benchmark.port.out.BenchJudgeCacheRepository;
import ru.hgd.sdlc.application.benchmark.port.out.BenchSuiteRepository;
import ru.hgd.sdlc.application.benchmark.port.result.JudgeOutRecord;
import ru.hgd.sdlc.application.benchmark.suite.BenchRunLauncher;
import ru.hgd.sdlc.application.benchmark.suite.BenchSuiteConfig;
import ru.hgd.sdlc.application.benchmark.suite.BenchWorkBranches;
import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.application.execution.command.UserFilePayload;
import ru.hgd.sdlc.application.execution.port.in.ExecutionCancelUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionStartUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionArtifactVersionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.support.ArtifactPathResolver;
import ru.hgd.sdlc.application.execution.support.ActiveArtifactVersionResolver;
import ru.hgd.sdlc.application.execution.support.WorkspaceFs;
import ru.hgd.sdlc.application.project.port.out.ProjectRepositoryRefRepository;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.benchmark.TxMocks;
import ru.hgd.sdlc.domain.benchmark.BenchCellEntity;
import ru.hgd.sdlc.domain.benchmark.BenchCellStatus;
import ru.hgd.sdlc.domain.benchmark.BenchJudgeCacheEntity;
import ru.hgd.sdlc.domain.benchmark.BenchSuiteEntity;
import ru.hgd.sdlc.domain.benchmark.BenchSuiteStatus;
import ru.hgd.sdlc.domain.execution.ArtifactKind;
import ru.hgd.sdlc.domain.execution.ArtifactScope;
import ru.hgd.sdlc.domain.execution.ArtifactVersionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.ProjectRepositoryEntity;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

class BenchJudgeServiceTest {

    private static final UUID SUITE_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID CELL_ID = UUID.fromString("99999999-9999-9999-9999-999999999999");
    private static final UUID TASK_ID = UUID.fromString("55555555-5555-5555-5555-555555555555");
    private static final UUID RUN_ID = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final UUID JUDGE_RUN_ID = UUID.fromString("33333333-3333-3333-3333-333333333333");
    private static final UUID PROJECT_ID = UUID.fromString("8f3c2a1e-6b0b-4c9a-9d2e-000000000001");
    private static final Instant NOW = Instant.parse("2026-09-11T10:00:00Z");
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
    private BenchCellEntity cell;
    private BenchSuiteEntity suite;
    private BenchSuiteConfig config;
    private final WorkspaceFacts facts = new WorkspaceFacts(
            false, "completed", null, BASE_SHA, "diff-body", "diffchecksum", false, false, 3, 100, 20);

    @BeforeEach
    void setUp() {
        service = new BenchJudgeService(
                suiteRepository, runRepository, cacheRepository, executionStartUseCase,
                executionCancelUseCase, runLauncher, refRepository, artifactVersionRepository,
                artifactPathResolver, workspaceFs, workspacePort, factsCollector, clockPort,
                TxMocks.passthrough());
        Mockito.when(clockPort.now()).thenReturn(NOW);
        cell = BenchCellEntity.builder()
                .id(CELL_ID).suiteId(SUITE_ID).variantKey("cand-a").taskId(TASK_ID).attempt(1)
                .status(BenchCellStatus.EVALUATING).runId(RUN_ID).build();
        suite = BenchSuiteEntity.builder()
                .id(SUITE_ID).status(BenchSuiteStatus.RUNNING)
                .judgeFlow(JUDGE_FLOW).build();
        config = new BenchSuiteConfig(
                BenchSuiteConfig.SCHEMA, List.of(),
                Map.of(TASK_ID.toString(), new BenchSuiteConfig.TaskSnapshot(
                        "fix-budget", "Fix budget rounding", "main",
                        BASE_SHA, "taskhash1", "сделай хорошо", List.of())),
                new BenchSuiteConfig.Judge(JUDGE_FLOW, "1.0", JUDGE_MODEL));
        // сервис читает снимок задач из config_json сьюта — не из объекта в памяти
        suite.setConfigJson(BenchSuiteConfig.write(config));
        Mockito.when(suiteRepository.findCellById(CELL_ID)).thenReturn(Optional.of(cell));
        Mockito.when(suiteRepository.findSuiteById(SUITE_ID)).thenReturn(Optional.of(suite));
        RunEntity run = new RunEntity();
        run.setId(RUN_ID);
        run.setStatus(RunStatus.COMPLETED);
        Mockito.when(runRepository.findById(RUN_ID)).thenReturn(Optional.of(run));
        Mockito.when(factsCollector.collect(Mockito.any())).thenReturn(facts);
        ProjectRepositoryEntity repoEntity = new ProjectRepositoryEntity();
        repoEntity.setAlias("main");
        Mockito.when(refRepository.findByProjectIdOrderByAliasAsc(Mockito.any()))
                .thenReturn(List.of(repoEntity));
        Mockito.when(artifactPathResolver.artifactKeyForPath(Mockito.anyString())).thenReturn("judge-out.json");
    }

    private String cacheKey() {
        return service.cacheKey("taskhash1", facts.diffChecksum(), facts.projectionJson(),
                BenchJudgeService.judgePinWithModel(JUDGE_FLOW, JUDGE_MODEL));
    }

    // ── кэш ──────────────────────────────────────────────────────────────────

    @Test
    void cacheKeyIsStablePrefixedShaAndCoversEveryComponent() {
        String key = cacheKey();
        Assertions.assertEquals(key, cacheKey());
        Assertions.assertTrue(key.startsWith("sha256:"));
        Assertions.assertEquals(7 + 64, key.length());
        Assertions.assertNotEquals(key, service.cacheKey("othertask", "diffchecksum",
                facts.projectionJson(), BenchJudgeService.judgePinWithModel(JUDGE_FLOW, JUDGE_MODEL)));
        Assertions.assertNotEquals(key, service.cacheKey("taskhash1", "otherdiff",
                facts.projectionJson(), BenchJudgeService.judgePinWithModel(JUDGE_FLOW, JUDGE_MODEL)));
        Assertions.assertNotEquals(key, service.cacheKey("taskhash1", "diffchecksum",
                "{}", BenchJudgeService.judgePinWithModel(JUDGE_FLOW, JUDGE_MODEL)));
        Assertions.assertNotEquals(key, service.cacheKey("taskhash1", "diffchecksum",
                facts.projectionJson(), BenchJudgeService.judgePinWithModel("judge@2", "m")));
    }

    @Test
    void lookupReturnsParsedVerdictAndBrokenEntryIsAMiss() {
        String key = cacheKey();
        Mockito.when(cacheRepository.findByTaskHashAndJudgeFlow(key, JUDGE_FLOW))
                .thenReturn(Optional.of(BenchJudgeCacheEntity.builder()
                        .taskHash(key).judgeFlow(JUDGE_FLOW)
                        .verdict("[{\"key\": \"ось\", \"score\": 4}]")
                        .build()));
        Assertions.assertEquals(4.0, service.lookup(key, JUDGE_FLOW).orElseThrow().getFirst().score());
        Assertions.assertTrue(service.lookup(null, JUDGE_FLOW).isEmpty());

        Mockito.when(cacheRepository.findByTaskHashAndJudgeFlow("sha256:broken", JUDGE_FLOW))
                .thenReturn(Optional.of(BenchJudgeCacheEntity.builder()
                        .taskHash("sha256:broken").verdict("{broken").build()));
        Assertions.assertTrue(service.lookup("sha256:broken", JUDGE_FLOW).isEmpty());
    }

    @Test
    void saveReplacesExistingEntry() {
        String key = cacheKey();
        Mockito.when(cacheRepository.findByTaskHashAndJudgeFlow(key, JUDGE_FLOW))
                .thenReturn(Optional.of(BenchJudgeCacheEntity.builder().taskHash(key).build()))
                .thenReturn(Optional.empty());

        service.save(key, JUDGE_FLOW,
                List.of(new JudgeOutRecord("ось", 5.0, null, null, null, null, null)));

        Mockito.verify(cacheRepository).deleteByTaskHashAndJudgeFlow(key, JUDGE_FLOW);
        ArgumentCaptor<BenchJudgeCacheEntity> captor = ArgumentCaptor.forClass(BenchJudgeCacheEntity.class);
        Mockito.verify(cacheRepository).save(captor.capture());
        Assertions.assertEquals(key, captor.getValue().getTaskHash());
        Assertions.assertEquals(NOW, captor.getValue().getCreatedAt());
        Assertions.assertTrue(captor.getValue().getVerdict().contains("ось"));
    }

    @Test
    void invalidateDeletesByCompositeKeyAndSkipsBlank() {
        service.invalidate("sha256:abc", JUDGE_FLOW);
        Mockito.verify(cacheRepository).deleteByTaskHashAndJudgeFlow("sha256:abc", JUDGE_FLOW);
        service.invalidate(" ", JUDGE_FLOW);
        Mockito.verify(cacheRepository, Mockito.never())
                .deleteByTaskHashAndJudgeFlow(Mockito.isNull(), Mockito.any());
    }

    @Test
    void judgePinWithModelDefaults() {
        Assertions.assertEquals("judge-flow@1.0@default", BenchJudgeService.judgePinWithModel(JUDGE_FLOW, null));
        Assertions.assertEquals("judge-flow@1.0@m", BenchJudgeService.judgePinWithModel(JUDGE_FLOW, "m"));
    }

    // ── конвейер клетки ───────────────────────────────────────────────────────

    @Test
    void cacheHitFinishesCellWithoutJudgeRun() {
        Mockito.when(cacheRepository.findByTaskHashAndJudgeFlow(cacheKey(), JUDGE_FLOW))
                .thenReturn(Optional.of(BenchJudgeCacheEntity.builder()
                        .verdict(BenchJudgeOut.toJson(List.of(new JudgeOutRecord("ось", 5.0, null, null, null, null, null))))
                        .build()));

        Assertions.assertTrue(service.evaluate(cell));

        ArgumentCaptor<BenchCellEntity> captor = ArgumentCaptor.forClass(BenchCellEntity.class);
        Mockito.verify(suiteRepository).saveCell(captor.capture());
        Assertions.assertEquals(BenchCellStatus.DONE, captor.getValue().getStatus());
        Assertions.assertTrue(captor.getValue().isJudgeCacheHit());
        Assertions.assertFalse(captor.getValue().isJudgeFailed());
        Assertions.assertEquals(cacheKey(), captor.getValue().getJudgePackHash());
        Assertions.assertTrue(captor.getValue().getJudgeOut().contains("ось"));
        Mockito.verify(executionStartUseCase, Mockito.never()).createRun(Mockito.any(), Mockito.any());
    }

    @Test
    void cacheMissLaunchesJudgeRunWithPackAndDeterministicBranch() {
        RunEntity judgeRun = run(JUDGE_RUN_ID, RunStatus.CREATED);
        Mockito.<RunEntity>when(executionStartUseCase.createRun(Mockito.any(), Mockito.isNull()))
                .thenReturn(judgeRun);
        Mockito.when(suiteRepository.casLinkCellJudgeRun(CELL_ID, JUDGE_RUN_ID)).thenReturn(1);

        Assertions.assertTrue(service.evaluate(cell));

        ArgumentCaptor<CreateRunCommand> captor = ArgumentCaptor.forClass(CreateRunCommand.class);
        Mockito.verify(executionStartUseCase).createRun(captor.capture(), Mockito.isNull());
        CreateRunCommand command = captor.getValue();
        Assertions.assertEquals(RunLaunchSource.BENCHMARK.apiValue(), command.launchSource());
        Assertions.assertEquals(JUDGE_FLOW, command.flowCanonicalName());
        Assertions.assertEquals(JUDGE_MODEL, command.runModel());
        Assertions.assertEquals("skip_all_gates", command.gateMode());
        Assertions.assertEquals(BenchWorkBranches.judgeWorkBranch(SUITE_ID, CELL_ID, 1), command.workBranch());
        List<String> fileNames = command.userFiles().stream().map(UserFilePayload::name).toList();
        Assertions.assertEquals(List.of("task-snapshot.yaml", "diff-candidate.txt", "facts.json"), fileNames);
        Mockito.verify(runLauncher).startWithBasePin(JUDGE_RUN_ID, BASE_SHA);
        Mockito.verify(suiteRepository).saveCell(Mockito.argThat(fresh ->
                cacheKey().equals(fresh.getJudgePackHash()) && fresh.getStatus() == BenchCellStatus.EVALUATING));
    }

    @Test
    void judgePackSplitsAttachmentsIntoSeparateFiles() {
        config = new BenchSuiteConfig(
                BenchSuiteConfig.SCHEMA, List.of(),
                Map.of(TASK_ID.toString(), new BenchSuiteConfig.TaskSnapshot(
                        "fix-budget", "Fix budget rounding", "main",
                        BASE_SHA, "taskhash1", "сделай хорошо",
                        List.of(new BenchSuiteConfig.Attachment("spec.md", "c3BlYw=="),
                                new BenchSuiteConfig.Attachment("Sheet1.data.csv", "MSwy")))),
                new BenchSuiteConfig.Judge(JUDGE_FLOW, "1.0", JUDGE_MODEL));
        suite.setConfigJson(BenchSuiteConfig.write(config));
        Mockito.<RunEntity>when(executionStartUseCase.createRun(Mockito.any(), Mockito.isNull()))
                .thenReturn(run(JUDGE_RUN_ID, RunStatus.CREATED));
        Mockito.when(suiteRepository.casLinkCellJudgeRun(CELL_ID, JUDGE_RUN_ID)).thenReturn(1);

        Assertions.assertTrue(service.evaluate(cell));

        ArgumentCaptor<CreateRunCommand> captor = ArgumentCaptor.forClass(CreateRunCommand.class);
        Mockito.verify(executionStartUseCase).createRun(captor.capture(), Mockito.isNull());
        List<UserFilePayload> files = captor.getValue().userFiles();
        Assertions.assertEquals(
                List.of("task-snapshot.yaml", "spec.md", "Sheet1.data.csv", "diff-candidate.txt", "facts.json"),
                files.stream().map(UserFilePayload::name).toList());
        Assertions.assertEquals("c3BlYw==", files.get(1).contentBase64());
        String snapshot = new String(
                Base64.getDecoder().decode(files.getFirst().contentBase64()), StandardCharsets.UTF_8);
        Assertions.assertTrue(snapshot.contains("task_key: \"fix-budget\""), snapshot);
        Assertions.assertTrue(snapshot.contains("- \"spec.md\""), snapshot);
        Assertions.assertFalse(snapshot.contains("c3BlYw=="), snapshot);
    }

    @Test
    void judgePackHydratesAttachmentBytesFromTable() {
        // новый формат config_json: только имена, байты живут в benchmark_suite_task_attachments
        config = new BenchSuiteConfig(
                BenchSuiteConfig.SCHEMA, List.of(),
                Map.of(TASK_ID.toString(), new BenchSuiteConfig.TaskSnapshot(
                        "fix-budget", "Fix budget rounding", "main",
                        BASE_SHA, "taskhash1", "сделай хорошо",
                        List.of(new BenchSuiteConfig.Attachment("spec.md", null)))),
                new BenchSuiteConfig.Judge(JUDGE_FLOW, "1.0", JUDGE_MODEL));
        suite.setConfigJson(BenchSuiteConfig.write(config));
        Mockito.when(suiteRepository.findSuiteTaskAttachments(SUITE_ID, TASK_ID))
                .thenReturn(List.of(new BenchSuiteRepository.SuiteTaskAttachment(
                        SUITE_ID, TASK_ID, "spec.md", "c3BlYw==")));
        Mockito.<RunEntity>when(executionStartUseCase.createRun(Mockito.any(), Mockito.isNull()))
                .thenReturn(run(JUDGE_RUN_ID, RunStatus.CREATED));
        Mockito.when(suiteRepository.casLinkCellJudgeRun(CELL_ID, JUDGE_RUN_ID)).thenReturn(1);

        Assertions.assertTrue(service.evaluate(cell));

        ArgumentCaptor<CreateRunCommand> captor = ArgumentCaptor.forClass(CreateRunCommand.class);
        Mockito.verify(executionStartUseCase).createRun(captor.capture(), Mockito.isNull());
        List<UserFilePayload> files = captor.getValue().userFiles();
        Assertions.assertEquals("spec.md", files.get(1).name());
        Assertions.assertEquals("c3BlYw==", files.get(1).contentBase64());
    }

    @Test
    void judgePackCapsAttachmentsToRunFileLimit() {
        List<BenchSuiteConfig.Attachment> meta = new java.util.ArrayList<>();
        List<BenchSuiteRepository.SuiteTaskAttachment> rows = new java.util.ArrayList<>();
        for (int index = 1; index <= 9; index++) {
            meta.add(new BenchSuiteConfig.Attachment("spec-" + index + ".md", null));
            rows.add(new BenchSuiteRepository.SuiteTaskAttachment(
                    SUITE_ID, TASK_ID, "spec-" + index + ".md", "eA=="));
        }
        config = new BenchSuiteConfig(
                BenchSuiteConfig.SCHEMA, List.of(),
                Map.of(TASK_ID.toString(), new BenchSuiteConfig.TaskSnapshot(
                        "fix-budget", "Fix budget rounding", "main",
                        BASE_SHA, "taskhash1", "сделай хорошо", meta)),
                new BenchSuiteConfig.Judge(JUDGE_FLOW, "1.0", JUDGE_MODEL));
        suite.setConfigJson(BenchSuiteConfig.write(config));
        Mockito.when(suiteRepository.findSuiteTaskAttachments(SUITE_ID, TASK_ID)).thenReturn(rows);
        Mockito.<RunEntity>when(executionStartUseCase.createRun(Mockito.any(), Mockito.isNull()))
                .thenReturn(run(JUDGE_RUN_ID, RunStatus.CREATED));
        Mockito.when(suiteRepository.casLinkCellJudgeRun(CELL_ID, JUDGE_RUN_ID)).thenReturn(1);

        Assertions.assertTrue(service.evaluate(cell));

        ArgumentCaptor<CreateRunCommand> captor = ArgumentCaptor.forClass(CreateRunCommand.class);
        Mockito.verify(executionStartUseCase).createRun(captor.capture(), Mockito.isNull());
        List<String> names = captor.getValue().userFiles().stream().map(UserFilePayload::name).toList();
        // snapshot + 7 вложений + diff + facts = 10 (ран отклоняет больше)
        Assertions.assertEquals(10, names.size());
        Assertions.assertTrue(names.contains("spec-7.md"));
        Assertions.assertFalse(names.contains("spec-8.md"));
    }

    // ── эталон reference/ в паке судьи ───────────────────────────────────────

    private static String etalonBase64() {
        return Base64.getEncoder().encodeToString("эталон".getBytes(StandardCharsets.UTF_8));
    }

    /** Судья получает и вложения, и эталон (строки с префиксом reference/), с правилом чеклиста в промпте. */
    @Test
    void judgePackIncludesReferenceFilesAndPromptRule() {
        config = new BenchSuiteConfig(
                BenchSuiteConfig.SCHEMA, List.of(),
                Map.of(TASK_ID.toString(), new BenchSuiteConfig.TaskSnapshot(
                        "fix-budget", "Fix budget rounding", "main",
                        BASE_SHA, "taskhash1", "сделай хорошо",
                        List.of(new BenchSuiteConfig.Attachment("spec.md", null),
                                new BenchSuiteConfig.Attachment("reference/etalon.md", null)))),
                new BenchSuiteConfig.Judge(JUDGE_FLOW, "1.0", JUDGE_MODEL));
        suite.setConfigJson(BenchSuiteConfig.write(config));
        Mockito.when(suiteRepository.findSuiteTaskAttachments(SUITE_ID, TASK_ID))
                .thenReturn(List.of(
                        new BenchSuiteRepository.SuiteTaskAttachment(SUITE_ID, TASK_ID, "spec.md", "c3BlYw=="),
                        new BenchSuiteRepository.SuiteTaskAttachment(
                                SUITE_ID, TASK_ID, "reference/etalon.md", etalonBase64())));
        Mockito.<RunEntity>when(executionStartUseCase.createRun(Mockito.any(), Mockito.isNull()))
                .thenReturn(run(JUDGE_RUN_ID, RunStatus.CREATED));
        Mockito.when(suiteRepository.casLinkCellJudgeRun(CELL_ID, JUDGE_RUN_ID)).thenReturn(1);

        Assertions.assertTrue(service.evaluate(cell));

        ArgumentCaptor<CreateRunCommand> captor = ArgumentCaptor.forClass(CreateRunCommand.class);
        Mockito.verify(executionStartUseCase).createRun(captor.capture(), Mockito.isNull());
        List<UserFilePayload> files = captor.getValue().userFiles();
        // '/' запрещён user-file контуром рана: эталон приезжает флэттнутым reference__*
        Assertions.assertEquals(
                List.of("task-snapshot.yaml", "spec.md", "reference__etalon.md", "diff-candidate.txt", "facts.json"),
                files.stream().map(UserFilePayload::name).toList());
        Assertions.assertEquals(etalonBase64(), files.get(2).contentBase64());
        Assertions.assertTrue(
                captor.getValue().featureRequest().contains("Эталонное решение приложено файлами reference__*"),
                captor.getValue().featureRequest());
        Assertions.assertTrue(
                captor.getValue().featureRequest().contains("сравнивать похожесть кода нельзя"),
                captor.getValue().featureRequest());
    }

    /** Legacy-конфиг с инлайн-эталоном (строк в таблице нет): судья всё равно его получает. */
    @Test
    void judgePackLegacyConfigIncludesInlineReference() {
        config = new BenchSuiteConfig(
                BenchSuiteConfig.SCHEMA, List.of(),
                Map.of(TASK_ID.toString(), new BenchSuiteConfig.TaskSnapshot(
                        "fix-budget", "Fix budget rounding", "main",
                        BASE_SHA, "taskhash1", "сделай хорошо",
                        List.of(new BenchSuiteConfig.Attachment("spec.md", "c3BlYw=="),
                                new BenchSuiteConfig.Attachment("reference/etalon.md", etalonBase64())))),
                new BenchSuiteConfig.Judge(JUDGE_FLOW, "1.0", JUDGE_MODEL));
        suite.setConfigJson(BenchSuiteConfig.write(config));
        Mockito.<RunEntity>when(executionStartUseCase.createRun(Mockito.any(), Mockito.isNull()))
                .thenReturn(run(JUDGE_RUN_ID, RunStatus.CREATED));
        Mockito.when(suiteRepository.casLinkCellJudgeRun(CELL_ID, JUDGE_RUN_ID)).thenReturn(1);

        Assertions.assertTrue(service.evaluate(cell));

        ArgumentCaptor<CreateRunCommand> captor = ArgumentCaptor.forClass(CreateRunCommand.class);
        Mockito.verify(executionStartUseCase).createRun(captor.capture(), Mockito.isNull());
        List<UserFilePayload> files = captor.getValue().userFiles();
        Assertions.assertEquals(
                List.of("task-snapshot.yaml", "spec.md", "reference__etalon.md", "diff-candidate.txt", "facts.json"),
                files.stream().map(UserFilePayload::name).toList());
        Assertions.assertTrue(
                captor.getValue().featureRequest().contains("файлами reference__*"),
                captor.getValue().featureRequest());
    }

    /** Кап пака судьи считает эталон вместе с вложениями: snapshot + 7 + diff + facts = 10. */
    @Test
    void judgePackCapsReferenceTogetherWithAttachments() {
        List<BenchSuiteConfig.Attachment> meta = new java.util.ArrayList<>();
        List<BenchSuiteRepository.SuiteTaskAttachment> rows = new java.util.ArrayList<>();
        for (int index = 1; index <= 6; index++) {
            meta.add(new BenchSuiteConfig.Attachment("spec-" + index + ".md", null));
            rows.add(new BenchSuiteRepository.SuiteTaskAttachment(
                    SUITE_ID, TASK_ID, "spec-" + index + ".md", "eA=="));
        }
        meta.add(new BenchSuiteConfig.Attachment("reference/etalon-1.md", null));
        meta.add(new BenchSuiteConfig.Attachment("reference/etalon-2.md", null));
        rows.add(new BenchSuiteRepository.SuiteTaskAttachment(
                SUITE_ID, TASK_ID, "reference/etalon-1.md", "eA=="));
        rows.add(new BenchSuiteRepository.SuiteTaskAttachment(
                SUITE_ID, TASK_ID, "reference/etalon-2.md", "eA=="));
        config = new BenchSuiteConfig(
                BenchSuiteConfig.SCHEMA, List.of(),
                Map.of(TASK_ID.toString(), new BenchSuiteConfig.TaskSnapshot(
                        "fix-budget", "Fix budget rounding", "main",
                        BASE_SHA, "taskhash1", "сделай хорошо", List.copyOf(meta))),
                new BenchSuiteConfig.Judge(JUDGE_FLOW, "1.0", JUDGE_MODEL));
        suite.setConfigJson(BenchSuiteConfig.write(config));
        Mockito.when(suiteRepository.findSuiteTaskAttachments(SUITE_ID, TASK_ID)).thenReturn(rows);
        Mockito.<RunEntity>when(executionStartUseCase.createRun(Mockito.any(), Mockito.isNull()))
                .thenReturn(run(JUDGE_RUN_ID, RunStatus.CREATED));
        Mockito.when(suiteRepository.casLinkCellJudgeRun(CELL_ID, JUDGE_RUN_ID)).thenReturn(1);

        Assertions.assertTrue(service.evaluate(cell));

        ArgumentCaptor<CreateRunCommand> captor = ArgumentCaptor.forClass(CreateRunCommand.class);
        Mockito.verify(executionStartUseCase).createRun(captor.capture(), Mockito.isNull());
        List<String> names = captor.getValue().userFiles().stream().map(UserFilePayload::name).toList();
        // snapshot + 6 вложений + 1 эталон (кап 7) + diff + facts = 10; второй эталон срезан
        Assertions.assertEquals(10, names.size());
        Assertions.assertTrue(names.contains("reference__etalon-1.md"));
        Assertions.assertFalse(names.contains("reference__etalon-2.md"));
    }

    /** Провал сбора фактов ≠ пустой дифф: судья вслепую не запускается, кэш не читается/не пишется. */
    @Test
    void factsCollectionFailureRetriesThenGivesUpAsJudgeFailed() {
        Mockito.when(factsCollector.collect(Mockito.any()))
                .thenThrow(new ru.hgd.sdlc.domain.shared.ValidationException("Failed to read git diff"));

        // попытки 1-2: ретраи (клетка EVALUATING, judge-рана нет), 3-я: judge_failed=true + DONE
        Assertions.assertTrue(service.evaluate(cell));
        Assertions.assertTrue(service.evaluate(cell));
        Assertions.assertTrue(service.evaluate(cell));

        Assertions.assertEquals(BenchCellStatus.DONE, cell.getStatus());
        Assertions.assertTrue(cell.isJudgeFailed());
        Assertions.assertEquals("facts-error", cell.getJudgePackHash());
        Mockito.verify(executionStartUseCase, Mockito.never()).createRun(Mockito.any(), Mockito.any());
        Mockito.verify(cacheRepository, Mockito.never())
                .findByTaskHashAndJudgeFlow(Mockito.any(), Mockito.any());
        Mockito.verify(cacheRepository, Mockito.never()).save(Mockito.any());
    }

    @Test
    void judgeLinkLossCancelsOrphanRun() {
        Mockito.<RunEntity>when(executionStartUseCase.createRun(Mockito.any(), Mockito.isNull()))
                .thenReturn(run(JUDGE_RUN_ID, RunStatus.CREATED));
        Mockito.when(suiteRepository.casLinkCellJudgeRun(CELL_ID, JUDGE_RUN_ID)).thenReturn(0);

        Assertions.assertTrue(service.evaluate(cell));

        Mockito.verify(executionCancelUseCase).cancelRun(JUDGE_RUN_ID, null);
        Mockito.verify(runLauncher, Mockito.never()).startWithBasePin(Mockito.any(), Mockito.any());
    }

    @Test
    void judgePlanningFailureRetriesWithoutJudgeFailed() {
        Mockito.<RunEntity>when(executionStartUseCase.createRun(Mockito.any(), Mockito.isNull()))
                .thenThrow(new ru.hgd.sdlc.domain.shared.ValidationException("no flow"));

        Assertions.assertTrue(service.evaluate(cell));

        Mockito.verify(suiteRepository, Mockito.never()).saveCell(Mockito.argThat(BenchCellEntity::isJudgeFailed));
        // ретрай-скип: judge_run_id сброшен, клетка остаётся EVALUATING
        // (saveCell вызывается и для фиксации packHash до запуска — оба захода без judge_run_id)
        Mockito.verify(suiteRepository, Mockito.atLeastOnce()).saveCell(Mockito.argThat(fresh ->
                fresh.getStatus() == BenchCellStatus.EVALUATING && fresh.getJudgeRunId() == null));
    }

    @Test
    void verdictSuccessCompletesCellAndSavesCache() throws Exception {
        cell.setJudgeRunId(JUDGE_RUN_ID);
        cell.setJudgePackHash("sha256:key");
        Mockito.when(runRepository.findById(JUDGE_RUN_ID))
                .thenReturn(Optional.of(run(JUDGE_RUN_ID, RunStatus.COMPLETED)));
        stubVerdictArtifact("[{\"key\": \"ось\", \"score\": 4}]");

        Assertions.assertTrue(service.evaluate(cell));

        Mockito.verify(suiteRepository).saveCell(Mockito.argThat(fresh ->
                fresh.getStatus() == BenchCellStatus.DONE
                        && !fresh.isJudgeFailed()
                        && fresh.getJudgeOut() != null));
        ArgumentCaptor<BenchJudgeCacheEntity> cacheCaptor = ArgumentCaptor.forClass(BenchJudgeCacheEntity.class);
        Mockito.verify(cacheRepository).save(cacheCaptor.capture());
        Assertions.assertEquals("sha256:key", cacheCaptor.getValue().getTaskHash());
        Assertions.assertEquals(JUDGE_FLOW, cacheCaptor.getValue().getJudgeFlow());
        Assertions.assertEquals(4.0, BenchJudgeOut.parseJson(cacheCaptor.getValue().getVerdict()).getFirst().score());
    }

    @Test
    void judgeRunFailureRetriesTwiceThenGivesUpWithJudgeFailed() {
        // два первых провала — ретраи (judge_run_id сбрасывается, judge_failed не ставится)
        runOneFailureCycle();
        runOneFailureCycle();
        // третий провал: бюджет (1 + 2 ретрая) исчерпан → judge_failed=true + DONE
        BenchCellEntity thirdCell = cellWithJudgeRun();
        Mockito.when(suiteRepository.findCellById(CELL_ID)).thenReturn(Optional.of(thirdCell));

        Assertions.assertTrue(service.evaluate(thirdCell));

        Mockito.verify(suiteRepository, Mockito.description("последний цикл даёт judge_failed=true"))
                .saveCell(Mockito.argThat(fresh ->
                        fresh.getStatus() == BenchCellStatus.DONE && fresh.isJudgeFailed()));
    }

    @Test
    void judgeRunStillRunningWaits() {
        cell.setJudgeRunId(JUDGE_RUN_ID);
        RunEntity judgeRun = run(JUDGE_RUN_ID, RunStatus.RUNNING);
        judgeRun.setCreatedAt(NOW);
        Mockito.when(runRepository.findById(JUDGE_RUN_ID)).thenReturn(Optional.of(judgeRun));

        Assertions.assertFalse(service.evaluate(cell));
        Mockito.verify(suiteRepository, Mockito.never()).saveCell(Mockito.any());
    }

    @Test
    void stuckJudgeRunIsCancelledAfterTimeout() {
        cell.setJudgeRunId(JUDGE_RUN_ID);
        RunEntity judgeRun = run(JUDGE_RUN_ID, RunStatus.RUNNING);
        judgeRun.setCreatedAt(NOW.minusSeconds(7200 + 60));
        Mockito.when(runRepository.findById(JUDGE_RUN_ID)).thenReturn(Optional.of(judgeRun));

        Assertions.assertTrue(service.evaluate(cell));
        Mockito.verify(executionCancelUseCase).cancelRun(JUDGE_RUN_ID, null);
    }

    @Test
    void missingTaskSnapshotFailsCell() {
        suite.setConfigJson("{ \"schema\": \"bench-suite/2\", \"variants\": [], \"tasks\": {} }");

        Assertions.assertTrue(service.evaluate(cell));

        Mockito.verify(suiteRepository).saveCell(Mockito.argThat(fresh ->
                fresh.getStatus() == BenchCellStatus.FAILED
                        && BenchJudgeService.ERROR_CONFIG_MISSING.equals(fresh.getErrorCode())));
    }

    /** Финальность рана обязана попадать в проекцию фактов: судья применяет run_not_finalized,
     *  кэш не выдаёт вердикт завершённого запуска незавершённому. */
    @Test
    void factsProjectionSeparatesFinalizedFromCrashedRuns() {
        WorkspaceFacts completed = new WorkspaceFacts(
                false, "completed", null, "sha", "diff", "checksum", false, false, 1, 1, 1);
        WorkspaceFacts crashed = new WorkspaceFacts(
                false, "crashed", "AGENT_EXECUTION_FAILED", "sha", "diff", "checksum", false, false, 1, 1, 1);
        Assertions.assertTrue(completed.projectionJson().contains("\"run_status\":\"completed\""),
                completed.projectionJson());
        Assertions.assertTrue(crashed.projectionJson().contains("\"run_error_code\":\"AGENT_EXECUTION_FAILED\""),
                crashed.projectionJson());
        Assertions.assertNotEquals(completed.projectionJson(), crashed.projectionJson());
    }

    // ── контракт судьи (judge.metrics) ───────────────────────────────────────

    private void contractConfig(String... keys) {
        List<BenchSuiteConfig.JudgeMetric> metrics = java.util.Arrays.stream(keys)
                .map(key -> new BenchSuiteConfig.JudgeMetric(key, "описание метрики " + key))
                .toList();
        config = new BenchSuiteConfig(
                BenchSuiteConfig.SCHEMA, List.of(),
                Map.of(TASK_ID.toString(), new BenchSuiteConfig.TaskSnapshot(
                        "fix-budget", "Fix budget rounding", "main",
                        BASE_SHA, "taskhash1", "сделай хорошо", List.of(), metrics)),
                new BenchSuiteConfig.Judge(JUDGE_FLOW, "1.0", JUDGE_MODEL));
        suite.setConfigJson(BenchSuiteConfig.write(config));
    }

    private CreateRunCommand launchCapturedCommand() {
        Mockito.<RunEntity>when(executionStartUseCase.createRun(Mockito.any(), Mockito.isNull()))
                .thenReturn(run(JUDGE_RUN_ID, RunStatus.CREATED));
        Mockito.when(suiteRepository.casLinkCellJudgeRun(CELL_ID, JUDGE_RUN_ID)).thenReturn(1);
        Assertions.assertTrue(service.evaluate(cell));
        ArgumentCaptor<CreateRunCommand> captor = ArgumentCaptor.forClass(CreateRunCommand.class);
        Mockito.verify(executionStartUseCase).createRun(captor.capture(), Mockito.isNull());
        return captor.getValue();
    }

    @Test
    void contractPromptFixesMetricsAndListsThem() {
        contractConfig("Тесты", "Стиль");
        CreateRunCommand command = launchCapturedCommand();

        Assertions.assertTrue(command.featureRequest().contains("фиксирован контрактом ниже"),
                command.featureRequest());
        Assertions.assertTrue(command.featureRequest().contains("РОВНО эти ключи"), command.featureRequest());
        Assertions.assertTrue(command.featureRequest().contains("- Тесты — описание метрики Тесты"),
                command.featureRequest());
        Assertions.assertFalse(command.featureRequest().contains("задаёшь ТЫ"), command.featureRequest());

        String snapshot = new String(Base64.getDecoder().decode(command.userFiles().getFirst().contentBase64()),
                StandardCharsets.UTF_8);
        Assertions.assertTrue(snapshot.contains("judge_metrics:"), snapshot);
        Assertions.assertTrue(snapshot.contains("key: \"Тесты\""), snapshot);
        Assertions.assertTrue(snapshot.contains("what: \"описание метрики Тесты\""), snapshot);
    }

    /** Без контракта промпт и снимок не меняются: динамический режим жив (правило эталона — всегда). */
    @Test
    void dynamicPromptAndSnapshotStayContractFree() {
        CreateRunCommand command = launchCapturedCommand();

        Assertions.assertTrue(command.featureRequest().contains("задаёшь ТЫ"), command.featureRequest());
        Assertions.assertFalse(command.featureRequest().contains("фиксирован контрактом"),
                command.featureRequest());
        Assertions.assertTrue(command.featureRequest().contains("файлами reference__*"),
                command.featureRequest());
        String snapshot = new String(Base64.getDecoder().decode(command.userFiles().getFirst().contentBase64()),
                StandardCharsets.UTF_8);
        Assertions.assertFalse(snapshot.contains("judge_metrics"), snapshot);
    }

    /** Вердикт с чужим набором ключей = провал попытки: ретрай, кэш не пишется. */
    @Test
    void contractMismatchVerdictRetriesWithoutJudgeFailed() throws Exception {
        contractConfig("Тесты", "Стиль");
        cell.setJudgeRunId(JUDGE_RUN_ID);
        cell.setJudgePackHash("sha256:key");
        Mockito.when(runRepository.findById(JUDGE_RUN_ID))
                .thenReturn(Optional.of(run(JUDGE_RUN_ID, RunStatus.COMPLETED)));
        stubVerdictArtifact("[{\"key\": \"Стиль\", \"score\": 4}, {\"key\": \"Лишняя\", \"score\": 3}]");

        Assertions.assertTrue(service.evaluate(cell));

        Assertions.assertEquals(BenchCellStatus.EVALUATING, cell.getStatus());
        Assertions.assertNull(cell.getJudgeRunId());
        Assertions.assertFalse(cell.isJudgeFailed());
        Mockito.verify(cacheRepository, Mockito.never()).save(Mockito.any());
    }

    @Test
    void contractMatchingVerdictCompletesCellAndCaches() throws Exception {
        contractConfig("Тесты");
        cell.setJudgeRunId(JUDGE_RUN_ID);
        cell.setJudgePackHash("sha256:key");
        Mockito.when(runRepository.findById(JUDGE_RUN_ID))
                .thenReturn(Optional.of(run(JUDGE_RUN_ID, RunStatus.COMPLETED)));
        stubVerdictArtifact("[{\"key\": \"Тесты\", \"score\": 4}]");

        Assertions.assertTrue(service.evaluate(cell));

        Assertions.assertEquals(BenchCellStatus.DONE, cell.getStatus());
        Assertions.assertFalse(cell.isJudgeFailed());
        Mockito.verify(cacheRepository).save(Mockito.any());
    }

    /** Кэш-вердикт чужим набором ключей = промах: судейский ран запускается заново. */
    @Test
    void cacheHitWithContractMismatchLaunchesJudgeRun() {
        contractConfig("Тесты");
        Mockito.when(cacheRepository.findByTaskHashAndJudgeFlow(cacheKey(), JUDGE_FLOW))
                .thenReturn(Optional.of(BenchJudgeCacheEntity.builder()
                        .verdict("[{\"key\": \"Другая ось\", \"score\": 5}]")
                        .build()));
        Mockito.<RunEntity>when(executionStartUseCase.createRun(Mockito.any(), Mockito.isNull()))
                .thenReturn(run(JUDGE_RUN_ID, RunStatus.CREATED));
        Mockito.when(suiteRepository.casLinkCellJudgeRun(CELL_ID, JUDGE_RUN_ID)).thenReturn(1);

        Assertions.assertTrue(service.evaluate(cell));

        Mockito.verify(executionStartUseCase).createRun(Mockito.any(), Mockito.isNull());
        Assertions.assertEquals(BenchCellStatus.EVALUATING, cell.getStatus());
        Mockito.verify(suiteRepository, Mockito.never())
                .saveCell(Mockito.argThat(BenchCellEntity::isJudgeCacheHit));
    }

    @Test
    void cacheHitWithContractMatchFinishesCellWithoutRun() {
        contractConfig("Тесты");
        Mockito.when(cacheRepository.findByTaskHashAndJudgeFlow(cacheKey(), JUDGE_FLOW))
                .thenReturn(Optional.of(BenchJudgeCacheEntity.builder()
                        .verdict("[{\"key\": \"Тесты\", \"score\": 5}]")
                        .build()));

        Assertions.assertTrue(service.evaluate(cell));

        Assertions.assertEquals(BenchCellStatus.DONE, cell.getStatus());
        Assertions.assertTrue(cell.isJudgeCacheHit());
        Mockito.verify(executionStartUseCase, Mockito.never()).createRun(Mockito.any(), Mockito.any());
    }

    // ── извлечение вердикта ───────────────────────────────────────────────────

    @Test
    void collectTerminalExtractsVerdictFromArtifactByChecksum() throws Exception {
        stubVerdictArtifact("[{\"key\": \"ось\", \"score\": 4}]");
        BenchJudgeService.JudgeOutcome outcome = service.collectTerminal(run(JUDGE_RUN_ID, RunStatus.COMPLETED));
        Assertions.assertFalse(outcome.failed());
        Assertions.assertEquals(4.0, outcome.verdict().getFirst().score());
    }

    @Test
    void collectTerminalMissingArtifactFails() {
        Mockito.when(artifactVersionRepository.findFirstByRunIdAndArtifactKeyOrderByCreatedAtDesc(
                Mockito.any(), Mockito.any())).thenReturn(Optional.empty());
        BenchJudgeService.JudgeOutcome outcome = service.collectTerminal(run(JUDGE_RUN_ID, RunStatus.COMPLETED));
        Assertions.assertEquals(BenchJudgeService.REASON_VERDICT_MISSING, outcome.failureReason());
    }

    @Test
    void collectTerminalChecksumMismatchFails() {
        Path path = Path.of("/ws/judge-out.json");
        Mockito.when(artifactVersionRepository.findFirstByRunIdAndArtifactKeyOrderByCreatedAtDesc(
                JUDGE_RUN_ID, "judge-out.json")).thenReturn(Optional.of(artifact(path)));
        Mockito.when(workspaceFs.fileChecksumOrNull(path)).thenReturn("other");
        Assertions.assertEquals(BenchJudgeService.REASON_VERDICT_CHECKSUM_MISMATCH,
                service.collectTerminal(run(JUDGE_RUN_ID, RunStatus.COMPLETED)).failureReason());
    }

    @Test
    void perAttemptProjectVerdictReadsCurrentBytesDespiteStoredChecksumDrift() throws Exception {
        Path path = Path.of("/ws/judge-out.json");
        RunEntity judgeRun = run(JUDGE_RUN_ID, RunStatus.COMPLETED);
        judgeRun.setCheckpointMode("PER_ATTEMPT");
        ArtifactVersionEntity version = artifact(path);
        version.setScope(ArtifactScope.PROJECT);
        ActiveArtifactVersionResolver active = Mockito.mock(ActiveArtifactVersionResolver.class);
        ReflectionTestUtils.setField(service, "activeArtifactVersions", active);
        Mockito.when(active.latestActiveByKey(JUDGE_RUN_ID, "judge-out.json"))
                .thenReturn(Optional.of(version));
        Mockito.when(workspaceFs.fileChecksumOrNull(path)).thenReturn("current-bytes-have-different-checksum");
        byte[] current = "[{\"key\": \"ось\", \"score\": 5}]".getBytes(StandardCharsets.UTF_8);
        Mockito.when(workspacePort.readFileSecurely(Mockito.eq(path.getParent()), Mockito.eq(path),
                Mockito.anyLong())).thenReturn(new WorkspacePort.SecureReadResult(current.length, current));

        BenchJudgeService.JudgeOutcome outcome = service.collectTerminal(judgeRun);

        Assertions.assertFalse(outcome.failed());
        Assertions.assertEquals(5.0, outcome.verdict().getFirst().score());
    }

    @Test
    void perAttemptRunScopedVerdictStillRejectsChecksumDrift() throws Exception {
        Path path = Path.of("/ws/judge-out.json");
        RunEntity judgeRun = run(JUDGE_RUN_ID, RunStatus.COMPLETED);
        judgeRun.setCheckpointMode("PER_ATTEMPT");
        ArtifactVersionEntity version = artifact(path);
        version.setScope(ArtifactScope.RUN);
        ActiveArtifactVersionResolver active = Mockito.mock(ActiveArtifactVersionResolver.class);
        ReflectionTestUtils.setField(service, "activeArtifactVersions", active);
        Mockito.when(active.latestActiveByKey(JUDGE_RUN_ID, "judge-out.json"))
                .thenReturn(Optional.of(version));
        Mockito.when(workspaceFs.fileChecksumOrNull(path)).thenReturn("different");

        Assertions.assertEquals(BenchJudgeService.REASON_VERDICT_CHECKSUM_MISMATCH,
                service.collectTerminal(judgeRun).failureReason());
        Mockito.verify(workspacePort, Mockito.never()).readFileSecurely(Mockito.any(), Mockito.any(), Mockito.anyLong());
    }

    @Test
    void collectTerminalInvalidVerdictFails() throws Exception {
        stubVerdictArtifact("[{\"key\": \"ось\", \"score\": 9}]");
        BenchJudgeService.JudgeOutcome outcome = service.collectTerminal(run(JUDGE_RUN_ID, RunStatus.COMPLETED));
        Assertions.assertTrue(outcome.failed());
        Assertions.assertTrue(outcome.failureReason().startsWith("verdict_invalid"));
    }

    @Test
    void collectTerminalNonCompletedRunFailsWithRunStatus() {
        Assertions.assertEquals("judge_run_failed",
                service.collectTerminal(run(JUDGE_RUN_ID, RunStatus.FAILED)).failureReason());
    }

    @Test
    void collectTerminalNonTerminalRunIsNull() {
        Assertions.assertNull(service.collectTerminal(run(JUDGE_RUN_ID, RunStatus.RUNNING)));
    }

    @Test
    void truncateDiffFallsBackToUtf8Boundary() {
        // «ы» = 2 байта UTF-8: (5MB / 2 + 10) символов → 5MB + 20 байт, лимит превышен
        String multibyte = "ы".repeat(5 * 1024 * 1024 / 2 + 10);
        String truncated = BenchJudgeService.truncateDiff(multibyte);
        Assertions.assertTrue(truncated.endsWith("[truncated: file limit exceeded]\n"));
        Assertions.assertTrue(truncated.getBytes(StandardCharsets.UTF_8).length <= 5 * 1024 * 1024);
        // нет U+FFFD от разреза посреди мультибайтной последовательности
        Assertions.assertFalse(truncated.contains("�"));
    }

    // ── хелперы ───────────────────────────────────────────────────────────────

    private void runOneFailureCycle() {
        BenchCellEntity cycleCell = cellWithJudgeRun();
        Mockito.when(runRepository.findById(JUDGE_RUN_ID))
                .thenReturn(Optional.of(run(JUDGE_RUN_ID, RunStatus.FAILED)));
        Mockito.when(suiteRepository.findCellById(CELL_ID)).thenReturn(Optional.of(cycleCell));
        Assertions.assertTrue(service.evaluate(cycleCell));
        Mockito.verify(suiteRepository, Mockito.never()).saveCell(Mockito.argThat(BenchCellEntity::isJudgeFailed));
    }

    private BenchCellEntity cellWithJudgeRun() {
        return BenchCellEntity.builder()
                .id(CELL_ID).suiteId(SUITE_ID).variantKey("cand-a").taskId(TASK_ID).attempt(1)
                .status(BenchCellStatus.EVALUATING).runId(RUN_ID)
                .judgeRunId(JUDGE_RUN_ID).judgePackHash("sha256:key").build();
    }

    private void stubVerdictArtifact(String content) throws Exception {
        Path path = Path.of("/ws/judge-out.json");
        Mockito.when(artifactVersionRepository.findFirstByRunIdAndArtifactKeyOrderByCreatedAtDesc(
                JUDGE_RUN_ID, "judge-out.json")).thenReturn(Optional.of(artifact(path)));
        Mockito.when(workspaceFs.fileChecksumOrNull(path)).thenReturn(VERDICT_SHA);
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        Mockito.when(workspacePort.readFileSecurely(Mockito.eq(path.getParent()), Mockito.eq(path),
                Mockito.anyLong()))
                .thenReturn(new WorkspacePort.SecureReadResult(bytes.length, bytes));
    }

    private static ArtifactVersionEntity artifact(Path path) {
        ArtifactVersionEntity artifact = new ArtifactVersionEntity();
        artifact.setRunId(JUDGE_RUN_ID);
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
