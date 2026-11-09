package ru.hgd.sdlc.benchmark.dispatch;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.mock.mockito.SpyBean;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.service.GateReviewFinalizationService;
import ru.hgd.sdlc.application.execution.service.RuntimeCommandService;
import ru.hgd.sdlc.application.execution.command.ApproveGateCommand;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ConflictException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.reset;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.benchmark.port.out.BenchSuiteRepository;
import ru.hgd.sdlc.application.benchmark.port.result.SuiteDetailsView;
import ru.hgd.sdlc.application.benchmark.suite.BenchCellFinalizerService;
import ru.hgd.sdlc.application.benchmark.suite.BenchDispatchJob;
import ru.hgd.sdlc.application.benchmark.suite.BenchSuiteService;
import ru.hgd.sdlc.benchmark.rest.BenchmarkRestTestBase;
import ru.hgd.sdlc.domain.benchmark.BenchCellEntity;
import ru.hgd.sdlc.domain.benchmark.BenchCellStatus;
import ru.hgd.sdlc.domain.benchmark.BenchGatesMode;
import ru.hgd.sdlc.domain.benchmark.BenchSuiteEntity;
import ru.hgd.sdlc.domain.benchmark.BenchSuiteStatus;
import ru.hgd.sdlc.domain.benchmark.BenchTaskDiff;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Ручной тик джобов: подача клетки как системного BENCHMARK-рана + сквозной финализатор/судья. */
@Import(RuntimeIntegrationTestConfig.class)
class BenchDispatchRuntimeIntegrationTest extends BenchmarkRestTestBase {

    @Autowired
    private BenchDispatchJob dispatchJob;
    @Autowired
    private BenchCellFinalizerService finalizerService;
    @Autowired
    private BenchSuiteRepository suiteRepository;
    @Autowired
    private BenchSuiteService suiteService;

    @SpyBean
    private RunStateTxService gateTransitions;
    @Autowired
    private GateReviewFinalizationService gateFinalizer;
    @SpyBean
    private RuntimeCommandService commands;

    private UUID suiteId;
    private UUID cellAId;
    private UUID cellBId;

    @BeforeEach
    void setUp() {
        var remoteRepo = initGitRemoteRepoOnce();
        String repoUrl = remoteRepo.toUri().toString();
        configureRuntime(tempDir.resolve("workspace"), repoUrl);
        var project = createProject(repoUrl);
        createPublishedFlow("bench-cell-flow", terminalOnlyFlowYaml("bench-cell-flow"), "complete");
        createPublishedFlow("bench-judge-flow", terminalOnlyFlowYaml("bench-judge-flow"), "complete");
        var task = seedTask(project.getId(), "fix-budget", BenchTaskDiff.EASY, List.of());
        var suite = seedSuite(project,
                List.of(
                        variant(0, "cand-a", "Кандидат A", "bench-cell-flow@1.0", "1.0"),
                        variant(1, "cand-b", "Кандидат B", "bench-cell-flow@1.0", "1.0")),
                List.of(task),
                BenchGatesMode.MANUAL,
                "bench-judge-flow@1.0",
                "1.0");
        suiteId = suite.getId();
        cellAId = seedCell(suite, "cand-a", task, BenchCellStatus.PENDING, null).getId();
        cellBId = seedCell(suite, "cand-b", task, BenchCellStatus.PENDING, null).getId();
    }

    @ParameterizedTest
    @ValueSource(strings = { "normal", "retry", "recovery" })
    void autoBenchmarkClosesActualInitialApprovalWithoutReviewCycle(String completion) throws Exception {
        createPublishedFlow("bench-approval", """
                id: bench-approval
                version: "1.0"
                canonical_name: bench-approval@1.0
                title: Benchmark Approval
                description: System approval integration
                status: published
                start_node_id: review
                nodes:
                  - id: review
                    title: Review
                    type: human_approval
                    execution_context: []
                    assignee: DEV
                    on_approve:
                      transition: complete
                    on_rework:
                      transition: complete
                  - id: complete
                    title: Complete
                    type: terminal
                    execution_context: []
                """, "review");
        jdbcTemplate.update("UPDATE benchmark_suites SET config_json=REPLACE(config_json, 'bench-cell-flow@1.0', 'bench-approval@1.0') WHERE id=?", suiteId);
        dispatchJob.dispatchBenchCells();
        var cell = suiteRepository.findCellById(cellAId).orElseThrow();
        var gate = waitForGateStatus(cell.getRunId(), Duration.ofSeconds(30),
                ru.hgd.sdlc.domain.execution.GateStatus.AWAITING_ASSIGNEE_DECISION);
        jdbcTemplate.update("UPDATE benchmark_suites SET gates='AUTO_APPROVE' WHERE id=?", suiteId);
        if (!completion.equals("normal")) {
            doThrow(new ConflictException("version conflict after reserving the operation"))
                    .when(gateTransitions).approveGateDecision(any(), any());
            dispatchJob.dispatchBenchCells();
            var pending = gateInstanceRepository.findById(gate.getId()).orElseThrow();
            Assertions.assertTrue(pending.getResourceVersion() > gate.getResourceVersion());
            Assertions.assertTrue(parseJson(pending.getPayloadJson()).has("finalization_intent"));
            Assertions.assertEquals(RunStatus.WAITING_GATE, runRepository.findById(cell.getRunId()).orElseThrow().getStatus());
            reset(gateTransitions);
        }
        clearInvocations(commands);
        if (completion.equals("recovery")) {
            // The dispatcher has already read the open reserved gate when recovery wins the race.
            doAnswer(invocation -> {
                gateFinalizer.recoverPendingOutcomes();
                return invocation.callRealMethod();
            }).when(commands).approveGate(eq(gate.getId()), any(ApproveGateCommand.class), any(User.class));
        }
        dispatchJob.dispatchBenchCells();
        Assertions.assertEquals(ru.hgd.sdlc.domain.execution.GateStatus.APPROVED,
                gateInstanceRepository.findById(gate.getId()).orElseThrow().getStatus());
        Assertions.assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM gate_review_cycles WHERE gate_id=?", Integer.class, gate.getId()));
        Assertions.assertEquals("SYSTEM", parseJson(gateInstanceRepository.findById(gate.getId()).orElseThrow()
                .getPayloadJson()).path("decision_actor_type").asText());
        waitForRunStatus(cell.getRunId(), Duration.ofSeconds(10), RunStatus.COMPLETED);
        gateFinalizer.recoverPendingOutcomes();
        dispatchJob.dispatchBenchCells();
        if (completion.equals("recovery")) {
            verify(commands, times(1)).dispatchProcessRunStep(cell.getRunId(),
                    runRepository.findById(cell.getRunId()).orElseThrow().getDebugContinuationEpoch());
            verify(commands, never()).dispatchProcessRunStep(cell.getRunId());
        } else {
            verify(commands, times(1)).dispatchProcessRunStep(cell.getRunId());
            verify(commands, never()).dispatchProcessRunStep(eq(cell.getRunId()), anyLong());
        }
        Assertions.assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM node_executions WHERE run_id=? AND node_id='complete'", Integer.class, cell.getRunId()));
        Assertions.assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM idempotency_keys WHERE scope LIKE ? AND completed_at IS NOT NULL",
                Integer.class, "gate_review:approve:" + gate.getId() + ":%"));
    }

    @Test
    void dispatchTickSubmitsCellsAsSystemBenchmarkRuns() {
        dispatchJob.dispatchBenchCells();

        BenchCellEntity cellA = suiteRepository.findCellById(cellAId).orElseThrow();
        Assertions.assertEquals(BenchCellStatus.RUNNING, cellA.getStatus());
        Assertions.assertNotNull(cellA.getRunId());
        RunEntity run = waitForRunStatus(cellA.getRunId(), Duration.ofSeconds(60),
                RunStatus.COMPLETED, RunStatus.FAILED, RunStatus.CRASHED);
        Assertions.assertEquals(RunLaunchSource.BENCHMARK, run.getLaunchSource());
        Assertions.assertEquals("bench-cell-flow@1.0", run.getFlowCanonicalName());
        Assertions.assertTrue(run.getWorkBranch().startsWith("bench/"), run.getWorkBranch());
        Assertions.assertEquals("system", run.getCreatedBy());
        Map<String, Object> runRepo = jdbcTemplate.queryForMap(
                "SELECT target_branch FROM run_repositories WHERE run_id = ?", run.getId());
        Assertions.assertEquals("main", runRepo.get("TARGET_BRANCH"));
    }

    @Test
    void fullCycleFreezesMetricsAndEndsJudgeFailedWithoutArtifact() {
        dispatchJob.dispatchBenchCells();

        // обе клетки доходят до DONE: финализатор морозит метрики, судья ретраится ≤2 и сдаётся
        Assertions.assertTrue(waitForCellsDone(Duration.ofSeconds(120)), "cells did not finish");
        for (BenchCellEntity cell : suiteRepository.findCellsBySuiteId(suiteId)) {
            Assertions.assertEquals(BenchCellStatus.DONE, cell.getStatus(), "cell " + cell.getId());
            Assertions.assertTrue(cell.isJudgeFailed(), "judge without artifact must fail: " + cell.getId());
            Assertions.assertNull(cell.getJudgeOut());
            Assertions.assertNotNull(cell.getDurationMs());
            Assertions.assertFalse(cell.isJudgeCacheHit());
        }
        // судейские раны созданы и терминальны, ветка bench-judge/
        Integer judgeRuns = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM runs WHERE work_branch LIKE 'bench-judge/%'", Integer.class);
        Assertions.assertNotNull(judgeRuns);
        Assertions.assertTrue(judgeRuns >= 1, "judge runs expected");
        // судьба сюита — обе клетки терминальны (DONE)
        dispatchJob.dispatchBenchCells();
        BenchSuiteEntity suite = suiteRepository.findSuiteById(suiteId).orElseThrow();
        Assertions.assertEquals(BenchSuiteStatus.COMPLETED, suite.getStatus());
    }

    /**
     * Сквозной счастливый путь судьи: command-флоу сам пишет produced-артефакт
     * judge-out.json — платформа не затирает его отчётом, вердикт доезжает до клетки.
     * Затем judge/rerun: кэш сброшен, клетку подбирает финализатор, судья идёт заново.
     */
    @Test
    void fullCycleJudgeCommandDeliversVerdictThroughProducedArtifact() {
        createPublishedFlow("bench-judge-cmd", commandJudgeFlowYaml("bench-judge-cmd"), "verdict");
        // и колонка judge_flow, и замороженный снимок config_json — судейский ран строится по снимку
        jdbcTemplate.update("""
                        UPDATE benchmark_suites
                        SET judge_flow = 'bench-judge-cmd@1.0',
                            config_json = REPLACE(config_json, 'bench-judge-flow@1.0', 'bench-judge-cmd@1.0')
                        WHERE id = ?
                        """,
                suiteId);
        dispatchJob.dispatchBenchCells();

        Assertions.assertTrue(waitForCellsDone(Duration.ofSeconds(120)), "cells did not finish");
        BenchCellEntity first = null;
        for (BenchCellEntity cell : suiteRepository.findCellsBySuiteId(suiteId)) {
            Assertions.assertEquals(BenchCellStatus.DONE, cell.getStatus(), "cell " + cell.getId());
            Assertions.assertFalse(cell.isJudgeFailed(), "judge with artifact must succeed: " + cell.getId());
            Assertions.assertTrue(cell.getJudgeOut().contains("Корректность"), cell.getJudgeOut());
            Assertions.assertEquals(4.0,
                    BenchSuiteService.parseJudgeOut(cell.getJudgeOut()).getFirst().score());
            if (first == null || cell.getJudgeRunId() != null) {
                first = cell;
            }
        }
        // обе клетки на одном диффе: первый прогон — ран, второй — кэш-хит; в кэше одна запись
        Integer cacheRows = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM benchmark_judge_cache", Integer.class);
        Assertions.assertEquals(1, cacheRows);
        Assertions.assertNotNull(first.getJudgeRunId(), "at least one cell must run the judge for real");

        // judge/rerun: клетка не виснет в EVALUATING, финализатор реально перезапускает судью
        jdbcTemplate.update("UPDATE benchmark_suites SET status = 'RUNNING' WHERE id = ?", suiteId);
        UUID previousJudgeRun = first.getJudgeRunId();
        suiteService.rerunJudge(suiteId, first.getId(), "test");
        Assertions.assertTrue(waitForCellsDone(Duration.ofSeconds(120)), "cell did not re-finish");
        BenchCellEntity rerun = suiteRepository.findCellById(first.getId()).orElseThrow();
        Assertions.assertEquals(BenchCellStatus.DONE, rerun.getStatus());
        Assertions.assertFalse(rerun.isJudgeFailed(), rerun.getJudgeOut());
        Assertions.assertFalse(rerun.isJudgeCacheHit(), "invalidated cache must not hit");
        Assertions.assertNotEquals(previousJudgeRun, rerun.getJudgeRunId(), "judge must run again");
        Assertions.assertTrue(rerun.getJudgeOut().contains("Корректность"), rerun.getJudgeOut());

        // проекция токенов судьи: деталь читает token_usage_json без материализации полных ранов
        jdbcTemplate.update("UPDATE runs SET token_usage_json = ? WHERE id = ?",
                "{\"total_tokens\":15,\"known\":true}", rerun.getJudgeRunId());
        UUID rerunCellId = first.getId();
        SuiteDetailsView detail = suiteService.getSuite(suiteId);
        SuiteDetailsView.CellView cellView = detail.cells().stream()
                .filter(view -> view.id().equals(rerunCellId))
                .findFirst().orElseThrow();
        Assertions.assertEquals(15L, cellView.judge().tokens());
    }

    private boolean waitForCellsDone(Duration timeout) {
        long deadline = System.currentTimeMillis() + timeout.toMillis();
        while (System.currentTimeMillis() < deadline) {
            try {
                finalizerService.finalizePass();
            } catch (RuntimeException ignored) {
                // конкурентный тик @Scheduled-джоба — идемпотентно добьём следующим проходом
            }
            boolean allDone = suiteRepository.findCellsBySuiteId(suiteId).stream()
                    .allMatch(cell -> cell.getStatus().isTerminal());
            if (allDone) {
                return true;
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
    }

    private String terminalOnlyFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Terminal Flow
                description: Bench dispatch integration flow
                status: published
                start_node_id: complete
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: complete
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId);
    }

    /** Судья-команда: сам пишет вердикт в produced-артефакт (scope=project, CWD команды). */
    private String commandJudgeFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Command Judge Flow
                description: Bench judge writing judge-out.json itself
                status: published
                start_node_id: verdict
                failure_node_id: complete
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: verdict
                    title: Write verdict
                    type: command
                    checkpoint_before_run: false
                    execution_context: []
                    instruction: |
                      cat > judge-out.json <<'EOF'
                      [{"key":"Корректность","score":4.0,"comment":"ок"}]
                      EOF
                    produced_artifacts:
                      - scope: project
                        path: judge-out.json
                        required: true
                    expected_mutations: []
                    on_success:
                      transition: complete
                  - id: complete
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId);
    }
}
