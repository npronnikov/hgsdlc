package ru.hgd.sdlc.runtime;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.util.AopTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.application.execution.command.PurgeRunsBeforeCommand;
import ru.hgd.sdlc.application.execution.exception.NodeFailureException;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Registration;
import ru.hgd.sdlc.application.execution.result.StepResult;
import ru.hgd.sdlc.application.execution.service.OwnedRunAdmission;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatchStages;
import ru.hgd.sdlc.application.execution.service.OwnedRunStartupRecovery;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopFinalizer;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopHandler;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopService;
import ru.hgd.sdlc.application.execution.service.OwnedRunWorkspacePreparation;
import ru.hgd.sdlc.application.execution.service.OwnedStepTransitions;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.RunCleanupService;
import ru.hgd.sdlc.application.execution.service.RunCleanupTxService;
import ru.hgd.sdlc.application.execution.service.RunCreationPreparationService;
import ru.hgd.sdlc.application.execution.service.WorkerScheduleTimers;
import ru.hgd.sdlc.application.execution.support.CheckpointService;
import ru.hgd.sdlc.application.execution.support.PreparedCheckpoint;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceBootstrap;
import ru.hgd.sdlc.application.execution.support.WorkspaceFs;
import ru.hgd.sdlc.application.settings.WorkerExecutionSettings;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.WorkerSchemaTestDatabase;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@SpringBootTest(classes = HgdSdlcApplication.class, properties = {
        "hgsdlc.worker.execution-profile-key=local", "catalog.seed.repo-url="
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import({RuntimeIntegrationTestConfig.class, RunStartFailurePostgresTest.RequirementsConfig.class})
@Testcontainers(disabledWithoutDocker = true)
@DirtiesContext
class RunStartFailurePostgresTest extends RuntimeIntegrationTestBase {
    private static final String PROFILE = "start-failure-pool";
    @Container static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");
    @TempDir static Path volume;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        var source = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        WorkerSchemaTestDatabase.migrate(source);
        WorkerSchemaTestDatabase.setQueuePollInterval(source, Duration.ofHours(1));
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("hgsdlc.worker.workspace-root", volume::toString);
    }

    @TestConfiguration
    static class RequirementsConfig {
        @Bean
        @Primary
        OwnedRunAdmission.PlacementRequirements placementRequirements(WorkerSettingQueries settings) {
            var snapshot = new WorkerExecutionSettings(settings::findById);
            return () -> new OwnedRunAdmission.Requirements(PROFILE, snapshot.revision().orElseThrow(),
                    WorkerScheduleTimers.heartbeatStaleAfter(settings::findById));
        }
    }

    @Autowired RunCreationPreparationService creation;
    @Autowired OwnedRunAdmission.PlacementRequirements requirements;
    @Autowired OwnedRunWorkspacePreparation preparation;
    @Autowired OwnedRunDispatchStages stages;
    @Autowired RunWorkerQueueRepository queue;
    @Autowired WorkerRegistryRepository registry;
    @Autowired OwnedRunStopService stops;
    @Autowired OwnedRunStopFinalizer stopFinalizer;
    @Autowired OwnedRunStartupRecovery startupRecovery;
    @Autowired OwnedStepTransitions stepTransitions;
    @SpyBean NodeExecutionTxService nodeTransactions;
    @SpyBean CheckpointService checkpoints;
    @Autowired ExecutionNodeExecutionRepository attempts;
    @Autowired PlatformTransactionManager transactions;
    @Autowired RunCleanupService cleanup;
    @Autowired RunCleanupTxService cleanupTx;
    @SpyBean RunWorkspaceBootstrap bootstrap;
    @SpyBean WorkspaceFs workspaceFs;
    private Identity owner;
    private UUID projectId;
    private String flow;

    @BeforeEach
    void configureLaunch() throws Exception {
        resetRuntimeData();
        jdbcTemplate.update("DELETE FROM run_workers WHERE worker_id <> 'worker_solo'");
        String remote = initGitRemoteRepoOnce().toUri().toString();
        configureRuntime(volume, remote);
        settingsService.updateAllowParallelRuns(true, "test");
        awaitWorkerSettingsApplied("worker_solo");
        projectId = createProject(remote).getId();
        flow = createPublishedFlow("current-start-failure", """
                id: current-start-failure
                version: "1.0"
                canonical_name: current-start-failure@1.0
                title: Start failure
                start_node_id: prepare
                failure_node_id: done
                nodes:
                  - id: prepare
                    title: Prepare
                    type: command
                    instruction: printf ready > result.txt
                    execution_context: []
                    on_success: {transition: done}
                  - id: done
                    title: Done
                    type: terminal
                    execution_context: []
                """, "prepare").getCanonicalName();
        owner = registerWorker("worker-1");
    }

    @Test
    void rejectedCommittedStartRemainsCreatedAndCanRetry() {
        var run = create();
        var rejected = new AtomicBoolean(true);
        var activities = new RunActivityRegistry();
        var dispatcher = dispatcher(owner, task -> {
            if (rejected.get()) {
                throw new RejectedExecutionException("executor full");
            }
            task.run();
        }, activities);
        dispatcher.wake(run.getId());

        var deferred = fresh(run);
        assertEquals(RunStatus.CREATED, deferred.getStatus());
        assertEquals(run.getResourceVersion(), deferred.getResourceVersion());
        assertNull(deferred.getErrorCode());
        assertTrue(attempts.findByRunIdOrderByStartedAtAsc(run.getId()).isEmpty());
        assertFalse(Files.exists(Path.of(run.getWorkspaceRoot())));
        assertEquals(0, auditCount(run.getId(), "run_failed"));
        assertEquals(0, auditCount(run.getId(), "run_crashed"));
        assertTrue(queue.findDispatchable(owner, run.getId()).isPresent());
        assertNotEquals(run.getId(), create().getId());

        rejected.set(false);
        dispatcher.wake(run.getId());
        assertEquals(RunStatus.COMPLETED, fresh(run).getStatus());
        assertEquals(2, attempts.findByRunIdOrderByStartedAtAsc(run.getId()).size());
        assertEquals(1, auditCount(run.getId(), "workspace_prepared"));
        dispatcher.wake(run.getId());
        assertEquals(2, attempts.findByRunIdOrderByStartedAtAsc(run.getId()).size());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void checkoutAndMandatoryFileErrorsFailBeforeFirstNode(boolean checkout) {
        var run = create();
        if (checkout) {
            doThrow(new ru.hgd.sdlc.application.execution.support.NodeFailureException("CHECKOUT_FAILED", "checkout failed"))
                    .when(bootstrap).checkoutFromPlan(any(), any(), any());
        } else {
            doAnswer(call -> {
                if (call.getArgument(0, Path.class).getFileName().toString().equals("context-manifest.json")) {
                    throw new ValidationException("manifest write failed");
                }
                return call.callRealMethod();
            }).when(workspaceFs).writeAtomicFile(any(), any());
        }
        assertFalse(preparation.prepare(fence(owner, run)));
        assertStartFailed(run, checkout ? "CHECKOUT_FAILED" : "WORKSPACE_PREPARATION_FAILED");
        verify(bootstrap, times(3)).prepareCheckoutPlan(any(), any());
    }

    @Test
    void dotGitWithoutDurableBaselineCannotPassBootstrapReadiness() throws Exception {
        var run = create();
        Path root = Path.of(run.getWorkspaceRoot());
        Files.createDirectories(root.resolve("main/.git"));
        assertFalse(preparation.prepare(fence(owner, run)));
        assertStartFailed(run, "CHECKOUT_FAILED");
        assertFalse(Files.exists(root.resolve(".hgsdlc/checkout-plan.json")));
        assertFalse(Files.exists(root.resolve(".hgsdlc/workspace-ready.json")));
    }

    @Test
    void duplicateSubmissionRegistersOneWorkerAndLateStartCannotReviveRun() {
        var run = create();
        var tasks = new ArrayDeque<Runnable>();
        var dispatcher = dispatcher(owner, tasks::add, new RunActivityRegistry());
        dispatcher.wake(run.getId());
        dispatcher.wake(run.getId());
        assertEquals(1, tasks.size());
        assertEquals(RunStatus.CREATED, fresh(run).getStatus());
        assertFalse(Files.exists(Path.of(run.getWorkspaceRoot())));

        stops.requestStop(run.getId(), null, locked -> {});
        assertEquals(RunStatus.STOPPING, fresh(run).getStatus());
        dispatcher.wake(run.getId());
        assertEquals(RunStatus.CANCELLED, fresh(run).getStatus());
        tasks.removeFirst().run();
        assertEquals(RunStatus.CANCELLED, fresh(run).getStatus());
        assertTrue(tasks.isEmpty());
        assertTrue(attempts.findByRunIdOrderByStartedAtAsc(run.getId()).isEmpty());
        assertFalse(Files.exists(Path.of(run.getWorkspaceRoot())));
        verify(bootstrap, never()).prepareCheckoutPlan(any(), any());
    }

    @Test
    void lateWorkerFailureDoesNotOverwriteConcurrentCancellation() throws Exception {
        var run = create();
        var running = startCommandAttempt(owner, run);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var pool = Executors.newSingleThreadExecutor()) {
            var result = pool.submit(() -> {
                entered.countDown();
                assertTrue(release.await(10, TimeUnit.SECONDS));
                return stepTransitions.finishOwnedFailure(running, new NodeFailureException("COMMAND_EXECUTION_FAILED",
                        "late worker failure", false));
            });
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                stops.requestStop(run.getId(), null, locked -> {});
                assertEquals(RunStatus.STOPPING, fresh(run).getStatus());
                release.countDown();
                assertEquals(StepResult.NO_CONFIRMED_ADVANCE, result.get(10, TimeUnit.SECONDS));
                assertTrue(stopFinalizer.finishStop(fence(owner, run)));
            } finally {
                release.countDown();
            }
        }
        assertEquals(RunStatus.CANCELLED, fresh(run).getStatus());
        assertEquals(NodeExecutionStatus.CANCELLED, attempts.findById(running.attemptId()).orElseThrow().getStatus());
        assertEquals(0, auditCount(run.getId(), "run_failed"));
        assertEquals(0, auditCount(run.getId(), "node_execution_failed"));
        assertEquals(1, auditCount(run.getId(), "run_cancelled"));
    }

    @Test
    void replacementPreservesUnstartedRunsAndPartialCheckoutButCrashesCommittedAttempt() throws Exception {
        var untouched = create();
        var partial = create();
        var plan = bootstrap.prepareCheckoutPlan(fence(owner, partial), partial);
        bootstrap.checkoutFromPlan(fence(owner, partial), partial, plan);
        Path partialRoot = Path.of(partial.getWorkspaceRoot());
        Path planPath = partialRoot.resolve(".hgsdlc/checkout-plan.json");
        var originalPlan = Files.readAllBytes(planPath);
        assertEquals(RunStatus.CREATED, fresh(partial).getStatus());
        assertTrue(Files.isDirectory(partialRoot.resolve("main/.git")));
        assertFalse(Files.exists(partialRoot.resolve(".hgsdlc/workspace-ready.json")));
        assertEquals(plan.baseShas().get("main"), runFixtureCommand(partialRoot.resolve("main"), "git", "rev-parse", "HEAD"));

        var interrupted = create();
        var running = startCommandAttempt(owner, interrupted);
        var benchmark = createBenchmark(owner);
        var neighbor = registerWorker("worker-2");
        var foreign = create();
        assertEquals(neighbor.workerId(), queue.findOwner(foreign.getId()).orElseThrow());
        var foreignAttempt = startCommandAttempt(neighbor, foreign);
        assertEquals(RunStatus.RUNNING, fresh(foreign).getStatus());

        var prior = registry.findByWorkerId(owner.workerId()).orElseThrow().registration();
        var replacement = new Identity(owner.workerId(), UUID.randomUUID());
        assertTrue(registry.replaceStarting(new Registration(replacement, prior.endpoint(), prior.workspaceRoot(),
                prior.executionProfileKey(), prior.capacity()), owner.incarnationId()));
        assertTrue(registry.recordSettingsApplied(replacement, requirements.current().settingsRevision(), 2));
        assertTrue(startupRecovery.reconcileBeforeReady(replacement));
        assertTrue(registry.markReady(replacement, requirements.current().settingsRevision()));

        assertEquals(RunStatus.CREATED, fresh(untouched).getStatus());
        assertFalse(Files.exists(Path.of(untouched.getWorkspaceRoot())));
        assertEquals(RunStatus.CREATED, fresh(partial).getStatus());
        assertArrayEquals(originalPlan, Files.readAllBytes(planPath));
        assertEquals(RunStatus.CRASHED, fresh(interrupted).getStatus());
        assertEquals("RUNTIME_CRASHED", fresh(interrupted).getErrorCode());
        assertNotNull(fresh(interrupted).getFinishedAt());
        assertEquals(NodeExecutionStatus.CRASHED, attempts.findById(running.attemptId()).orElseThrow().getStatus());
        assertEquals(1, auditCount(interrupted.getId(), "run_crashed"));
        assertEquals(RunStatus.CREATED, fresh(benchmark).getStatus());
        assertTrue(queue.findOwnedRun(replacement, benchmark.getId()).isPresent());
        assertTrue(queue.findDispatchable(replacement, benchmark.getId()).isEmpty());
        assertEquals(RunStatus.RUNNING, fresh(foreign).getStatus());
        assertEquals(NodeExecutionStatus.RUNNING, attempts.findById(foreignAttempt.attemptId()).orElseThrow().getStatus());
        assertTrue(queue.findOwnedRun(owner, partial.getId()).isEmpty());

        assertTrue(preparation.prepare(fence(replacement, partial)));
        assertEquals(RunStatus.QUEUED, fresh(partial).getStatus());
        assertArrayEquals(originalPlan, Files.readAllBytes(planPath));
        assertEquals(plan.baseShas().get("main"), runFixtureCommand(partialRoot.resolve("main"), "git", "rev-parse", "HEAD"));
        assertEquals(1, auditCount(partial.getId(), "workspace_prepared"));
        assertTrue(attempts.findByRunIdOrderByStartedAtAsc(partial.getId()).isEmpty());
    }

    @Test
    void uncertainCreationCommitsWithoutCreatingOrDeletingAWorkspaceInTheApi() throws Exception {
        var plan = creation.prepareRun(command("run_console"), null);
        var inserted = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var pool = Executors.newSingleThreadExecutor()) {
            var transaction = pool.submit(() -> new TransactionTemplate(transactions).execute(status -> {
                var run = plan.persist();
                inserted.countDown();
                try {
                    assertTrue(release.await(10, TimeUnit.SECONDS));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(interrupted);
                }
                return run;
            }));
            try {
                assertTrue(inserted.await(5, TimeUnit.SECONDS));
                assertTrue(runRepository.findById(plan.runId()).isEmpty());
                assertFalse(Files.exists(tempDir.resolve("worker-1/runs").resolve(plan.runId().toString())));
            } finally {
                release.countDown();
            }
            var run = transaction.get(10, TimeUnit.SECONDS);
            assertEquals(RunStatus.CREATED, fresh(run).getStatus());
            assertFalse(Files.exists(Path.of(run.getWorkspaceRoot())));
            assertTrue(preparation.prepare(fence(owner, run)));
            assertTrue(Files.isRegularFile(Path.of(run.getWorkspaceRoot(), ".hgsdlc/workspace-ready.json")));
        } finally {
            release.countDown();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void startFailureCanBePurgedAndTransactionalRecheckRejectsAChangedCandidate(boolean automatic) {
        var run = create();
        doThrow(new ValidationException("mandatory file failed")).when(workspaceFs).writeAtomicFile(any(), any());
        assertFalse(preparation.prepare(fence(owner, run)));
        assertStartFailed(run, "WORKSPACE_PREPARATION_FAILED");
        Path root = Path.of(run.getWorkspaceRoot());
        assertTrue(Files.exists(root));
        if (automatic) {
            assertEquals(1, cleanup.purgeExpired(Instant.now().plusSeconds(1), UUID.randomUUID(), java.util.function.Supplier::get)
                    .processed());
        } else {
            assertEquals(1, cleanup.purgeRunsBefore(new PurgeRunsBeforeCommand(Instant.now().plusSeconds(1), false, "test"))
                    .candidateRunCount());
        }
        assertTrue(runRepository.findById(run.getId()).isEmpty());
        assertTrue(Files.exists(root));
        assertEquals(root.toString(), jdbcTemplate.queryForObject("""
                SELECT path FROM workspace_cleanup_jobs WHERE worker_id=? AND target_kind='RUN' AND target_key=?
                """, String.class, owner.workerId(), run.getId().toString()));

        var changed = create();
        assertThrows(ConflictException.class, () -> cleanupTx.purgeRunData(List.of(changed.getId()), Instant.now(), false, "system"));
        assertEquals(RunStatus.CREATED, fresh(changed).getStatus());
        assertEquals(0, jdbcTemplate.queryForObject("SELECT count(*) FROM workspace_cleanup_jobs WHERE target_key=?",
                Integer.class, changed.getId().toString()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"cancel", "epoch", "version", "node", "clear", "delete"})
    void acceptedQueuedTaskCannotAdvanceItsStaleOwnerFence(String change) {
        var run = create();
        assertTrue(preparation.prepare(fence(owner, run)));
        var tasks = new ArrayDeque<Runnable>();
        var applied = new AtomicInteger();
        var dispatcher = new OwnedRunDispatcher(owner, queue, () -> true, tasks::add, work -> {
            applied.incrementAndGet();
            stages.advance(work);
        }, ignored -> {});
        dispatcher.wake(run.getId());
        assertEquals(1, tasks.size());
        switch (change) {
            case "cancel", "delete" -> {
                stops.requestStop(run.getId(), null, locked -> {});
                assertTrue(stopFinalizer.finishStop(fence(owner, run)));
                if ("delete".equals(change)) {
                    cleanupTx.purgeRunData(List.of(run.getId()), Instant.now(), false, "system");
                }
            }
            case "epoch" -> jdbcTemplate.update("UPDATE runs SET debug_continuation_epoch=3, resource_version=resource_version+1 WHERE id=?", run.getId());
            case "version" -> jdbcTemplate.update("UPDATE runs SET resource_version=resource_version+1 WHERE id=?", run.getId());
            case "node" -> jdbcTemplate.update("UPDATE runs SET current_node_id='done', resource_version=resource_version+1 WHERE id=?", run.getId());
            case "clear" -> jdbcTemplate.update("UPDATE runs SET cleared_at=now(), resource_version=resource_version+1 WHERE id=?", run.getId());
            default -> throw new AssertionError(change);
        }
        var afterChange = runRepository.findById(run.getId());
        tasks.removeFirst().run();
        assertEquals(0, applied.get());
        assertTrue(attempts.findByRunIdOrderByStartedAtAsc(run.getId()).isEmpty());
        if (afterChange.isPresent()) {
            var unchanged = fresh(run);
            assertEquals(afterChange.get().getResourceVersion(), unchanged.getResourceVersion());
            assertEquals(afterChange.get().getStatus(), unchanged.getStatus());
        } else {
            assertTrue(runRepository.findById(run.getId()).isEmpty());
        }
        boolean stillDispatchable = List.of("epoch", "version", "node").contains(change);
        assertEquals(stillDispatchable, queue.findDispatchable(owner, run.getId()).isPresent());
        assertEquals(stillDispatchable ? 1 : 0, tasks.size());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void failedClaimOrCheckpointDoesNotExecuteAndReleasesWorkerForRetry(boolean checkpointFailure) throws Exception {
        var run = create();
        assertTrue(preparation.prepare(fence(owner, run)));
        var queued = fence(owner, run);
        var activities = new RunActivityRegistry();
        var dispatcher = dispatcher(owner, Runnable::run, activities);
        Path output = Path.of(run.getWorkspaceRoot()).resolve("main/result.txt");
        if (checkpointFailure) {
            doThrow(new ru.hgd.sdlc.application.execution.support.NodeFailureException(
                    "CHECKPOINT_CREATION_FAILED", "checkpoint could not be created"))
                    .doCallRealMethod().when(checkpoints).preparePreAttemptCheckpoint(any(), any());
            var failure = assertThrows(ru.hgd.sdlc.application.execution.support.NodeFailureException.class,
                    () -> dispatcher.wake(run.getId()));
            assertEquals("CHECKPOINT_CREATION_FAILED", failure.getErrorCode());
        } else {
            NodeExecutionTxService target = AopTestUtils.getUltimateTargetObject(nodeTransactions);
            var failStart = new AtomicBoolean(true);
            doAnswer(call -> {
                boolean recorded = (boolean) call.callRealMethod();
                assertTrue(recorded);
                if (failStart.getAndSet(false)) {
                    throw new IllegalStateException("Start transaction rolled back");
                }
                return true;
            }).when(target).recordStart(eq(queued), any(), isNull());
            assertThrows(IllegalStateException.class, () -> dispatcher.wake(run.getId()));
        }
        assertEquals(queued, fence(owner, run));
        assertEquals(RunStatus.QUEUED, fresh(run).getStatus());
        assertTrue(attempts.findByRunIdOrderByStartedAtAsc(run.getId()).isEmpty());
        assertFalse(Files.exists(output));
        assertEquals(0, auditCount(run.getId(), "run_failed"));

        dispatcher.wake(run.getId());
        assertEquals(RunStatus.COMPLETED, fresh(run).getStatus());
        assertEquals("ready", Files.readString(output));
        assertEquals(2, attempts.findByRunIdOrderByStartedAtAsc(run.getId()).size());
        assertEquals(1, auditCount(run.getId(), "workspace_prepared"));
    }

    @Test
    void stopAfterCommandCheckpointBeforeCommitPreventsShellLaunch() throws Exception {
        var run = create();
        assertTrue(preparation.prepare(fence(owner, run)));
        var queued = fence(owner, run);
        var dispatcher = dispatcher(owner, Runnable::run, new RunActivityRegistry());
        Path output = Path.of(run.getWorkspaceRoot()).resolve("main/result.txt");
        var checkpointReady = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            var checkpoint = (PreparedCheckpoint) call.callRealMethod();
            assertNotNull(checkpoint);
            assertNotNull(checkpoint.ref());
            checkpointReady.countDown();
            assertTrue(release.await(10, TimeUnit.SECONDS));
            return checkpoint;
        }).when(checkpoints).preparePreAttemptCheckpoint(any(), any());

        try (var pool = Executors.newSingleThreadExecutor()) {
            var executing = pool.submit(() -> dispatcher.wake(run.getId()));
            try {
                assertTrue(checkpointReady.await(10, TimeUnit.SECONDS));
                assertEquals(queued, fence(owner, run));
                assertTrue(attempts.findByRunIdOrderByStartedAtAsc(run.getId()).isEmpty());
                stops.requestStop(run.getId(), null, locked -> {});
                assertEquals(RunStatus.STOPPING, fresh(run).getStatus());
                assertTrue(fresh(run).getResourceVersion() > queued.resourceVersion());
                release.countDown();
                executing.get(15, TimeUnit.SECONDS);
            } finally {
                release.countDown();
            }
        }

        assertEquals(RunStatus.CANCELLED, fresh(run).getStatus());
        assertFalse(Files.exists(output));
        assertTrue(attempts.findByRunIdOrderByStartedAtAsc(run.getId()).isEmpty());
        assertEquals(0, auditCount(run.getId(), "node_execution_started"));
        assertEquals(0, auditCount(run.getId(), "command_invocation_started"));
        assertEquals(1, auditCount(run.getId(), "run_cancelled"));
        verify(checkpoints).preparePreAttemptCheckpoint(any(), any());
    }

    private RunEntity create() {
        var prepared = creation.prepareRun(command("run_console"), null);
        return prepared.persist();
    }

    private RunEntity createBenchmark(Identity worker) {
        var prepared = creation.prepareBenchmarkRun(command("benchmark"), worker);
        return prepared.persist();
    }

    private CreateRunCommand command(String source) {
        return new CreateRunCommand(projectId, "main", flow, "start test", source, "isolated_attempt_sessions", "local",
                "require_all_gates", null, Map.of(), List.of(), false, null, null, List.of("main"), Map.of(), "main", Map.of());
    }

    private Identity registerWorker(String id) {
        var identity = new Identity(id, UUID.randomUUID());
        var registration = new Registration(identity, URI.create("http://" + id + ":8080"),
                tempDir.resolve(id).toString(), PROFILE, 2);
        long revision = requirements.current().settingsRevision();
        assertTrue(registry.insertStarting(registration));
        assertTrue(registry.recordSettingsApplied(identity, revision, 2));
        assertTrue(registry.markReady(identity, revision));
        return identity;
    }

    private RunWork startCommandAttempt(Identity worker, RunEntity run) {
        assertTrue(preparation.prepare(fence(worker, run)));
        var queued = fence(worker, run);
        var prepared = fresh(run);
        var candidate = NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                .nodeId(queued.nodeId()).nodeKind("command").attemptNo(1).build();
        var checkpoint = checkpoints.preparePreAttemptCheckpoint(prepared, candidate);
        assertTrue(nodeTransactions.recordStart(queued,
                new NodeExecutionTxService.AttemptPlan(candidate.getId(), candidate.getNodeKind(), 1, checkpoint), null));
        return fence(worker, run);
    }

    private OwnedRunDispatcher dispatcher(Identity worker, Executor executor, RunActivityRegistry activities) {
        var stop = new OwnedRunStopHandler(Runnable::run, (work, timeout) -> true,
                mock(AcpProcessLifecyclePort.class), stopFinalizer, Duration.ofSeconds(1));
        return new OwnedRunDispatcher(worker, queue, () -> true, executor, stages::advance,
                stop, activities, (previous, next) -> stages.canContinue(next), () -> null, null, () -> 1);
    }

    private RunWork fence(Identity worker, RunEntity run) {
        return queue.findOwnedRun(worker, run.getId()).orElseThrow().fence();
    }

    private RunEntity fresh(RunEntity run) {
        return runRepository.findById(run.getId()).orElseThrow();
    }

    private void assertStartFailed(RunEntity run, String code) {
        var saved = fresh(run);
        assertEquals(RunStatus.FAILED, saved.getStatus());
        assertEquals(code, saved.getErrorCode());
        assertEquals(RunPublishStatus.SKIPPED, saved.getPublishStatus());
        assertNotNull(saved.getFinishedAt());
        assertNull(saved.getStartedAt());
        assertTrue(attempts.findByRunIdOrderByStartedAtAsc(run.getId()).isEmpty());
        assertEquals(1, jdbcTemplate.queryForObject("""
                SELECT count(*) FROM audit_events WHERE run_id=? AND event_type='run_failed'
                    AND CAST(payload_json AS jsonb) ->> 'error_code' = ?
                """, Integer.class, run.getId(), code));
        assertEquals(0, auditCount(run.getId(), "workspace_prepared"));
        assertFalse(Files.exists(Path.of(run.getWorkspaceRoot(), ".hgsdlc/workspace-ready.json")));
        assertTrue(queue.findDispatchable(owner, run.getId()).isEmpty());
    }

    private int auditCount(UUID runId, String event) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM audit_events WHERE run_id=? AND event_type=?",
                Integer.class, runId, event);
    }
}
