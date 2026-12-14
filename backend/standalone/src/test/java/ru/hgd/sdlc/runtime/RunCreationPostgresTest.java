package ru.hgd.sdlc.runtime;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerAdapter;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopService;
import ru.hgd.sdlc.application.execution.service.RunScheduleService;
import ru.hgd.sdlc.application.execution.service.RuntimeCommandService;
import ru.hgd.sdlc.application.idempotency.OperationGateway;
import ru.hgd.sdlc.application.idempotency.port.out.IdempotencyRepository;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunScheduleEntity;
import ru.hgd.sdlc.domain.execution.RunScheduleOverlapStrategy;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.idempotency.IdempotencyRecord;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ForbiddenException;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Real independent PostgreSQL transactions; also inherits the schedule/runtime regression suite. */
@Testcontainers(disabledWithoutDocker = true)
@DirtiesContext
@Import(OwnedRunStopService.class)
class RunCreationPostgresTest extends RunScheduleRuntimeIntegrationTest {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.liquibase.change-log",
                () -> "classpath:db/changelog/test-worker-execution-v2-schema.yaml");
        // The pre-cutover REST fixture still creates unassigned Runs.
        registry.add("spring.liquibase.label-filter", () -> "!run-owner");
    }

    @Autowired RunScheduleService schedules;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired IdempotencyRepository idempotency;
    @Autowired OperationGateway operations;
    @Autowired AuthorizationService authorization;
    @Autowired OwnedRunStopService stops;
    @Autowired RunStateTxService runState;
    @SpyBean ExecutionRunScheduleRepository schedulePort;
    @SpyBean RuntimeCommandService commands;
    @SpyBean RunWorkerAdapter workerTransport;

    @Override
    protected void resetRuntimeData() {
        // PostgreSQL intentionally forbids deleting published catalog versions.
        // This database belongs exclusively to this disposable test container.
        jdbcTemplate.execute("TRUNCATE flows, runs CASCADE");
        super.resetRuntimeData();
    }

    @Test
    void reservationRequiresTheBusinessTransaction() {
        var request = reservation(UUID.randomUUID().toString(), "request");
        assertThrows(IllegalTransactionStateException.class, () -> idempotency.reserveInCurrentTransaction(request));
        assertTrue(idempotency.findById(request.getId()).isEmpty());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void competingReservationReadsTheCommittedReceiptOrTakesOverAfterRollback(boolean commitFirst) throws Exception {
        var key = UUID.randomUUID().toString();
        var first = reservation(key, "first");
        var second = reservation(key, "second");
        var reserved = new CompletableFuture<Void>();
        var secondPid = new CompletableFuture<Integer>();
        var releaseFirst = new CountDownLatch(1);
        var transaction = new TransactionTemplate(transactionManager);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var owner = pool.submit(() -> transaction.executeWithoutResult(status -> {
                try {
                    assertTrue(idempotency.reserveInCurrentTransaction(first));
                    var receipt = idempotency.findById(first.getId()).orElseThrow();
                    receipt.setCompletedAt(Instant.now());
                    receipt.setResponseJson("{\"accepted\":true}");
                    reserved.complete(null);
                    waitForRelease(releaseFirst);
                    if (!commitFirst) {
                        status.setRollbackOnly();
                    }
                } catch (RuntimeException | AssertionError failure) {
                    reserved.completeExceptionally(failure);
                    throw failure;
                }
            }));
            try {
                reserved.get(10, TimeUnit.SECONDS);
                var contender = pool.submit(() -> transaction.execute(status -> {
                    secondPid.complete(jdbcTemplate.queryForObject("SELECT pg_backend_pid()", Integer.class));
                    assertEquals(!commitFirst, idempotency.reserveInCurrentTransaction(second));
                    return idempotency.findByIdempotencyKeyAndScope(key, second.getScope()).orElseThrow();
                }));
                int pid = secondPid.get(10, TimeUnit.SECONDS);
                await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertEquals("Lock", jdbcTemplate
                        .queryForObject("SELECT wait_event_type FROM pg_stat_activity WHERE pid = ?", String.class, pid)));
                releaseFirst.countDown();
                owner.get(10, TimeUnit.SECONDS);
                var actual = contender.get(10, TimeUnit.SECONDS);
                if (commitFirst) {
                    assertEquals(first.getId(), actual.getId());
                    assertEquals(first.getRequestHash(), actual.getRequestHash());
                    assertNotNull(actual.getCompletedAt());
                    assertTrue(actual.getResponseJson().contains("true"));
                } else {
                    assertEquals(second.getId(), actual.getId());
                    assertEquals(second.getRequestHash(), actual.getRequestHash());
                    assertTrue(idempotency.findById(first.getId()).isEmpty());
                }
            } finally {
                releaseFirst.countDown();
            }
        }
    }

    @Test
    void committedReceiptIsReturnedBeforeOwnerRoutingButAfterCurrentAccess() {
        var request = operation("original");
        var expected = new OperationGateway.Response<>(201, "completed");
        var schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.QUEUE_ONE);
        var run = commands.createRun(command(schedule, "main", "run_console", false), null);
        var teamId = projectRepository.findById(run.getProjectId()).orElseThrow().getTeamId();
        var actor = createTeamUser("receipt-" + UUID.randomUUID(), "test", TeamRole.TEAM_MEMBER, teamId);
        Runnable authorized = () -> authorization.requireRunOperate(
                run.getId(), userRepository.findById(actor.getId()).orElseThrow());
        assertEquals(expected, operations.command(request, authorized, () -> request, locked -> expected));

        assertEquals(expected, operations.ownerIo(request, authorized,
                () -> fail("An already committed response must not contact the owner")));
        var different = new OperationGateway.Request<>(request.key(), request.scope(), "different", String.class);
        assertThrows(ConflictException.class, () -> operations.ownerIo(different, authorized,
                () -> fail("A conflicting key must not contact the owner")));
        assertEquals(expected, operations.ownerIo(operation("fresh"), authorized, () -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return expected;
        }));

        actor.setTeamRole(TeamRole.PRODUCT_OWNER);
        userRepository.save(actor);
        assertThrows(ForbiddenException.class, () -> operations.ownerIo(request, authorized,
                () -> fail("A forbidden replay must not contact the owner")));
    }

    @Test
    void acceptancePersistsMutationAndReceiptBeforeWakeAndRollbackReleasesTheKey() {
        var schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.QUEUE_ONE);
        var run = commands.createRun(command(schedule, "main", "run_console", false), null);
        var request = operation("enqueue");
        var response = new OperationGateway.Response<>(202, "accepted");
        Runnable authorized = () -> {};
        java.util.function.Supplier<RunScheduleEntity> lock = () -> schedulePort
                .findByIdForUpdate(schedule.getId()).orElseThrow();

        assertThrows(IllegalStateException.class, () -> operations.acceptAndWake(request, authorized, lock, locked -> {
            locked.setQueueOnePending(true);
            schedulePort.save(locked);
            throw new IllegalStateException("Injected business failure");
        }));
        assertFalse(schedulePort.findById(schedule.getId()).orElseThrow().isQueueOnePending());
        assertTrue(idempotency.findByIdempotencyKeyAndScope(request.key(), request.scope()).isEmpty());
        verify(workerTransport, never()).wake(run.getId());

        var independentRead = new TransactionTemplate(transactionManager);
        independentRead.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        doAnswer(call -> {
            independentRead.executeWithoutResult(status -> {
                assertTrue(schedulePort.findById(schedule.getId()).orElseThrow().isQueueOnePending());
                var receipt = idempotency.findByIdempotencyKeyAndScope(request.key(), request.scope()).orElseThrow();
                assertEquals(202, jdbcTemplate.queryForObject(
                        "select response_status from idempotency_keys where id = ?", Integer.class, receipt.getId()));
            });
            return null;
        }).when(workerTransport).wake(run.getId());

        assertEquals(response, operations.acceptAndWake(request, authorized, lock, locked -> {
            locked.setQueueOnePending(true);
            schedulePort.save(locked);
            return new OperationGateway.Acceptance<>(run.getId(), response);
        }));
        assertEquals(response, operations.acceptAndWake(request, authorized,
                () -> fail("A committed receipt must not lock the command resource"),
                ignored -> fail("A committed receipt must not accept the command again")));
        verify(workerTransport, times(1)).wake(run.getId());
    }

    private OperationGateway.Request<String> operation(String hash) {
        return new OperationGateway.Request<>(UUID.randomUUID().toString(), "runtime-operation-test", hash, String.class);
    }

    private IdempotencyRecord reservation(String key, String hash) {
        return IdempotencyRecord.builder()
                .id(UUID.randomUUID())
                .idempotencyKey(key)
                .scope("runtime-test")
                .requestHash(hash)
                .createdAt(Instant.now())
                .build();
    }

    private void waitForRelease(CountDownLatch release) {
        try {
            assertTrue(release.await(20, TimeUnit.SECONDS));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"main,false,1", "release,false,2", "main,true,2"})
    void independentCreationsSerializeBranchCheck(String secondBranch, boolean parallel, int expected) throws Exception {
        settingsService.updateAllowParallelRuns(parallel, "test");
        var schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.SKIP);
        try (var first = commands.prepareRun(command(schedule, "main", "run_console", false), null);
             var second = commands.prepareRun(command(schedule, secondBranch, "run_console", false), null);
             var workers = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var start = new java.util.concurrent.CountDownLatch(1);
            var a = workers.submit(() -> persistAfter(start, first));
            var b = workers.submit(() -> persistAfter(start, second));
            start.countDown();
            assertEquals(expected, a.get(10, java.util.concurrent.TimeUnit.SECONDS)
                    + b.get(10, java.util.concurrent.TimeUnit.SECONDS));
        }
    }

    @Test
    void manualCreationAndTriggerShareProjectLock() throws Exception {
        var schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.START_ANYWAY);
        var prepared = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        doNothing().when(commands).dispatchStartRun(any());
        try (var manual = commands.prepareRun(command(schedule, "main", "run_console", false), null);
             var worker = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            doAnswer(call -> {
                Object result = call.callRealMethod();
                prepared.countDown();
                assertTrue(release.await(10, java.util.concurrent.TimeUnit.SECONDS));
                return result;
            }).when(commands).prepareRun(any(), isNull());
            var triggered = worker.submit(() -> schedules.triggerNow(schedule.getId()));
            assertTrue(prepared.await(10, java.util.concurrent.TimeUnit.SECONDS));
            manual.persist();
            release.countDown();
            var result = triggered.get(10, java.util.concurrent.TimeUnit.SECONDS);
            assertNull(result.getLastRunId());
            assertEquals("SCHEDULE_RUN_PARALLELISM_BLOCKED", result.getLastLaunchErrorCode());
        }
    }

    @Test
    void benchmarkDoesNotBlockOrdinaryRunButOrdinaryRunBlocksBenchmarkAndDebugSkipsCheck() {
        var schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.SKIP);
        commands.createRun(command(schedule, "main", "benchmark", false), null);
        commands.createRun(command(schedule, "main", "run_console", false), null);
        assertThrows(ru.hgd.sdlc.application.execution.exception.RunParallelismConflictException.class,
                () -> commands.createRun(command(schedule, "main", "benchmark", false), null));
        assertDoesNotThrow(() -> commands.createRun(command(schedule, "main", "flow_debugger", true), null));
    }

    @Test
    void rollbackReleasesProjectLockWithoutLeavingBlockingRun() throws Exception {
        var schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.SKIP);
        try (var first = commands.prepareRun(command(schedule, "main", "run_console", false), null);
             var second = commands.prepareRun(command(schedule, "main", "run_console", false), null);
             var worker = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            var locked = new java.util.concurrent.CountDownLatch(1);
            var release = new java.util.concurrent.CountDownLatch(1);
            var rolledBack = worker.submit(() -> new TransactionTemplate(transactionManager).execute(status -> {
                var run = first.persist();
                locked.countDown();
                try { assertTrue(release.await(10, java.util.concurrent.TimeUnit.SECONDS)); }
                catch (InterruptedException ex) { throw new RuntimeException(ex); }
                status.setRollbackOnly();
                return run.getId();
            }));
            assertTrue(locked.await(10, java.util.concurrent.TimeUnit.SECONDS));
            release.countDown();
            var rolledBackId = rolledBack.get(10, java.util.concurrent.TimeUnit.SECONDS);
            assertNotNull(second.persist());
            assertTrue(runRepository.findById(rolledBackId).isEmpty());
        }
    }

    private int persistAfter(java.util.concurrent.CountDownLatch start,
            ru.hgd.sdlc.application.execution.service.PreparedRunCreation plan) throws Exception {
        start.await();
        try { plan.persist(); return 1; }
        catch (ru.hgd.sdlc.application.execution.exception.RunParallelismConflictException ex) { return 0; }
    }

    private ru.hgd.sdlc.application.execution.command.CreateRunCommand command(
            RunScheduleEntity schedule, String branch, String source, boolean debug) {
        return new ru.hgd.sdlc.application.execution.command.CreateRunCommand(
                schedule.getProjectId(), "ignored-legacy-branch", schedule.getFlowCanonicalName(), "test", source,
                "isolated_attempt_sessions", "local", "require_all_gates", null, java.util.Map.of(),
                java.util.List.of(), debug, null, null, java.util.List.of("main"), java.util.Map.of(),
                "main", java.util.Map.of("main", branch));
    }

    @Test
    void rollbackAfterRunInsertRollsBackBindingsAuditAndScheduleWithoutDispatch() {
        var schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.SKIP);
        int runsBefore = jdbcTemplate.queryForObject("select count(*) from runs", Integer.class);
        int auditsBefore = jdbcTemplate.queryForObject("select count(*) from audit_events", Integer.class);
        doAnswer(call -> {
            RunScheduleEntity value = call.getArgument(0);
            if (value.getLastRunId() != null) { throw new IllegalStateException("injected finalization failure"); }
            return call.callRealMethod();
        }).when(schedulePort).save(any());
        var outcome = schedules.triggerNow(schedule.getId());
        assertEquals("SCHEDULE_RUN_CREATE_FAILED", outcome.getLastLaunchErrorCode());
        assertEquals(runsBefore, jdbcTemplate.queryForObject("select count(*) from runs", Integer.class));
        assertEquals(auditsBefore, jdbcTemplate.queryForObject("select count(*) from audit_events", Integer.class));
        assertNull(schedulePort.findById(schedule.getId()).orElseThrow().getLastRunId());
        verify(commands, never()).dispatchStartRun(any());
        verify(workerTransport, never()).wake(any());
    }

    @Test
    void unchangedSaveRefreshesPendingWrittenAfterInitialRead() throws Exception {
        var schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.QUEUE_ONE);
        var read = new java.util.concurrent.CountDownLatch(1);
        var continueSave = new java.util.concurrent.CountDownLatch(1);
        doAnswer(call -> {
            Object result = call.callRealMethod();
            if (Thread.currentThread().getName().equals("schedule-save-race")) {
                read.countDown();
                assertTrue(continueSave.await(10, java.util.concurrent.TimeUnit.SECONDS));
            }
            return result;
        }).when(schedulePort).findById(schedule.getId());
        var command = new ru.hgd.sdlc.application.execution.command.CreateRunScheduleCommand(
                schedule.getProjectId(), "main", schedule.getFlowCanonicalName(), schedule.getFeatureRequest(),
                "isolated_attempt_sessions", "local", "require_all_gates", null, java.util.Map.of(),
                java.util.List.of(), false, schedule.getCronExpr(), "UTC", "queue_one",
                java.util.List.of(), java.util.Map.of(), null, java.util.Map.of(), java.util.Map.of());
        try (var pool = java.util.concurrent.Executors.newSingleThreadExecutor(r -> new Thread(r, "schedule-save-race"))) {
            var saved = pool.submit(() -> schedules.update(schedule.getId(), command));
            assertTrue(read.await(10, java.util.concurrent.TimeUnit.SECONDS));
            var pending = new TransactionTemplate(transactionManager).execute(status -> {
                var current = schedulePort.findByIdForUpdate(schedule.getId()).orElseThrow();
                current.setQueueOnePending(true);
                current.setNextFireAt(schedule.getNextFireAt().plusSeconds(1800));
                current.setLastRunStatus("completed");
                return schedulePort.save(current);
            });
            continueSave.countDown();
            var result = saved.get(15, java.util.concurrent.TimeUnit.SECONDS);
            assertTrue(result.isQueueOnePending());
            assertEquals(pending.getNextFireAt(), result.getNextFireAt());
            assertEquals(pending.getResourceVersion(), result.getResourceVersion());
            assertEquals("completed", result.getLastRunStatus());
        } finally { continueSave.countDown(); }
    }

    @Test
    void simultaneousDispatchersConsumeOnePendingOnlyOnce() throws Exception {
        settingsService.updateAllowParallelRuns(true, "test");
        var schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.QUEUE_ONE);
        var now = java.time.Instant.now();
        schedule.setQueueOnePending(true);
        schedule.setNextFireAt(now.plusSeconds(1800));
        schedulePort.save(schedule);
        var prepared = new java.util.concurrent.CyclicBarrier(2);
        doAnswer(call -> {
            Object result = call.callRealMethod();
            prepared.await(15, java.util.concurrent.TimeUnit.SECONDS);
            return result;
        }).when(commands).prepareRun(any(), isNull());
        doNothing().when(commands).dispatchStartRun(any());
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> schedules.dispatchDueSchedule(schedule.getId(), now));
            var second = pool.submit(() -> schedules.dispatchDueSchedule(schedule.getId(), now));
            first.get(20, java.util.concurrent.TimeUnit.SECONDS);
            second.get(20, java.util.concurrent.TimeUnit.SECONDS);
        }
        assertEquals(1, jdbcTemplate.queryForObject("select count(*) from runs where schedule_id = ?",
                Integer.class, schedule.getId()));
        assertFalse(schedulePort.findById(schedule.getId()).orElseThrow().isQueueOnePending());
        verify(commands).dispatchStartRun(any());
    }

    @Test
    void workerSeesCommittedRunAndScheduleAndTriggerPreservesCronCursor() {
        var schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.SKIP);
        var read = new TransactionTemplate(transactionManager);
        read.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        doAnswer(call -> {
            var id = call.getArgument(0, java.util.UUID.class);
            read.execute(status -> {
                assertTrue(runRepository.findById(id).isPresent());
                assertEquals(id, schedulePort.findById(schedule.getId()).orElseThrow().getLastRunId());
                return null;
            });
            return null;
        }).when(commands).dispatchStartRun(any());
        RunScheduleEntity triggered = schedules.triggerNow(schedule.getId());
        verify(commands).dispatchStartRun(triggered.getLastRunId());
        verify(workerTransport).wake(triggered.getLastRunId());
        assertEquals(schedule.getNextFireAt(), schedulePort.findById(schedule.getId()).orElseThrow().getNextFireAt());
    }

    @Test
    void httpCreationWakesTheWorkerAfterTheRunAndAliasAreVisible() throws Exception {
        var schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.SKIP);
        var read = new TransactionTemplate(transactionManager);
        read.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        doAnswer(call -> {
            var id = call.getArgument(0, java.util.UUID.class);
            read.executeWithoutResult(status -> {
                assertEquals(RunStatus.CREATED, runRepository.findById(id).orElseThrow().getStatus());
                assertEquals(1, jdbcTemplate.queryForObject("SELECT count(*) FROM run_repositories WHERE run_id = ?",
                        Integer.class, id));
            });
            return null;
        }).when(commands).dispatchStartRun(any());

        var runId = createRunViaApi(loginFresh("admin", "admin"), schedule.getProjectId(), schedule.getFlowCanonicalName(),
                "verify committed worker wake", "isolated_attempt_sessions", "require_all_gates");

        verify(workerTransport).wake(runId);
        verify(commands).dispatchStartRun(runId);
    }

    @Test
    void stopReturnsAcceptedAndWakesOnlyAfterItsFirstIntentCommits() throws Exception {
        var schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.SKIP);
        doNothing().when(commands).dispatchStartRun(any());
        UUID runId = schedules.triggerNow(schedule.getId()).getLastRunId();
        var token = loginFresh("admin", "admin");
        clearInvocations(workerTransport);

        var read = new TransactionTemplate(transactionManager);
        read.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        doAnswer(call -> {
            read.executeWithoutResult(status -> assertEquals("STOPPING", jdbcTemplate.queryForObject(
                    "SELECT status FROM runs WHERE id = ?", String.class, runId)));
            return null;
        }).when(workerTransport).wake(runId);

        for (int request = 0; request < 2; request++) {
            mockMvc.perform(post("/api/runs/{runId}/cancel", runId)
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isAccepted())
                    .andExpect(jsonPath("$.data.status").value("stopping"))
                    .andExpect(jsonPath("$.data.finished_at").doesNotExist());
        }

        verify(workerTransport, times(1)).wake(runId);
        assertEquals(1, jdbcTemplate.queryForObject("""
                SELECT count(*) FROM audit_events
                WHERE run_id = ? AND event_type = 'run_stop_requested' AND actor_id = 'admin' AND event_time IS NOT NULL
                """, Integer.class, runId));
        assertEquals("stopping", schedulePort.findById(schedule.getId()).orElseThrow().getLastRunStatus());
    }

    @ParameterizedTest
    @EnumSource(ScheduledWorkerTransition.class)
    void stopCanLockAScheduledRunWhileTheWorkerWaitsForItsSchedule(ScheduledWorkerTransition change)
            throws Exception {
        var schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.SKIP);
        doNothing().when(commands).dispatchStartRun(any());
        UUID runId = schedules.triggerNow(schedule.getId()).getLastRunId();
        jdbcTemplate.update("UPDATE runs SET status = ? WHERE id = ?", change.initialStatus.name(), runId);
        RunEntity snapshot = runRepository.findById(runId).orElseThrow();

        var scheduleLocked = new CompletableFuture<Integer>();
        var requestStop = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var stop = pool.submit(() -> new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                schedulePort.findByIdForUpdate(schedule.getId()).orElseThrow();
                scheduleLocked.complete(jdbcTemplate.queryForObject("SELECT pg_backend_pid()", Integer.class));
                waitForRelease(requestStop);
                jdbcTemplate.queryForObject("SELECT id FROM runs WHERE id = ? FOR UPDATE NOWAIT", UUID.class, runId);
                stops.requestStop(runId, null, locked -> {});
            }));
            try {
                int stopPid = scheduleLocked.get(5, TimeUnit.SECONDS);
                var worker = pool.submit(() -> change.apply(runState, snapshot));
                await().atMost(Duration.ofSeconds(5)).until(() -> Boolean.TRUE.equals(jdbcTemplate.queryForObject("""
                        SELECT EXISTS (
                            SELECT FROM pg_stat_activity activity
                            WHERE ? = ANY(pg_blocking_pids(activity.pid))
                        )
                        """, Boolean.class, stopPid)));
                requestStop.countDown();
                stop.get(5, TimeUnit.SECONDS);
                assertFalse(worker.get(5, TimeUnit.SECONDS));
                assertEquals(RunStatus.STOPPING, runRepository.findStatusById(runId).orElseThrow());
                assertEquals("stopping", schedulePort.findById(schedule.getId()).orElseThrow().getLastRunStatus());
            } finally {
                requestStop.countDown();
            }
        }
    }

    private enum ScheduledWorkerTransition {
        START(RunStatus.CREATED),
        WAIT_FOR_CAPACITY(RunStatus.RUNNING),
        RESUME(RunStatus.QUEUED),
        CRASH_DURING_START(RunStatus.CREATED),
        CRASH(RunStatus.RUNNING),
        INTERRUPTED_EXTERNAL_GATE(RunStatus.WAITING_EXTERNAL_GATE);

        private final RunStatus initialStatus;

        ScheduledWorkerTransition(RunStatus initialStatus) {
            this.initialStatus = initialStatus;
        }

        boolean apply(RunStateTxService state, RunEntity snapshot) {
            return switch (this) {
                case START -> state.markRunStarted(snapshot.getId(), Instant.now()).getStatus() == RunStatus.RUNNING;
                case WAIT_FOR_CAPACITY -> state.markRunQueued(snapshot.getId(), "acp_capacity").getStatus()
                        == RunStatus.QUEUED;
                case RESUME -> state.markRunResumed(snapshot.getId(), snapshot.getDebugContinuationEpoch(),
                        snapshot.getResourceVersion(), snapshot.getCurrentNodeId());
                case CRASH_DURING_START -> state.markRunStartCrashed(snapshot.getId(), "ABORTED_START",
                        "Worker restarted").getStatus() == RunStatus.CRASHED;
                case CRASH -> state.markRunCrashed(snapshot.getId(), "Worker restarted").getStatus() == RunStatus.CRASHED;
                case INTERRUPTED_EXTERNAL_GATE -> state.markExternalGateTransitionCrashed(snapshot.getId(),
                        UUID.randomUUID(), "Interrupted external Gate").getStatus() == RunStatus.CRASHED;
            };
        }
    }

    @Test
    void pauseDuringPreparationPreventsFinalization() {
        var schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.SKIP);
        doAnswer(call -> {
            Object prepared = call.callRealMethod();
            schedules.pause(schedule.getId());
            return prepared;
        }).when(commands).prepareRun(any(), isNull());
        schedules.triggerNow(schedule.getId());
        assertNull(schedulePort.findById(schedule.getId()).orElseThrow().getLastRunId());
        verify(commands, never()).dispatchStartRun(any());
    }

    @Test
    void configurationSavePreservesStatusWrittenAfterItWasRead() throws Exception {
        var schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.SKIP);
        var runId = java.util.UUID.randomUUID();
        schedule.setLastRunId(runId);
        schedule.setLastRunStatus("running");
        schedulePort.save(schedule);
        var tx = new TransactionTemplate(transactionManager);
        try (var worker = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            tx.execute(status -> {
                var stale = schedulePort.findById(schedule.getId()).orElseThrow();
                try {
                    worker.submit(() -> tx.execute(other -> schedulePort.updateLastRunStatusIfLastRunMatches(
                            schedule.getId(), runId, "failed", java.time.Instant.now()))).get(10, java.util.concurrent.TimeUnit.SECONDS);
                } catch (Exception ex) { throw new RuntimeException(ex); }
                stale.setCronExpr("0 0 * * * *");
                schedulePort.save(stale);
                return null;
            });
        }
        var saved = schedulePort.findById(schedule.getId()).orElseThrow();
        assertEquals("failed", saved.getLastRunStatus());
        assertEquals("0 0 * * * *", saved.getCronExpr());
    }
}
