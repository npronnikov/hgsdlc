package ru.hgd.sdlc.benchmark.dispatch;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.benchmark.port.out.BenchSuiteRepository;
import ru.hgd.sdlc.application.benchmark.suite.BenchDispatchJob;
import ru.hgd.sdlc.application.benchmark.suite.BenchGatePolicyService;
import ru.hgd.sdlc.application.benchmark.suite.BenchRunLauncher;
import ru.hgd.sdlc.application.benchmark.suite.BenchSuiteConfig;
import ru.hgd.sdlc.application.benchmark.suite.BenchSuiteService;
import ru.hgd.sdlc.application.benchmark.suite.BenchWorkBranches;
import ru.hgd.sdlc.application.execution.command.ApproveGateCommand;
import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.application.execution.command.UserFilePayload;
import ru.hgd.sdlc.application.execution.port.in.ExecutionApproveUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionCancelUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionStartUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectRepositoryRefRepository;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.benchmark.TxMocks;
import ru.hgd.sdlc.domain.auth.User;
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
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

class BenchDispatchJobTest {

    private static final UUID SUITE_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID PROJECT_ID = UUID.fromString("8f3c2a1e-6b0b-4c9a-9d2e-000000000001");
    private static final UUID TASK_ID = UUID.fromString("55555555-5555-5555-5555-555555555555");
    private static final UUID RUN_ID = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final UUID GATE_ID = UUID.fromString("33333333-3333-3333-3333-333333333333");
    private static final Instant NOW = Instant.parse("2026-09-11T10:00:00Z");
    private static final String BASE_SHA = "0123456789abcdef0123456789abcdef01234567";

    private final BenchSuiteRepository suiteRepository = Mockito.mock(BenchSuiteRepository.class);
    private final ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
    private final BenchRunLauncher runLauncher = Mockito.mock(BenchRunLauncher.class);
    private final ExecutionStartUseCase executionStartUseCase = Mockito.mock(ExecutionStartUseCase.class);
    private final ExecutionCancelUseCase executionCancelUseCase = Mockito.mock(ExecutionCancelUseCase.class);
    private final ProjectRepositoryRefRepository refRepository =
            Mockito.mock(ProjectRepositoryRefRepository.class);
    private final ExecutionApproveUseCase approveUseCase = Mockito.mock(ExecutionApproveUseCase.class);
    private final ExecutionGateInstanceRepository gateInstanceRepository =
            Mockito.mock(ExecutionGateInstanceRepository.class);
    private final BenchSuiteService suiteService = Mockito.mock(BenchSuiteService.class);
    private final ClockPort clockPort = Mockito.mock(ClockPort.class);

    private BenchDispatchJob job;
    private BenchSuiteEntity suite;
    private BenchCellEntity cell;

    @BeforeEach
    void setUp() {
        job = new BenchDispatchJob(
                suiteRepository, runRepository, runLauncher, executionStartUseCase,
                executionCancelUseCase, refRepository, approveUseCase, gateInstanceRepository,
                suiteService, clockPort, TxMocks.passthrough(), 30000L, 4);
        Mockito.when(clockPort.now()).thenReturn(NOW);
        suite = BenchSuiteEntity.builder()
                .id(SUITE_ID)
                .projectId(PROJECT_ID)
                .status(BenchSuiteStatus.RUNNING)
                .gates(BenchGatesMode.AUTO_APPROVE)
                .configJson(configJson(new BenchSuiteConfig.Attachment("spec.md", "c3BlYw==")))
                .build();
        cell = BenchCellEntity.builder()
                .id(UUID.randomUUID())
                .suiteId(SUITE_ID)
                .variantKey("cand-a")
                .taskId(TASK_ID)
                .attempt(1)
                .status(BenchCellStatus.PENDING)
                .build();
        Mockito.when(suiteRepository.findSuites(BenchSuiteStatus.RUNNING, null)).thenReturn(List.of(suite));
        Mockito.when(suiteRepository.findCellsBySuiteId(SUITE_ID)).thenReturn(List.of(cell));
        Mockito.when(suiteRepository.findCellsByStatusIn(
                List.of(BenchCellStatus.RUNNING, BenchCellStatus.EVALUATING))).thenReturn(List.of());
        Mockito.when(refRepository.findByProjectIdOrderByAliasAsc(PROJECT_ID))
                .thenReturn(List.of(repoEntity("main")));
        RunEntity run = new RunEntity();
        run.setId(RUN_ID);
        Mockito.<RunEntity>when(executionStartUseCase.createRun(Mockito.any(), Mockito.isNull()))
                .thenReturn(run);
    }

    private static String configJson(BenchSuiteConfig.Attachment... attachments) {
        BenchSuiteConfig config = new BenchSuiteConfig(
                BenchSuiteConfig.SCHEMA,
                List.of(new BenchSuiteConfig.Variant(0, "cand-a", "Кандидат A", "flow-a@1.0", "1.0", "model-x")),
                Map.of(TASK_ID.toString(), new BenchSuiteConfig.TaskSnapshot(
                        "fix-budget", "Fix budget rounding", "main", BASE_SHA, "taskhash1",
                        "сделай хорошо", List.of(attachments))),
                new BenchSuiteConfig.Judge("judge-flow@1.0", "1.0", null));
        return BenchSuiteConfig.write(config);
    }

    // ── подача клетки ─────────────────────────────────────────────────────────

    /** Новый формат: имена в config_json, байты — в таблице вложений (один запрос). */
    @Test
    void pendingCellHydratesAttachmentBytesFromTable() {
        suite.setConfigJson(configJson(new BenchSuiteConfig.Attachment("spec.md", null)));
        Mockito.when(suiteRepository.findSuiteTaskAttachments(SUITE_ID, TASK_ID))
                .thenReturn(List.of(new BenchSuiteRepository.SuiteTaskAttachment(
                        SUITE_ID, TASK_ID, "spec.md", "c3BlYw==")));
        Mockito.when(suiteRepository.casMarkCellRunning(cell.getId())).thenReturn(1);
        Mockito.when(suiteRepository.casLinkCellRun(cell.getId(), RUN_ID)).thenReturn(1);

        job.dispatchBenchCells();

        ArgumentCaptor<CreateRunCommand> captor = ArgumentCaptor.forClass(CreateRunCommand.class);
        Mockito.verify(executionStartUseCase).createRun(captor.capture(), Mockito.isNull());
        Assertions.assertEquals(List.of(new UserFilePayload("spec.md", "c3BlYw==")),
                captor.getValue().userFiles());
        Mockito.verify(runLauncher).startWithBasePin(RUN_ID, BASE_SHA);
    }

    /** Legacy-сьют дев-стенда: строк в таблице нет — байты читаются полным парсом config_json. */
    @Test
    void pendingCellFallsBackToInlineLegacyAttachments() {
        Mockito.when(suiteRepository.casMarkCellRunning(cell.getId())).thenReturn(1);
        Mockito.when(suiteRepository.casLinkCellRun(cell.getId(), RUN_ID)).thenReturn(1);

        job.dispatchBenchCells();

        ArgumentCaptor<CreateRunCommand> captor = ArgumentCaptor.forClass(CreateRunCommand.class);
        Mockito.verify(executionStartUseCase).createRun(captor.capture(), Mockito.isNull());
        CreateRunCommand command = captor.getValue();
        Assertions.assertEquals(RunLaunchSource.BENCHMARK.apiValue(), command.launchSource());
        Assertions.assertEquals("flow-a@1.0", command.flowCanonicalName());
        Assertions.assertEquals("сделай хорошо", command.featureRequest());
        Assertions.assertEquals("model-x", command.runModel());
        Assertions.assertEquals(BenchWorkBranches.cellWorkBranch(SUITE_ID, cell.getId(), 1), command.workBranch());
        Assertions.assertEquals("main", command.flowRepositoryAlias());
        Assertions.assertEquals(Map.of("main", "main"), command.repositoryBranchOverrides());
        Assertions.assertEquals(List.of(new UserFilePayload("spec.md", "c3BlYw==")), command.userFiles());
        Mockito.verify(runLauncher).startWithBasePin(RUN_ID, BASE_SHA);
    }

    /** Задача без вложений: ни таблицы, ни полного парса — пустой пак. */
    @Test
    void pendingCellWithoutAttachmentsBuildsEmptyPack() {
        suite.setConfigJson(configJson());
        Mockito.when(suiteRepository.casMarkCellRunning(cell.getId())).thenReturn(1);
        Mockito.when(suiteRepository.casLinkCellRun(cell.getId(), RUN_ID)).thenReturn(1);

        job.dispatchBenchCells();

        ArgumentCaptor<CreateRunCommand> captor = ArgumentCaptor.forClass(CreateRunCommand.class);
        Mockito.verify(executionStartUseCase).createRun(captor.capture(), Mockito.isNull());
        Assertions.assertEquals(List.of(), captor.getValue().userFiles());
        Mockito.verify(suiteRepository, Mockito.never())
                .findSuiteTaskAttachments(Mockito.any(), Mockito.any());
    }

    // ── эталон reference/ не попадает кандидату ──────────────────────────────

    /** Строки таблицы с префиксом reference/ (эталон) из пака кандидата вырезаются. */
    @Test
    void candidatePackFiltersReferencePrefixedRows() {
        suite.setConfigJson(configJson(
                new BenchSuiteConfig.Attachment("spec.md", null),
                new BenchSuiteConfig.Attachment("reference/etalon.md", null)));
        String etalon = java.util.Base64.getEncoder()
                .encodeToString("эталон".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        Mockito.when(suiteRepository.findSuiteTaskAttachments(SUITE_ID, TASK_ID))
                .thenReturn(List.of(
                        new BenchSuiteRepository.SuiteTaskAttachment(SUITE_ID, TASK_ID, "spec.md", "c3BlYw=="),
                        new BenchSuiteRepository.SuiteTaskAttachment(
                                SUITE_ID, TASK_ID, "reference/etalon.md", etalon)));
        Mockito.when(suiteRepository.casMarkCellRunning(cell.getId())).thenReturn(1);
        Mockito.when(suiteRepository.casLinkCellRun(cell.getId(), RUN_ID)).thenReturn(1);

        job.dispatchBenchCells();

        ArgumentCaptor<CreateRunCommand> captor = ArgumentCaptor.forClass(CreateRunCommand.class);
        Mockito.verify(executionStartUseCase).createRun(captor.capture(), Mockito.isNull());
        Assertions.assertEquals(List.of(new UserFilePayload("spec.md", "c3BlYw==")),
                captor.getValue().userFiles());
    }

    /** Legacy-полный парс конфига: имена reference/* кандидату тоже не отдаём. */
    @Test
    void candidatePackSkipsReferencePrefixedNamesFromLegacyConfig() {
        String etalon = java.util.Base64.getEncoder()
                .encodeToString("эталон".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        suite.setConfigJson(configJson(
                new BenchSuiteConfig.Attachment("spec.md", "c3BlYw=="),
                new BenchSuiteConfig.Attachment("reference/etalon.md", etalon)));
        Mockito.when(suiteRepository.casMarkCellRunning(cell.getId())).thenReturn(1);
        Mockito.when(suiteRepository.casLinkCellRun(cell.getId(), RUN_ID)).thenReturn(1);

        job.dispatchBenchCells();

        ArgumentCaptor<CreateRunCommand> captor = ArgumentCaptor.forClass(CreateRunCommand.class);
        Mockito.verify(executionStartUseCase).createRun(captor.capture(), Mockito.isNull());
        Assertions.assertEquals(List.of(new UserFilePayload("spec.md", "c3BlYw==")),
                captor.getValue().userFiles());
    }

    @Test
    void casLossSkipsRunCreation() {
        Mockito.when(suiteRepository.casMarkCellRunning(cell.getId())).thenReturn(0);

        job.dispatchBenchCells();

        Mockito.verify(executionStartUseCase, Mockito.never()).createRun(Mockito.any(), Mockito.any());
    }

    @Test
    void linkLossCancelsOrphanRun() {
        Mockito.when(suiteRepository.casMarkCellRunning(cell.getId())).thenReturn(1);
        Mockito.when(suiteRepository.casLinkCellRun(cell.getId(), RUN_ID)).thenReturn(0);

        job.dispatchBenchCells();

        Mockito.verify(executionCancelUseCase).cancelRun(RUN_ID, null);
        Mockito.verify(runLauncher, Mockito.never()).startWithBasePin(Mockito.any(), Mockito.any());
    }

    @Test
    void planningFailureFailsCell() {
        casTakesCellToRunning();
        Mockito.when(suiteRepository.findCellById(cell.getId())).thenReturn(Optional.of(cell));
        Mockito.<RunEntity>when(executionStartUseCase.createRun(Mockito.any(), Mockito.isNull()))
                .thenThrow(new ValidationException("no published flow"));

        job.dispatchBenchCells();

        ArgumentCaptor<BenchCellEntity> captor = ArgumentCaptor.forClass(BenchCellEntity.class);
        Mockito.verify(suiteRepository).saveCell(captor.capture());
        Assertions.assertEquals(BenchCellStatus.FAILED, captor.getValue().getStatus());
        Assertions.assertEquals(BenchDispatchJob.ERROR_PLANNING, captor.getValue().getErrorCode());
    }

    @Test
    void nonMainAliasIsRejectedAsPlanningError() {
        Mockito.when(refRepository.findByProjectIdOrderByAliasAsc(PROJECT_ID))
                .thenReturn(List.of(repoEntity("api")));
        casTakesCellToRunning();
        Mockito.when(suiteRepository.findCellById(cell.getId())).thenReturn(Optional.of(cell));

        job.dispatchBenchCells();

        Mockito.verify(suiteRepository).saveCell(Mockito.argThat(fresh ->
                fresh.getStatus() == BenchCellStatus.FAILED
                        && BenchDispatchJob.ERROR_PLANNING.equals(fresh.getErrorCode())));
    }

    // ── in-flight / гейты / рекавери ─────────────────────────────────────────

    @Test
    void inFlightCapStopsSubmission() {
        Mockito.when(suiteRepository.findCellsByStatusIn(
                List.of(BenchCellStatus.RUNNING, BenchCellStatus.EVALUATING)))
                .thenReturn(List.of(cellOfStatus(BenchCellStatus.RUNNING),
                        cellOfStatus(BenchCellStatus.RUNNING),
                        cellOfStatus(BenchCellStatus.RUNNING),
                        cellOfStatus(BenchCellStatus.EVALUATING)));

        job.dispatchBenchCells();

        Mockito.verify(executionStartUseCase, Mockito.never()).createRun(Mockito.any(), Mockito.any());
    }

    @Test
    void autoApproveClosesAwaitingGateFromSystemUser() {
        cell.setStatus(BenchCellStatus.RUNNING);
        cell.setRunId(RUN_ID);
        Mockito.when(gateInstanceRepository.findByRunIdInOrderByOpenedAtDesc(List.of(RUN_ID)))
                .thenReturn(List.of(gate(GateStatus.AWAITING_ASSIGNEE_DECISION)));

        job.dispatchBenchCells();

        ArgumentCaptor<User> userCaptor = ArgumentCaptor.forClass(User.class);
        Mockito.verify(approveUseCase).approveGate(Mockito.eq(GATE_ID), Mockito.any(), userCaptor.capture());
        Assertions.assertEquals(BenchGatePolicyService.SYSTEM_USERNAME, userCaptor.getValue().getUsername());
        Mockito.verify(approveUseCase).dispatchProcessRunStep(RUN_ID);
    }

    @Test
    void manualGatesAreNotAutoApproved() {
        suite.setGates(BenchGatesMode.MANUAL);
        cell.setStatus(BenchCellStatus.RUNNING);
        cell.setRunId(RUN_ID);
        Mockito.when(gateInstanceRepository.findByRunIdInOrderByOpenedAtDesc(List.of(RUN_ID)))
                .thenReturn(List.of(gate(GateStatus.AWAITING_ASSIGNEE_DECISION)));

        job.dispatchBenchCells();

        Mockito.verify(approveUseCase, Mockito.never()).approveGate(Mockito.any(), Mockito.any(), Mockito.any());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = GateStatus.class, names = {
            "REVIEW_IN_PROGRESS", "AWAITING_FINAL_ASSIGNEE_DECISION", "APPROVED", "CANCELLED"})
    void autoModeDoesNotBypassReviewOrReplayTerminalGates(GateStatus phase) {
        cell.setStatus(BenchCellStatus.RUNNING);
        cell.setRunId(RUN_ID);
        Mockito.when(gateInstanceRepository.findByRunIdInOrderByOpenedAtDesc(List.of(RUN_ID)))
                .thenReturn(List.of(gate(phase)));
        job.dispatchBenchCells();
        Mockito.verify(approveUseCase, Mockito.never()).approveGate(Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.verify(approveUseCase, Mockito.never()).dispatchProcessRunStep(Mockito.any());
    }

    @Test
    void failedValidationGateFailsCell() {
        cell.setStatus(BenchCellStatus.RUNNING);
        cell.setRunId(RUN_ID);
        Mockito.when(suiteRepository.findCellById(cell.getId())).thenReturn(Optional.of(cell));
        Mockito.when(gateInstanceRepository.findByRunIdInOrderByOpenedAtDesc(List.of(RUN_ID)))
                .thenReturn(List.of(gate(GateStatus.FAILED_VALIDATION)));

        job.dispatchBenchCells();

        Mockito.verify(suiteRepository).saveCell(Mockito.argThat(fresh ->
                fresh.getStatus() == BenchCellStatus.FAILED
                        && BenchDispatchJob.ERROR_GATE_AUTO_APPROVE_FAILED.equals(fresh.getErrorCode())));
    }

    @Test
    void stuckCreatedRunIsRedispatchedWithBasePin() {
        cell.setStatus(BenchCellStatus.RUNNING);
        cell.setRunId(RUN_ID);
        RunEntity run = new RunEntity();
        run.setId(RUN_ID);
        run.setStatus(RunStatus.CREATED);
        run.setCreatedAt(NOW.minusMillis(3 * 30000L));
        Mockito.when(runRepository.findById(RUN_ID)).thenReturn(Optional.of(run));

        job.dispatchBenchCells();

        Mockito.verify(runLauncher).startWithBasePin(RUN_ID, BASE_SHA);
    }

    @Test
    void historicalFatalCellDoesNotGagRevivedSuite() {
        // реран оживил сьют: историческая FAILED-клетка с фатальным кодом не должна глушить PENDING
        BenchCellEntity dead = BenchCellEntity.builder()
                .id(UUID.randomUUID()).suiteId(SUITE_ID).variantKey("cand-b")
                .taskId(TASK_ID).attempt(1)
                .status(BenchCellStatus.FAILED)
                .errorCode("WORKSPACE_CLEARED_BEFORE_COLLECTION")
                .build();
        BenchCellEntity pending = BenchCellEntity.builder()
                .id(UUID.randomUUID()).suiteId(SUITE_ID).variantKey("cand-a")
                .taskId(TASK_ID).attempt(1)
                .status(BenchCellStatus.PENDING).build();
        Mockito.when(suiteRepository.findCellsBySuiteId(SUITE_ID)).thenReturn(List.of(dead, pending));
        Mockito.when(suiteRepository.casMarkCellRunning(pending.getId())).thenReturn(1);
        Mockito.when(suiteRepository.casLinkCellRun(pending.getId(), RUN_ID)).thenReturn(1);

        job.dispatchBenchCells();

        Mockito.verify(suiteRepository, Mockito.never())
                .casSkipPendingCells(Mockito.any(), Mockito.any());
        Mockito.verify(executionStartUseCase).createRun(Mockito.any(), Mockito.isNull());
        Assertions.assertEquals(BenchSuiteStatus.RUNNING, suite.getStatus());
    }

    @Test
    void freshFatalResourceErrorStopsPlanningAndFailsSuite() {
        BenchCellEntity dead = BenchCellEntity.builder()
                .id(UUID.randomUUID()).suiteId(SUITE_ID).variantKey("cand-b")
                .taskId(TASK_ID).attempt(1)
                .status(BenchCellStatus.FAILED)
                .errorCode("WORKSPACE_CLEARED_BEFORE_COLLECTION")
                .build();
        BenchCellEntity pending = BenchCellEntity.builder()
                .id(UUID.randomUUID()).suiteId(SUITE_ID).variantKey("cand-c")
                .taskId(TASK_ID).attempt(1)
                .status(BenchCellStatus.PENDING).build();
        Mockito.when(suiteRepository.findCellsBySuiteId(SUITE_ID)).thenReturn(List.of(dead, pending));
        Mockito.when(suiteRepository.findSuiteByIdForUpdate(SUITE_ID)).thenReturn(Optional.of(suite));

        job.advanceSuiteFate(SUITE_ID, true);

        Mockito.verify(suiteRepository).casSkipPendingCells(SUITE_ID, BenchDispatchJob.ERROR_SUITE_FAILED);
        Assertions.assertEquals(BenchSuiteStatus.FAILED, suite.getStatus());
    }

    /** Пин #1: фатальная ветка — одна tx под локом сьюта, skip+FAILED атомарны. */
    @Test
    void fatalResourceFailureIsAtomicUnderSuiteLock() {
        BenchCellEntity dead = BenchCellEntity.builder()
                .id(UUID.randomUUID()).suiteId(SUITE_ID).variantKey("cand-b")
                .taskId(TASK_ID).attempt(1)
                .status(BenchCellStatus.FAILED)
                .errorCode("BUDGET_EXCEEDED")
                .build();
        Mockito.when(suiteRepository.findCellsBySuiteId(SUITE_ID)).thenReturn(List.of(dead));
        Mockito.when(suiteRepository.findSuiteByIdForUpdate(SUITE_ID)).thenReturn(Optional.of(suite));

        job.advanceSuiteFate(SUITE_ID, true);

        InOrder inOrder = Mockito.inOrder(suiteRepository);
        inOrder.verify(suiteRepository).findSuiteByIdForUpdate(SUITE_ID);
        inOrder.verify(suiteRepository).casSkipPendingCells(SUITE_ID, BenchDispatchJob.ERROR_SUITE_FAILED);
        inOrder.verify(suiteRepository).saveSuite(suite);
        // безлочное чтение не должно участвовать: рефакторинг назад открывал окно рерана
        Mockito.verify(suiteRepository, Mockito.never()).findSuiteById(Mockito.any());
        Assertions.assertEquals(BenchSuiteStatus.FAILED, suite.getStatus());
    }

    /** Уже терминальный сьют фатальная ветка не трогает (re-rerun сам реопенит). */
    @Test
    void fatalResourceFailureSkipsTerminalSuite() {
        suite.setStatus(BenchSuiteStatus.COMPLETED);
        BenchCellEntity dead = BenchCellEntity.builder()
                .id(UUID.randomUUID()).suiteId(SUITE_ID).variantKey("cand-b")
                .taskId(TASK_ID).attempt(1)
                .status(BenchCellStatus.FAILED)
                .errorCode("BUDGET_EXCEEDED")
                .build();
        Mockito.when(suiteRepository.findCellsBySuiteId(SUITE_ID)).thenReturn(List.of(dead));
        Mockito.when(suiteRepository.findSuiteByIdForUpdate(SUITE_ID)).thenReturn(Optional.of(suite));

        job.advanceSuiteFate(SUITE_ID, true);

        Mockito.verify(suiteRepository, Mockito.never()).casSkipPendingCells(Mockito.any(), Mockito.any());
        Assertions.assertEquals(BenchSuiteStatus.COMPLETED, suite.getStatus());
    }

    @Test
    void fatalCodeOnLiveCellStopsPlanningOnTick() {
        BenchCellEntity live = BenchCellEntity.builder()
                .id(UUID.randomUUID()).suiteId(SUITE_ID).variantKey("cand-b")
                .taskId(TASK_ID).attempt(1)
                .status(BenchCellStatus.RUNNING)
                .errorCode("WORKSPACE_CLEARED_BEFORE_COLLECTION")
                .build();
        Mockito.when(suiteRepository.findCellsBySuiteId(SUITE_ID)).thenReturn(List.of(live, cell));
        Mockito.when(suiteRepository.findSuiteByIdForUpdate(SUITE_ID)).thenReturn(Optional.of(suite));

        job.dispatchBenchCells();

        Mockito.verify(suiteRepository).casSkipPendingCells(SUITE_ID, BenchDispatchJob.ERROR_SUITE_FAILED);
        Mockito.verify(executionStartUseCase, Mockito.never()).createRun(Mockito.any(), Mockito.any());
        Assertions.assertEquals(BenchSuiteStatus.FAILED, suite.getStatus());
    }

    @Test
    void allTerminalCellsAdvanceSuite() {
        cell.setStatus(BenchCellStatus.DONE);
        Mockito.when(suiteRepository.findCellsBySuiteId(SUITE_ID)).thenReturn(List.of(cell));

        job.dispatchBenchCells();

        Mockito.verify(suiteService).advanceSuite(SUITE_ID);
    }

    @Test
    void unreadableConfigIsSkipped() {
        suite.setConfigJson("{broken");
        job.dispatchBenchCells();
        Mockito.verify(executionStartUseCase, Mockito.never()).createRun(Mockito.any(), Mockito.any());
    }

    // ── хелперы ───────────────────────────────────────────────────────────────

    // CAS-мок, моделирующий БД: взятие клетки переводит её строку в RUNNING
    private void casTakesCellToRunning() {
        Mockito.when(suiteRepository.casMarkCellRunning(cell.getId())).thenAnswer(invocation -> {
            cell.setStatus(BenchCellStatus.RUNNING);
            return 1;
        });
    }

    private static BenchCellEntity cellOfStatus(BenchCellStatus status) {
        return BenchCellEntity.builder().id(UUID.randomUUID()).suiteId(UUID.randomUUID()).status(status).build();
    }

    private static GateInstanceEntity gate(GateStatus status) {
        GateInstanceEntity gate = new GateInstanceEntity();
        gate.setId(GATE_ID);
        gate.setRunId(RUN_ID);
        gate.setGateKind(GateKind.HUMAN_APPROVAL);
        gate.setStatus(status);
        return gate;
    }

    private static ProjectRepositoryEntity repoEntity(String alias) {
        ProjectRepositoryEntity entity = new ProjectRepositoryEntity();
        entity.setAlias(alias);
        return entity;
    }
}
