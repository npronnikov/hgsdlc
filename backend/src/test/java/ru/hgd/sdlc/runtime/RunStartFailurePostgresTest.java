package ru.hgd.sdlc.runtime;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.application.execution.command.PurgeRunsBeforeCommand;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.service.*;
import ru.hgd.sdlc.application.execution.support.*;
import ru.hgd.sdlc.domain.execution.*;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig.ControllableTaskExecutor;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@Testcontainers(disabledWithoutDocker = true)
@DirtiesContext
class RunStartFailurePostgresTest extends RunScheduleRuntimeIntegrationTest {
    @Container static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");
    @DynamicPropertySource static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }
    @Autowired RuntimeCommandService commands;
    @Autowired RunLifecycleService lifecycle;
    @Autowired RunScheduleService schedules;
    @Autowired RunStateTxService state;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactions;
    @Autowired RunCleanupService cleanup;
    @Autowired RunCleanupTxService cleanupTx;
    @Autowired ExecutionNodeExecutionRepository nodes;
    @Autowired DebugWorkerEpochService workers;
    @Autowired RunWorkspaceBootstrap bootstrap;
    @SpyBean ControllableTaskExecutor executor;
    @SpyBean WorkspaceFs workspaceFs;
    @SpyBean WorkBranchService branches;
    @SpyBean LegacyRunStepService steps;

    @Override protected void resetRuntimeData() {
        jdbcTemplate.execute("TRUNCATE flows, runs CASCADE");
        super.resetRuntimeData();
    }
    @BeforeEach void acceptTasks() { executor.acceptSubmissions(); }

    private RunEntity create() {
        var schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.QUEUE_ONE);
        return commands.createRun(new CreateRunCommand(schedule.getProjectId(), "main", schedule.getFlowCanonicalName(),
                "start test", "run_console", "isolated_attempt_sessions", "local", "require_all_gates", null,
                Map.of(), List.of(), false, null, null, List.of("main"), Map.of(), "main", Map.of()), null);
    }
    private RunEntity fresh(RunEntity run) { return runRepository.findById(run.getId()).orElseThrow(); }
    private void assertStartCrash(RunEntity run, String code) {
        var saved = fresh(run);
        assertEquals(RunStatus.CRASHED, saved.getStatus());
        assertEquals(code, saved.getErrorCode());
        assertNotNull(saved.getFinishedAt());
        assertTrue(workers.isQuiescent(run.getId()));
        assertTrue(nodes.findByRunIdOrderByStartedAtAsc(run.getId()).isEmpty());
        assertTrue(auditEventRepository.findByRunIdOrderBySequenceNoAsc(run.getId()).stream()
                .anyMatch(e -> "run_crashed".equals(e.getEventType()) && e.getPayloadJson().contains(code)));
    }

    @Test void rejectedCommittedStartIsFinalAndDoesNotBlockNextRun() {
        var run = create();
        executor.rejectSubmissions("executor full");
        assertThrows(RejectedExecutionException.class, () -> commands.dispatchStartRun(run.getId()));
        assertStartCrash(run, RunStartFailure.REJECTED);
        assertNotEquals(run.getId(), create().getId());
        assertThrows(ConflictException.class, () -> lifecycle.resumeRun(run.getId()));
        assertThrows(ConflictException.class, () -> lifecycle.retryRun(run.getId(), null));
        assertThrows(ConflictException.class, () -> lifecycle.recoverCrashedRun(run.getId(), null));
        assertThrows(ConflictException.class, () -> state.resetCrashedRunForRecovery(run.getId(), "test"));
        commands.startRun(run.getId());
        assertStartCrash(run, RunStartFailure.REJECTED);
    }

    @Test void scheduledRejectedStartKeepsConsumedPendingAndPreviousCreationResult() {
        var schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.QUEUE_ONE);
        jdbcTemplate.update("update run_schedules set queue_one_pending=true where id=?", schedule.getId());
        executor.rejectSubmissions("executor full after capacity check");
        schedules.dispatchDueSchedule(schedule.getId(), Instant.now());
        var saved = schedules.list(schedule.getProjectId()).getFirst();
        assertFalse(saved.isQueueOnePending());
        assertEquals("crashed", saved.getLastRunStatus());
        assertNull(saved.getLastLaunchErrorCode());
        assertStartCrash(runRepository.findById(saved.getLastRunId()).orElseThrow(), RunStartFailure.REJECTED);
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void checkoutAndMandatoryFileErrorsCrashBeforeFirstNode(boolean checkout) {
        var run = create();
        if (checkout) {
            doThrow(new NodeFailureException("CHECKOUT_FAILED", "checkout failed")).when(branches)
                    .runGitCheckout(any(), any(RunRepositoryWorkspace.class));
        } else {
            doAnswer(call -> {
                if (call.getArgument(0, Path.class).getFileName().toString().equals("context-manifest.json")) {
                    throw new ValidationException("manifest write failed");
                }
                return call.callRealMethod();
            }).when(workspaceFs).writeFile(any(), any());
        }
        commands.dispatchStartRun(run.getId());
        assertStartCrash(run, RunStartFailure.WORKSPACE_UNUSABLE);
        verify(steps, never()).processRunStep(run.getId());
    }

    @Test void dotGitWithoutDurableBaselineCannotPassBootstrapReadiness() throws Exception {
        var run = create();
        var root = Path.of(run.getWorkspaceRoot()).resolve("main");
        java.nio.file.Files.createDirectories(root.resolve(".git"));
        commands.dispatchStartRun(run.getId());
        assertStartCrash(run, RunStartFailure.WORKSPACE_UNUSABLE);
        verify(steps, never()).processRunStep(run.getId());
    }

    @Test void duplicateSubmissionRegistersOneWorkerAndLateStartCannotReviveRun() {
        var run = create();
        var task = new AtomicReference<Runnable>();
        doAnswer(call -> { task.set(call.getArgument(0)); return null; }).when(executor).execute(any());
        commands.dispatchStartRun(run.getId());
        commands.dispatchStartRun(run.getId());
        verify(executor).execute(any());
        assertFalse(workers.isQuiescent(run.getId()));
        commands.cancelRun(run.getId(), null);
        task.get().run();
        assertEquals(RunStatus.CANCELLED, fresh(run).getStatus());
        assertTrue(workers.isQuiescent(run.getId()));
        verify(steps, never()).processRunStep(run.getId());
    }

    @Test void lateWorkerFailureDoesNotOverwriteConcurrentCancellation() throws Exception {
        var run = create();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(call -> {
            entered.countDown();
            assertTrue(release.await(10, TimeUnit.SECONDS));
            throw new ValidationException("late worker failure");
        }).when(steps).processRunStep(run.getId());
        try (var pool = Executors.newSingleThreadExecutor()) {
            doAnswer(call -> { pool.submit(call.getArgument(0, Runnable.class)); return null; }).when(executor).execute(any());
            commands.dispatchStartRun(run.getId());
            assertTrue(entered.await(10, TimeUnit.SECONDS));
            commands.cancelRun(run.getId(), null);
            release.countDown();
            pool.submit(() -> {}).get(15, TimeUnit.SECONDS);
        } finally { release.countDown(); }
        assertEquals(RunStatus.CANCELLED, fresh(run).getStatus());
    }

    @Test void restartClassifiesUnstartedRunsAndReturnsBenchmarkCandidatesToTheirDispatcher() {
        settingsService.updateAllowParallelRuns(true, "test");
        var created = create();
        var bootstrapping = create();
        state.markRunStarted(bootstrapping.getId(), Instant.now());
        var benchmarkCreated = create();
        var benchmarkRunning = create();
        jdbcTemplate.update("update runs set launch_source='BENCHMARK' where id in (?, ?)",
                benchmarkCreated.getId(), benchmarkRunning.getId());
        state.markRunStarted(benchmarkRunning.getId(), Instant.now());
        lifecycle.recoverActiveRuns();
        assertStartCrash(created, RunStartFailure.INTERRUPTED);
        assertStartCrash(bootstrapping, RunStartFailure.INTERRUPTED);
        assertEquals(RunStatus.CREATED, fresh(benchmarkCreated).getStatus());
        assertEquals(RunStatus.CREATED, fresh(benchmarkRunning).getStatus());
        verify(steps, never()).processRunStep(any());
    }

    @Test void cleanupWaitsForUncertainCreationCommitBeforeDecidingAbsence() throws Exception {
        var schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.SKIP);
        var plan = commands.prepareRun(new CreateRunCommand(schedule.getProjectId(), "main", schedule.getFlowCanonicalName(),
                "uncertain commit", "run_console", "isolated_attempt_sessions", "local", "require_all_gates", null,
                Map.of(), List.of(), false, null, null, List.of("main"), Map.of(), "main", Map.of()), null);
        var inserted = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var transaction = pool.submit(() -> new org.springframework.transaction.support.TransactionTemplate(transactions)
                    .execute(status -> {
                        var run = plan.persist();
                        inserted.countDown();
                        try { assertTrue(release.await(10, TimeUnit.SECONDS)); }
                        catch (InterruptedException e) { throw new RuntimeException(e); }
                        return run;
                    }));
            assertTrue(inserted.await(10, TimeUnit.SECONDS));
            var closed = pool.submit(plan::close);
            assertThrows(TimeoutException.class, () -> closed.get(200, TimeUnit.MILLISECONDS));
            release.countDown();
            var run = transaction.get(10, TimeUnit.SECONDS);
            closed.get(10, TimeUnit.SECONDS);
            assertTrue(java.nio.file.Files.isDirectory(Path.of(run.getWorkspaceRoot())));
            assertTrue(runRepository.findById(run.getId()).isPresent());
        } finally { release.countDown(); }
    }

    @Test void freshJvmRecoversRunsAfterProcessHaltWithSameDatabaseAndWorkspace() throws Exception {
        settingsService.updateAllowParallelRuns(true, "test");
        var created = create();
        var interrupted = create();
        runBackendProcess("halt", created.getId(), interrupted.getId());
        assertEquals(RunStatus.CREATED, fresh(created).getStatus());
        assertEquals(RunStatus.RUNNING, fresh(interrupted).getStatus());
        assertTrue(java.nio.file.Files.isDirectory(Path.of(interrupted.getWorkspaceRoot(), "main", ".git")));
        runBackendProcess("recover", created.getId(), interrupted.getId());
        assertStartCrash(created, RunStartFailure.INTERRUPTED);
        assertStartCrash(interrupted, RunStartFailure.INTERRUPTED);
    }

    private void runBackendProcess(String phase, UUID created, UUID interrupted) throws Exception {
        var classpath = new java.util.LinkedHashSet<String>();
        classpath.add(System.getProperty("java.class.path"));
        for (ClassLoader loader = getClass().getClassLoader(); loader != null; loader = loader.getParent()) {
            if (loader instanceof java.net.URLClassLoader urls) {
                for (var url : urls.getURLs()) classpath.add(Path.of(url.toURI()).toString());
            }
        }
        Path log = tempDir.resolve("backend-" + phase + ".log");
        Process process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Xmx512m", "-cp", String.join(java.io.File.pathSeparator, classpath),
                RunStartRestartProcess.class.getName(), POSTGRES.getJdbcUrl(), POSTGRES.getUsername(),
                POSTGRES.getPassword(), phase, created.toString(), interrupted.toString())
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            assertTrue(process.waitFor(60, TimeUnit.SECONDS), "Backend process did not finish: " + log);
            assertEquals(0, process.exitValue(), () -> {
                try { return java.nio.file.Files.readString(log); }
                catch (Exception e) { return log.toString(); }
            });
        } finally { if (process.isAlive()) process.destroyForcibly().waitFor(); }
    }

    @Test void startFailureCanBePurgedAndTransactionalRecheckRejectsAChangedCandidate() {
        var run = create();
        state.markRunStartCrashed(run.getId(), RunStartFailure.INTERRUPTED, "restart");
        var command = new PurgeRunsBeforeCommand(Instant.now().plusSeconds(1), false, "test");
        assertEquals(1, cleanup.purgeRunsBefore(command).candidateRunCount());
        assertTrue(runRepository.findById(run.getId()).isEmpty());
        assertFalse(java.nio.file.Files.exists(Path.of(run.getWorkspaceRoot())));
        var changed = create();
        assertThrows(ConflictException.class, () -> cleanupTx.purgeRunData(
                List.of(changed.getId()), List.of(), Instant.now()));
        assertTrue(runRepository.findById(changed.getId()).isPresent());
    }
}
