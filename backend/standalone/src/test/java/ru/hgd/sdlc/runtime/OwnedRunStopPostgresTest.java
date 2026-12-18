package ru.hgd.sdlc.runtime;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.application.execution.GateTxService;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.PublishPipelineTxService;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Registration;
import ru.hgd.sdlc.application.execution.service.OwnedAcpProcessState;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopFinalizer;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopHandler;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopService;
import ru.hgd.sdlc.application.execution.service.OwnedRunStartupRecovery;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.execution.AcpProcessStatus;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import({RuntimeIntegrationTestConfig.class, OwnedRunStopService.class})
@Testcontainers(disabledWithoutDocker = true)
@DirtiesContext
class OwnedRunStopPostgresTest extends RuntimeIntegrationTestBase {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.liquibase.change-log",
                () -> "classpath:db/changelog/test-worker-execution-v2-schema.yaml");
    }

    @Autowired OwnedRunStopService stops;
    @Autowired OwnedRunStopFinalizer stopFinalizer;
    @Autowired OwnedRunStartupRecovery startupRecovery;
    @Autowired WorkerRegistryRepository registry;
    @Autowired RunWorkerQueueRepository queue;
    @Autowired RunStateTxService state;
    @Autowired NodeExecutionTxService nodeExecutions;
    @Autowired OwnedAcpProcessState acpState;
    @Autowired PublishPipelineTxService publishing;
    @Autowired GateTxService gates;
    @Autowired PlatformTransactionManager transactions;

    @Test
    void workerUsesDurableStopOnlyAfterEveryWriterExitsAndClosesGateAndAttemptInOneCommit() {
        var worker = registerWorker();
        var run = UUID.randomUUID();
        var attempt = UUID.randomUUID();
        var gate = UUID.randomUUID();
        insertRun(worker, run, attempt, RunStatus.STOPPING, "WAITING_GATE");
        var now = OffsetDateTime.now();
        jdbcTemplate.update("""
                INSERT INTO gate_instances(id, run_id, node_execution_id, node_id, gate_kind, status, opened_at)
                VALUES (?, ?, ?, 'input', 'HUMAN_INPUT', 'AWAITING_INPUT', ?)
                """, gate, run, attempt, now);

        state.failRun(run, "LATE_RESULT", "The worker already received Stop");
        assertEquals(RunStatus.STOPPING, runRepository.findStatusById(run).orElseThrow());

        var writersExited = new AtomicBoolean();
        var cleaned = new AtomicBoolean();
        var acp = mock(AcpProcessLifecyclePort.class);
        doAnswer(call -> {
            assertEquals(RunStatus.STOPPING, runRepository.findStatusById(run).orElseThrow());
            if (!cleaned.getAndSet(true)) {
                jdbcTemplate.update("UPDATE runs SET resource_version = resource_version + 1 WHERE id = ?", run);
            }
            return null;
        }).when(acp).stop(run, "run cancelled");
        var handler = new OwnedRunStopHandler(Runnable::run, (work, timeout) -> {
            assertEquals(attempt, work.attemptId());
            return writersExited.get();
        }, acp, stopFinalizer, Duration.ofSeconds(1));
        var dispatcher = new OwnedRunDispatcher(worker, queue, () -> true, Runnable::run,
                work -> { throw new AssertionError("STOPPING cannot advance the Run"); }, handler);

        dispatcher.wake(run);
        assertEquals(RunStatus.STOPPING, runRepository.findStatusById(run).orElseThrow());
        assertEquals("AWAITING_INPUT", jdbcTemplate.queryForObject("SELECT status FROM gate_instances WHERE id = ?", String.class, gate));
        assertEquals("WAITING_GATE", jdbcTemplate.queryForObject("SELECT status FROM node_executions WHERE id = ?", String.class, attempt));

        writersExited.set(true);
        dispatcher.wake(run);
        assertTrue(cleaned.get());
        assertEquals(RunStatus.STOPPING, runRepository.findStatusById(run).orElseThrow());
        dispatcher.wake(run);
        dispatcher.wake(run);
        assertEquals(RunStatus.CANCELLED, runRepository.findStatusById(run).orElseThrow());
        assertEquals("CANCELLED", jdbcTemplate.queryForObject("SELECT status FROM gate_instances WHERE id = ?", String.class, gate));
        assertEquals("CANCELLED", jdbcTemplate.queryForObject("SELECT status FROM node_executions WHERE id = ?", String.class, attempt));
        assertNotNull(runRepository.findById(run).orElseThrow().getFinishedAt());
        assertEquals(1, jdbcTemplate.queryForObject("""
                SELECT count(*) FROM audit_events WHERE run_id = ? AND event_type = 'run_cancelled'
                """, Integer.class, run));
    }

    @ParameterizedTest
    @EnumSource(LateNodeResult.class)
    void resultArrivingAfterStopCannotAdvanceTheRun(LateNodeResult result) {
        var worker = registerWorker();
        var run = UUID.randomUUID();
        var attempt = UUID.randomUUID();
        insertRun(worker, run, attempt, RunStatus.RUNNING, "RUNNING");

        stops.requestStop(run, null, locked -> {});

        assertEquals(RunStatus.STOPPING, result.apply(state, run, attempt).getStatus());
        assertRunStillStopping(run, attempt);
    }

    @ParameterizedTest
    @EnumSource(LateNodeResult.class)
    void resultWaitingForTheStopTransactionCannotAdvanceTheRun(LateNodeResult result) throws Exception {
        var worker = registerWorker();
        var run = UUID.randomUUID();
        var attempt = UUID.randomUUID();
        insertRun(worker, run, attempt, RunStatus.RUNNING, "RUNNING");

        var stopRecorded = new CompletableFuture<Integer>();
        var releaseStop = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var stop = pool.submit(() -> new TransactionTemplate(transactions).executeWithoutResult(status -> {
                stops.requestStop(run, null, locked -> {});
                stopRecorded.complete(jdbcTemplate.queryForObject("SELECT pg_backend_pid()", Integer.class));
                try {
                    assertTrue(releaseStop.await(10, TimeUnit.SECONDS));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(interrupted);
                }
            }));
            try {
                int stopPid = stopRecorded.get(5, TimeUnit.SECONDS);
                var outcome = pool.submit(() -> result.apply(state, run, attempt));
                await().atMost(Duration.ofSeconds(5)).until(() -> Boolean.TRUE.equals(jdbcTemplate.queryForObject("""
                        SELECT EXISTS (
                            SELECT FROM pg_stat_activity activity
                            WHERE ? = ANY(pg_blocking_pids(activity.pid))
                        )
                        """, Boolean.class, stopPid)));
                releaseStop.countDown();
                stop.get(5, TimeUnit.SECONDS);

                assertEquals(RunStatus.STOPPING, outcome.get(5, TimeUnit.SECONDS).getStatus());
                assertRunStillStopping(run, attempt);
            } finally {
                releaseStop.countDown();
            }
        }
    }

    @Test
    void attemptCallbacksLeaveStopFinalizationToTheOwner() {
        var worker = registerWorker();
        var run = UUID.randomUUID();
        var attempt = UUID.randomUUID();
        insertRun(worker, run, attempt, RunStatus.RUNNING, "RUNNING");
        stops.requestStop(run, null, locked -> {});

        assertEquals(NodeExecutionStatus.RUNNING,
                nodeExecutions.markNodeExecutionSucceeded(run, attempt, "input", "{}").getStatus());
        assertEquals(NodeExecutionStatus.RUNNING, nodeExecutions.markNodeExecutionFailed(
                run, attempt, "LATE_ERROR", "Late result", "node_execution_failed", Map.of()).getStatus());
        assertEquals(NodeExecutionStatus.RUNNING,
                nodeExecutions.markNodeExecutionCancelled(run, attempt, "capacity_requeue").getStatus());
        assertNull(nodeExecutions.markNodeExecutionPreAttempt(
                run, attempt, "a".repeat(40), "refs/checkpoints/late", Instant.now()).getCheckpointRef());
        assertThrows(ConflictException.class, () -> nodeExecutions.createNodeExecution(run, "input", "shell", 2));
        var stopped = assertThrows(AcpRuntimeException.class, () -> nodeExecutions.assignAgentSessionAndModel(
                run, attempt, AiSessionMode.SHARED_RUN_SESSION, "late-session", "default", "qwen", "default", "claude"));
        assertEquals("RUN_CANCELLED", stopped.getErrorCode());
        assertNull(runRepository.findById(run).orElseThrow().getRunSessionId());
        assertRunStillStopping(run, attempt);
    }

    @Test
    void latePublishResultsLeaveRunAndAttemptForStopFinalization() {
        var worker = registerWorker();
        var run = UUID.randomUUID();
        var attempt = UUID.randomUUID();
        insertRun(worker, run, attempt, RunStatus.RUNNING, "RUNNING");
        stops.requestStop(run, null, locked -> {});

        assertEquals(RunStatus.STOPPING, publishing.markRunWaitingPublish(run, attempt, "input").getStatus());
        assertEquals(RunStatus.STOPPING, publishing.markPublishRunning(run).getStatus());
        assertEquals(RunPublishStatus.PENDING,
                publishing.markPublishCommitSucceeded(run, "input", "late").getPublishStatus());
        assertEquals(RunPublishStatus.PENDING, publishing.markPublishPushSucceeded(run, List.of("input")).getPublishStatus());
        assertEquals(RunStatus.STOPPING, publishing.markPublishAwaitingMerge(run).getStatus());
        assertEquals(RunStatus.STOPPING, publishing.markPublishFailed(run, "push", "LATE_ERROR", "Late result").getStatus());
        assertEquals(RunStatus.STOPPING, publishing.markPublishCompleted(run, "publish_pr_group_merged",
                Map.of("repositories", 1)).getStatus());
        assertRunStillStopping(run, attempt);
    }

    @Test
    void operatorStopKeepsObservedPrAndClosesAnUnconfirmedPush() {
        var worker = registerWorker();
        UUID run = UUID.randomUUID();
        insertRun(worker, run, UUID.randomUUID(), RunStatus.WAITING_PUBLISH, "RUNNING");
        jdbcTemplate.update("UPDATE runs SET publish_mode='PR', publish_status='RUNNING' WHERE id=?", run);
        for (String alias : List.of("receipt", "unconfirmed", "confirmed-push")) {
            jdbcTemplate.update("""
                    INSERT INTO run_repositories(id, run_id, alias, repo_url, target_branch, work_branch,
                        publish_status, push_status, pr_status, created_at, updated_at)
                    VALUES (?, ?, ?, 'https://example.test/work.git', 'main', 'work', 'RUNNING', 'RUNNING',
                        'PENDING', now(), now())
                    """, UUID.randomUUID(), run, alias);
        }
        jdbcTemplate.update("UPDATE run_repositories SET push_status='PENDING' WHERE run_id=? AND alias='confirmed-push'", run);
        var publish = queue.findOwnedRun(worker, run).orElseThrow().fence();
        var push = publishing.reserveOwnedPush(publish, "confirmed-push", "a".repeat(40), "b".repeat(40)).orElseThrow();
        assertTrue(registry.requestOperatorShutdown(worker, "operator", Duration.ofMinutes(2)));
        stops.requestOperatorStop(worker, run, "operator");
        var stopping = queue.findOwnedRun(worker, run).orElseThrow();
        assertEquals(RunStatus.STOPPING, stopping.status());

        String prUrl = "https://example.test/work/pull/42";
        publishing.recordPrDuringOperatorStop(publish, "receipt", "a".repeat(40), prUrl, 42);
        assertFalse(publishing.finishOwnedPush(publish, "confirmed-push", push, RunPublishStatus.SUCCEEDED));
        assertEquals(RunStatus.STOPPING, runRepository.findStatusById(run).orElseThrow());
        assertTrue(stopFinalizer.finishStop(stopping.fence()));
        assertEquals(RunStatus.CANCELLED, runRepository.findStatusById(run).orElseThrow());
        assertThat(jdbcTemplate.queryForMap("""
                SELECT push_status, pr_status, pr_url FROM run_repositories WHERE run_id=? AND alias='receipt'
                """, run)).containsEntry("push_status", "SUCCEEDED").containsEntry("pr_status", "SUCCEEDED")
                .containsEntry("pr_url", prUrl);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT push_status FROM run_repositories WHERE run_id=? AND alias='unconfirmed'
                """, String.class, run)).isEqualTo("UNKNOWN");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT push_status FROM run_repositories WHERE run_id=? AND alias='confirmed-push'
                """, String.class, run)).isEqualTo("SUCCEEDED");
    }

    @Test
    void lateGateOpeningDoesNotReplaceStopOrParkTheAttempt() {
        var worker = registerWorker();
        var run = UUID.randomUUID();
        var attempt = UUID.randomUUID();
        insertRun(worker, run, attempt, RunStatus.RUNNING, "RUNNING");
        stops.requestStop(run, null, locked -> {});

        assertThrows(ConflictException.class, () -> gates.openGate(run, attempt, "input", GateKind.HUMAN_INPUT,
                GateStatus.AWAITING_INPUT, null, "{}"));
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM gate_instances WHERE run_id = ?", Integer.class, run));
        assertRunStillStopping(run, attempt);
    }

    @Test
    void validationFinishedAfterStopKeepsTheOriginalGateOpenForFinalization() {
        var worker = registerWorker();
        var run = UUID.randomUUID();
        var attempt = UUID.randomUUID();
        var gate = UUID.randomUUID();
        insertRun(worker, run, attempt, RunStatus.WAITING_GATE, "WAITING_GATE");
        jdbcTemplate.update("""
                INSERT INTO gate_instances(id, run_id, node_execution_id, node_id, gate_kind, status, opened_at)
                VALUES (?, ?, ?, 'input', 'HUMAN_INPUT', 'AWAITING_INPUT', ?)
                """, gate, run, attempt, OffsetDateTime.now());
        stops.requestStop(run, null, locked -> {});

        assertThrows(ConflictException.class, () -> gates.markGateValidationFailed(
                run, gate, attempt, null, List.of("Late validation")));
        assertEquals(RunStatus.STOPPING, state.cancelRun(run, "late-legacy-cancel").getStatus());
        assertEquals("AWAITING_INPUT", jdbcTemplate.queryForObject(
                "SELECT status FROM gate_instances WHERE id = ?", String.class, gate));
        assertEquals(RunStatus.STOPPING, runRepository.findStatusById(run).orElseThrow());
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM audit_events WHERE run_id = ?", Integer.class, run));
    }

    @Test
    void preparingAgentProcessKeepsTheQueuedWorkTokenValidUntilTheBusinessStateChanges() {
        var worker = registerWorker();
        var run = UUID.randomUUID();
        insertRun(worker, run, UUID.randomUUID(), RunStatus.QUEUED, "COMPLETED");
        var queued = queue.findOwnedRun(worker, run).orElseThrow();
        var now = Instant.parse("2026-01-02T03:04:05Z");
        var process = new OwnedAcpProcessState.ProcessState(AcpProcessStatus.IDLE, 111L, now, now, "agent");

        assertTrue(acpState.record(queued, process));
        assertEquals(queued, queue.findOwnedRun(worker, run).orElseThrow());
        assertEquals(111L, runRepository.findById(run).orElseThrow().getAcpProcessPid());
        new TransactionTemplate(transactions).executeWithoutResult(
                tx -> assertTrue(queue.lockForTransition(queued.fence(), RunStatus.QUEUED)));

        stops.requestStop(run, null, locked -> {});
        assertEquals(RunStatus.STOPPING, queue.findOwnedRun(worker, run).orElseThrow().status());
        assertFalse(acpState.record(queued, process));
        assertEquals(111L, runRepository.findById(run).orElseThrow().getAcpProcessPid());
    }

    @Test
    void replacedWorkerCannotWriteOrClearProcessStateAndStopRejectsLateAcpUpdates() {
        var original = registerWorker();
        var run = UUID.randomUUID();
        var attempt = UUID.randomUUID();
        insertRun(original, run, attempt, RunStatus.RUNNING, "RUNNING");
        var now = Instant.parse("2026-01-02T03:04:05Z");
        var initial = queue.findOwnedRun(original, run).orElseThrow();
        assertTrue(acpState.record(initial, new OwnedAcpProcessState.ProcessState(
                AcpProcessStatus.IDLE, 111L, now, now, "original-agent")));

        var old = queue.findOwnedRun(original, run).orElseThrow();
        var replacement = new Identity(original.workerId(), UUID.randomUUID());
        assertTrue(registry.replaceStarting(new Registration(replacement,
                URI.create("http://" + replacement.workerId() + ":8080"), tempDir.toString(), "qwen", 1),
                original.incarnationId()));
        jdbcTemplate.update("UPDATE run_workers SET settings_applied_revision = 7 WHERE worker_id = ?", replacement.workerId());
        assertTrue(registry.markReady(replacement, 7));
        assertTrue(queue.findOwnedRun(original, run).isEmpty());

        var current = queue.findOwnedRun(replacement, run).orElseThrow();
        var newProcess = new OwnedAcpProcessState.ProcessState(
                AcpProcessStatus.ACTIVE, 222L, now.plusSeconds(5), now.plusSeconds(5), "replacement-agent");
        assertTrue(acpState.record(current, newProcess));
        assertFalse(acpState.clear(old, AcpProcessStatus.STOPPED, now.plusSeconds(6)));
        assertFalse(acpState.record(old, new OwnedAcpProcessState.ProcessState(
                AcpProcessStatus.ACTIVE, 333L, now, now, "stale-agent")));
        assertEquals(222L, runRepository.findById(run).orElseThrow().getAcpProcessPid());

        stops.requestStop(run, null, locked -> {});
        var stopping = queue.findOwnedRun(replacement, run).orElseThrow();
        assertEquals(RunStatus.STOPPING, stopping.status());
        assertFalse(acpState.record(stopping, newProcess));
        assertTrue(acpState.clear(stopping, AcpProcessStatus.STOPPED, now.plusSeconds(7)));

        var stopped = runRepository.findById(run).orElseThrow();
        assertEquals(RunStatus.STOPPING, stopped.getStatus());
        assertEquals(AcpProcessStatus.STOPPED, stopped.getAcpProcessStatus());
        assertEquals(now.plusSeconds(5), stopped.getAcpProcessStartedAt());
        assertEquals("replacement-agent", stopped.getAcpProcessCommand());
        assertNull(stopped.getAcpProcessPid());
    }

    private void assertRunStillStopping(UUID run, UUID attempt) {
        var current = runRepository.findById(run).orElseThrow();
        assertEquals(RunStatus.STOPPING, current.getStatus());
        assertEquals("input", current.getCurrentNodeId());
        assertEquals("RUNNING", jdbcTemplate.queryForObject(
                "SELECT status FROM node_executions WHERE id = ?", String.class, attempt));
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM audit_events WHERE run_id = ?", Integer.class, run));
    }

    @Test
    void confirmedShutdownRecordsOnlyItsRemainingRunningAttempts() {
        var owner = registerWorker();
        var neighbor = registerWorker();
        UUID running = UUID.randomUUID();
        UUID attempt = UUID.randomUUID();
        UUID stopping = UUID.randomUUID();
        UUID queued = UUID.randomUUID();
        UUID waiting = UUID.randomUUID();
        UUID unrelated = UUID.randomUUID();
        insertRun(owner, running, attempt, RunStatus.RUNNING, "RUNNING");
        insertRun(owner, stopping, UUID.randomUUID(), RunStatus.STOPPING, "RUNNING");
        insertRun(owner, queued, UUID.randomUUID(), RunStatus.QUEUED, "SUCCEEDED");
        insertRun(owner, waiting, UUID.randomUUID(), RunStatus.WAITING_GATE, "WAITING_GATE");
        insertRun(neighbor, unrelated, UUID.randomUUID(), RunStatus.RUNNING, "RUNNING");

        startupRecovery.reconcileAfterShutdown(owner);
        assertEquals(RunStatus.RUNNING, runRepository.findStatusById(running).orElseThrow());
        assertTrue(registry.beginDrain(owner));
        startupRecovery.reconcileAfterShutdown(new Identity(owner.workerId(), UUID.randomUUID()));
        assertEquals(RunStatus.RUNNING, runRepository.findStatusById(running).orElseThrow());
        startupRecovery.reconcileAfterShutdown(owner);
        startupRecovery.reconcileAfterShutdown(owner);

        assertEquals(RunStatus.CRASHED, runRepository.findStatusById(running).orElseThrow());
        assertEquals("CRASHED", jdbcTemplate.queryForObject(
                "SELECT status FROM node_executions WHERE id = ?", String.class, attempt));
        assertEquals("worker_shutdown", jdbcTemplate.queryForObject("""
                SELECT CAST(payload_json AS jsonb) ->> 'reason' FROM audit_events
                WHERE run_id = ? AND event_type = 'run_crashed'
                """, String.class, running));
        assertEquals(RunStatus.STOPPING, runRepository.findStatusById(stopping).orElseThrow());
        assertEquals(RunStatus.QUEUED, runRepository.findStatusById(queued).orElseThrow());
        assertEquals(RunStatus.WAITING_GATE, runRepository.findStatusById(waiting).orElseThrow());
        assertEquals(RunStatus.RUNNING, runRepository.findStatusById(unrelated).orElseThrow());
    }

    @Test
    void replacementReconcilesOnlyItsInterruptedRunsBeforePublishingReadiness() {
        var old = registerWorker();
        var other = registerWorker();
        UUID running = UUID.randomUUID();
        UUID runningAttempt = UUID.randomUUID();
        UUID stopping = UUID.randomUUID();
        UUID stoppingAttempt = UUID.randomUUID();
        UUID publishing = UUID.randomUUID();
        UUID pendingPublish = UUID.randomUUID();
        UUID queued = UUID.randomUUID();
        UUID waiting = UUID.randomUUID();
        UUID unrelated = UUID.randomUUID();
        insertRun(old, running, runningAttempt, RunStatus.RUNNING, "RUNNING");
        insertRun(old, stopping, stoppingAttempt, RunStatus.STOPPING, "RUNNING");
        insertRun(old, publishing, UUID.randomUUID(), RunStatus.WAITING_PUBLISH, "SUCCEEDED");
        jdbcTemplate.update("UPDATE runs SET publish_status = 'RUNNING' WHERE id = ?", publishing);
        insertRun(old, pendingPublish, UUID.randomUUID(), RunStatus.WAITING_PUBLISH, "SUCCEEDED");
        insertRun(old, queued, UUID.randomUUID(), RunStatus.QUEUED, "SUCCEEDED");
        insertRun(old, waiting, UUID.randomUUID(), RunStatus.WAITING_GATE, "WAITING_GATE");
        insertRun(other, unrelated, UUID.randomUUID(), RunStatus.RUNNING, "RUNNING");
        jdbcTemplate.update("UPDATE runs SET acp_process_status = 'ACTIVE', acp_process_pid = 321 WHERE id = ?", running);

        var replacement = new Identity(old.workerId(), UUID.randomUUID());
        var recovered = new AtomicBoolean();
        var session = new WorkerRegistrationSession(replacement, URI.create("http://" + old.workerId() + ":8080"),
                tempDir.toString(), "qwen", registry, () -> 1, () -> true, recovered::get);
        session.registerStarting();
        jdbcTemplate.update("UPDATE run_workers SET settings_applied_revision = 7 WHERE worker_id = ?", old.workerId());

        assertFalse(session.publishReady(7, startupRecovery::reconcileBeforeReady));
        assertEquals(RunStatus.RUNNING, runRepository.findStatusById(running).orElseThrow());
        assertEquals(RunStatus.STOPPING, runRepository.findStatusById(stopping).orElseThrow());

        recovered.set(true);
        assertFalse(session.publishReady(7, worker -> false));
        assertEquals(WorkerRegistryRepository.State.STARTING,
                registry.findByWorkerId(old.workerId()).orElseThrow().state());
        assertTrue(session.publishReady(7, worker -> {
            assertEquals(WorkerRegistryRepository.State.STARTING, registry.findByWorkerId(worker.workerId()).orElseThrow().state());
            return startupRecovery.reconcileBeforeReady(worker);
        }));

        assertEquals(RunStatus.CRASHED, runRepository.findStatusById(running).orElseThrow());
        assertEquals("CRASHED", jdbcTemplate.queryForObject(
                "SELECT status FROM node_executions WHERE id = ?", String.class, runningAttempt));
        assertNull(runRepository.findById(running).orElseThrow().getAcpProcessPid());
        assertEquals(RunStatus.CANCELLED, runRepository.findStatusById(stopping).orElseThrow());
        assertEquals("CANCELLED", jdbcTemplate.queryForObject(
                "SELECT status FROM node_executions WHERE id = ?", String.class, stoppingAttempt));
        assertEquals(RunStatus.PUBLISH_FAILED, runRepository.findStatusById(publishing).orElseThrow());
        assertEquals("PUBLISH_INTERRUPTED", runRepository.findById(publishing).orElseThrow().getErrorCode());

        var pending = runRepository.findById(pendingPublish).orElseThrow();
        assertEquals(RunStatus.WAITING_PUBLISH, pending.getStatus());
        assertEquals(RunPublishStatus.PENDING, pending.getPublishStatus());
        assertNull(pending.getErrorCode());
        assertTrue(queue.findDispatchable(replacement, pendingPublish).isPresent());
        assertEquals(RunStatus.QUEUED, runRepository.findStatusById(queued).orElseThrow());
        assertEquals(RunStatus.WAITING_GATE, runRepository.findStatusById(waiting).orElseThrow());
        assertEquals(RunStatus.RUNNING, runRepository.findStatusById(unrelated).orElseThrow());
    }

    private Identity registerWorker() {
        var worker = new Identity("worker-" + UUID.randomUUID(), UUID.randomUUID());
        assertTrue(registry.insertStarting(new Registration(worker,
                URI.create("http://" + worker.workerId() + ":8080"), tempDir.toString(), "qwen", 1)));
        jdbcTemplate.update("UPDATE run_workers SET settings_applied_revision = 7 WHERE worker_id = ?", worker.workerId());
        assertTrue(registry.markReady(worker, 7));
        return worker;
    }

    private void insertRun(Identity worker, UUID runId, UUID attemptId, RunStatus status, String attemptStatus) {
        var now = OffsetDateTime.now();
        jdbcTemplate.update("""
                INSERT INTO runs(id, worker_id, project_id, target_branch, flow_canonical_name, flow_snapshot_json,
                    status, current_node_id, feature_request, created_by, created_at, work_branch, gate_mode,
                    launch_source, publish_status)
                VALUES (?, ?, ?, 'main', 'fixture@1', '{}', ?, 'input', 'fixture', 'test', ?, 'work',
                    'REQUIRE_ALL_GATES', 'RUN_CONSOLE', 'PENDING')
                """, runId, worker.workerId(), UUID.randomUUID(), status.name(), now);
        jdbcTemplate.update("""
                INSERT INTO node_executions(id, run_id, node_id, node_kind, attempt_no, status, started_at)
                VALUES (?, ?, 'input', 'human_input', 1, ?, ?)
                """, attemptId, runId, attemptStatus, now);
    }

    private enum LateNodeResult {
        TRANSITION, COMPLETION;

        RunEntity apply(RunStateTxService state, UUID runId, UUID attemptId) {
            return switch (this) {
                case TRANSITION -> state.applyTransition(runId, attemptId, null, "next", "on_success");
                case COMPLETION -> state.completeRun(runId, attemptId, "input", RunStatus.COMPLETED);
            };
        }
    }
}
