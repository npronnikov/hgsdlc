package ru.hgd.sdlc.runtime;

import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.bootstrap.TestSchedulerJobSelectionConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.http.MediaType;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.project.port.in.ProjectAccess;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunScheduleState;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerAdapter;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopService;
import ru.hgd.sdlc.application.execution.service.PreparedRunCreation;
import ru.hgd.sdlc.application.execution.service.RunCreationPreparationService;
import ru.hgd.sdlc.application.execution.service.RunScheduleDispatchJob;
import ru.hgd.sdlc.application.execution.service.RunScheduleService;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.idempotency.OperationGateway;
import ru.hgd.sdlc.application.idempotency.port.out.IdempotencyRepository;
import ru.hgd.sdlc.application.scheduling.ScheduledRunWake;
import ru.hgd.sdlc.application.scheduling.ScheduledJobHandler;
import ru.hgd.sdlc.application.scheduling.SchedulerInvocationExecutor;
import ru.hgd.sdlc.application.scheduling.SchedulerInvocationJournal;
import ru.hgd.sdlc.application.scheduling.SchedulerExecutionState;
import ru.hgd.sdlc.application.scheduling.SchedulerJobName;
import ru.hgd.sdlc.application.scheduling.SchedulerJobResult;
import ru.hgd.sdlc.application.scheduling.SchedulerTarget;
import ru.hgd.sdlc.application.scheduling.SchedulerTaskData;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.WorkerSchemaTestDatabase;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunScheduleEntity;
import ru.hgd.sdlc.domain.execution.RunScheduleOverlapStrategy;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.idempotency.IdempotencyRecord;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Real independent PostgreSQL transactions; also inherits the schedule/runtime regression suite. */
@Testcontainers(disabledWithoutDocker = true)
@DirtiesContext
@ActiveProfiles(value = "test", inheritProfiles = false)
@Import(TestSchedulerJobSelectionConfiguration.class)
@SpringBootTest(classes = HgdSdlcApplication.class, properties = {
        "hgsdlc.scheduler.enabled=true", "test.scheduler.jobs=run-schedule-dispatch",
        "test.scheduler.calendar-initial-delay=1h"
})
class RunCreationPostgresTest extends RunScheduleRuntimeIntegrationTest {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");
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

    @Autowired RunScheduleService schedules;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired IdempotencyRepository idempotency;
    @Autowired OperationGateway operations;
    @Autowired AuthorizationService authorization;
    @Autowired ProjectAccess projectAccess;
    @Autowired OwnedRunStopService stops;
    @Autowired WorkerRegistrationSession worker;
    @Autowired RunWorkerQueueRepository queue;
    @Autowired OwnedRunScheduleState calendar;
    @Autowired SchedulerInvocationJournal journal;
    @Autowired SchedulerInvocationExecutor scheduler;
    @SpyBean ExecutionRunScheduleRepository schedulePort;
    @SpyBean RunCreationPreparationService preparation;
    @MockBean RunWorkerAdapter workerTransport;
    @SpyBean ScheduledRunWake scheduledWake;
    @SpyBean OwnedRunDispatcher ownedDispatcher;

    @BeforeEach
    void holdImmediateWakeForTransactionChecks() {
        awaitWorkerSettingsApplied(worker.identity().workerId());
        clearInvocations(workerTransport, scheduledWake);
    }

    @Override
    protected void dispatchScheduleTick() {
        awaitWorkerSettingsApplied(worker.identity().workerId());
        var task = SchedulerTaskData.create(SchedulerJobName.RUN_SCHEDULE_DISPATCH, null, Instant.now());
        journal.createOrRead(task);
        assertEquals(SchedulerExecutionState.SUCCEEDED, scheduler.execute(task.invocationId(), SchedulerTarget.global()).state());
    }

    @Override
    protected RunEntity persistScheduleBlocker(RunEntity template) {
        awaitWorkerSettingsApplied(worker.identity().workerId());
        var create = new CreateRunCommand(template.getProjectId(), template.getTargetBranch(), template.getFlowCanonicalName(),
                template.getFeatureRequest(), "run_console", "isolated_attempt_sessions", "local", "require_all_gates",
                null, java.util.Map.of(), java.util.List.of(), false, null, null, java.util.List.of("main"),
                java.util.Map.of(), "main", java.util.Map.of("main", template.getTargetBranch()));
        RunEntity run = createWithoutWake(create);
        run.setScheduleId(template.getScheduleId());
        run.setScheduledFor(template.getScheduledFor());
        run.setStatus(template.getStatus());
        return runRepository.save(run);
    }

    @Override
    protected void recordPendingWindow(RunScheduleEntity schedule) {
        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                calendar.setPendingFire(schedule.getId(), schedule.getNextFireAt()));
    }

    private PreparedRunCreation prepare(CreateRunCommand command) {
        awaitWorkerSettingsApplied(worker.identity().workerId());
        return preparation.prepareRun(command, null);
    }

    private RunEntity createWithoutWake(CreateRunCommand command) {
        var prepared = prepare(command);
        return prepared.persist();
    }

    private RunEntity createBenchmarkWithoutWake(CreateRunCommand command) {
        awaitWorkerSettingsApplied(worker.identity().workerId());
        var prepared = preparation.prepareBenchmarkRun(command, worker.identity());
        return prepared.persist();
    }

    private RunScheduleEntity trigger(UUID scheduleId) {
        awaitWorkerSettingsApplied(worker.identity().workerId());
        return schedules.triggerNow(scheduleId, UUID.randomUUID().toString(), userRepository.findByUsername("admin").orElseThrow());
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
        var run = createWithoutWake(command(schedule, "main", "run_console", false));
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

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void contenderRefreshesAuthorizationAfterReservationWait(boolean commitWinner) throws Exception {
        var schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.QUEUE_ONE);
        var project = projectRepository.findById(schedule.getProjectId()).orElseThrow();
        var actor = createTeamUser("receipt-contender-" + UUID.randomUUID(), "test", TeamRole.DEV, project.getTeamId());
        var request = OperationGateway.Request.userHttp(UUID.randomUUID().toString(), "runs.create", "hash",
                String.class, actor.getId(), actor.getCreatedAt());
        var expected = new OperationGateway.Response<>(201, "completed");
        Runnable authorized = () -> projectAccess.requireLaunchFromRunConsole(project.getId(),
                userRepository.findById(actor.getId()).orElseThrow());
        var reserved = new CountDownLatch(1);
        var releaseWinner = new CountDownLatch(1);
        var contenderPid = new CompletableFuture<Integer>();

        try (var pool = Executors.newFixedThreadPool(2)) {
            var winner = pool.submit(() -> operations.command(request, authorized, () -> null, ignored -> {
                reserved.countDown();
                waitForRelease(releaseWinner);
                if (!commitWinner) {
                    throw new IllegalStateException("Injected winner rollback");
                }
                return expected;
            }));
            try {
                assertTrue(reserved.await(10, TimeUnit.SECONDS));
                var contender = pool.submit(() -> operations.command(request, authorized, () -> {
                    contenderPid.complete(jdbcTemplate.queryForObject("SELECT pg_backend_pid()", Integer.class));
                    return null;
                }, ignored -> fail("Concurrent replay must not execute business changes")));
                int pid = contenderPid.get(10, TimeUnit.SECONDS);
                await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertEquals("Lock", jdbcTemplate
                        .queryForObject("SELECT wait_event_type FROM pg_stat_activity WHERE pid = ?", String.class, pid)));

                actor.setTeamRole(TeamRole.PRODUCT_OWNER);
                userRepository.save(actor);
                releaseWinner.countDown();
                if (commitWinner) {
                    assertEquals(expected, winner.get(10, TimeUnit.SECONDS));
                } else {
                    var winnerFailure = assertThrows(java.util.concurrent.ExecutionException.class,
                            () -> winner.get(10, TimeUnit.SECONDS));
                    assertInstanceOf(ForbiddenException.class, winnerFailure.getCause());
                }
                var failure = assertThrows(java.util.concurrent.ExecutionException.class,
                        () -> contender.get(10, TimeUnit.SECONDS));
                assertInstanceOf(ForbiddenException.class, failure.getCause());
                if (!commitWinner) {
                    assertTrue(idempotency.findByIdempotencyKeyAndScope(request.key(), request.scope()).isEmpty());
                    actor.setTeamRole(TeamRole.DEV);
                    userRepository.save(actor);
                    assertEquals(expected, operations.command(request, authorized, () -> null, ignored -> expected));
                }
                assertEquals(actor.getId(), idempotency.findByIdempotencyKeyAndScope(request.key(), request.scope())
                        .orElseThrow().getActorUserId());
            } finally {
                releaseWinner.countDown();
            }
        }
    }

    @Test
    void acceptancePersistsMutationAndReceiptBeforeWakeAndRollbackReleasesTheKey() {
        var schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.QUEUE_ONE);
        var run = createWithoutWake(command(schedule, "main", "run_console", false));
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
        var first = prepare(command(schedule, "main", "run_console", false));
        var second = prepare(command(schedule, secondBranch, "run_console", false));
        try (var workers = java.util.concurrent.Executors.newFixedThreadPool(2)) {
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
        var manual = prepare(command(schedule, "main", "run_console", false));
        try (var worker = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            doAnswer(call -> {
                Object result = call.callRealMethod();
                prepared.countDown();
                assertTrue(release.await(10, java.util.concurrent.TimeUnit.SECONDS));
                return result;
            }).when(preparation).prepareRun(any(), isNull());
            var triggered = worker.submit(() -> trigger(schedule.getId()));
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
        createBenchmarkWithoutWake(command(schedule, "main", "benchmark", false));
        var ordinary = createWithoutWake(command(schedule, "main", "run_console", false));
        assertEquals(RunStatus.CREATED, ordinary.getStatus());
        assertFalse(ordinary.isDebugMode());
        assertThrows(ru.hgd.sdlc.application.execution.exception.RunParallelismConflictException.class,
                () -> createBenchmarkWithoutWake(command(schedule, "main", "benchmark", false)));
        var debug = createWithoutWake(command(schedule, "main", "flow_debugger", true));
        assertTrue(debug.isDebugMode());
        assertEquals(RunStatus.CREATED, debug.getStatus());
    }

    @Test
    void ordinaryRunCanStartWhileDebugRunIsActive() {
        var schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.SKIP);
        var debug = createWithoutWake(command(schedule, "main", "run_console", true));
        assertTrue(debug.isDebugMode());
        assertEquals(RunStatus.CREATED, debug.getStatus());
        var ordinary = createWithoutWake(command(schedule, "main", "run_console", false));
        assertEquals(RunStatus.CREATED, ordinary.getStatus());
        assertFalse(ordinary.isDebugMode());
    }

    @ParameterizedTest
    @EnumSource(value = RunStatus.class, names = {"CREATED", "PUBLISH_FAILED"})
    void branchConflictIdentifiesBlockingRunAndStatus(RunStatus blockingStatus) {
        var schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.SKIP);
        var command = command(schedule, "main", "run_console", false);
        var blocker = createWithoutWake(command);
        if (blockingStatus != RunStatus.CREATED) {
            blocker.setStatus(blockingStatus);
            runRepository.save(blocker);
        }
        var conflict = assertThrows(ConflictException.class, () -> createWithoutWake(command));
        assertTrue(conflict.getMessage().contains("Cannot start run for target branch 'main'"));
        assertTrue(conflict.getMessage().contains("blocking run " + blocker.getId()));
        assertTrue(conflict.getMessage().contains("status " + blockingStatus.name().toLowerCase(java.util.Locale.ROOT)));
        assertTrue(conflict.getMessage().contains("Retry publish or cancel the blocking run"));
    }

    @Test
    void missingFlowRejectsAdmissionWithoutReceipt() throws Exception {
        var schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.SKIP);
        String key = UUID.randomUUID().toString();
        var result = submitRun(schedule.getProjectId(), "missing-flow@1.0", key, Map.of())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("not_found"))
                .andExpect(jsonPath("$.error.message").value("Flow not found: missing-flow@1.0"))
                .andReturn();
        assertInstanceOf(ru.hgd.sdlc.domain.shared.NotFoundException.class, result.getResolvedException());
        assertRejectedAdmission(key, 0);
    }

    @Test
    void duplicateRunningRunRejectsAdmissionBeforeAnotherReceipt() throws Exception {
        var schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.SKIP);
        var blocker = createWithoutWake(command(schedule, "main", "run_console", false));
        blocker.setStatus(RunStatus.RUNNING);
        runRepository.save(blocker);
        String key = UUID.randomUUID().toString();
        var result = submitRun(schedule.getProjectId(), schedule.getFlowCanonicalName(), key, Map.of())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("conflict"))
                .andExpect(jsonPath("$.error.message").value(containsString("Cannot start run for target branch 'main'")))
                .andExpect(jsonPath("$.error.message").value(containsString("blocking run " + blocker.getId())))
                .andExpect(jsonPath("$.error.message").value(containsString("status running")))
                .andReturn();
        assertInstanceOf(ru.hgd.sdlc.application.execution.exception.RunParallelismConflictException.class,
                result.getResolvedException());
        assertRejectedAdmission(key, 1);
    }

    @Test
    void missingEnvironmentRequirementsRejectAdmissionWithoutPersistence() throws Exception {
        var schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.SKIP);
        var flow = createPublishedFlow("ctrl-env-required-flow", aiEnvFlowYaml("ctrl-env-required-flow"), "ai-step");
        String key = UUID.randomUUID().toString();
        var result = submitRun(schedule.getProjectId(), flow.getCanonicalName(), key, Map.of("ticket", "ABC-1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("validation_error"))
                .andExpect(jsonPath("$.error.message").value(containsString("Missing env variables: team")))
                .andReturn();
        assertInstanceOf(ValidationException.class, result.getResolvedException());
        assertRejectedAdmission(key, 0);
    }

    private String aiEnvFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: AI Env Flow
                description: Controller test AI env flow
                status: published
                start_node_id: ai-step
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: ai-step
                    title: AI Step
                    type: ai
                    routing_type: static
                    execution_context: []
                    instruction: |
                      Use ticket ${env.ticket} and team ${env["team"]}.
                    skill_refs: []
                    produced_artifacts: []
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

    private ResultActions submitRun(UUID projectId, String flowName, String key, Map<String, Object> env) throws Exception {
        awaitWorkerSettingsApplied(worker.identity().workerId());
        return mockMvc.perform(post("/api/runs")
                .header("Authorization", "Bearer " + loginFresh("admin", "admin"))
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                        "project_id", projectId, "flow_canonical_name", flowName,
                        "feature_request", "Verify rejected admission", "ai_session_mode", "isolated_attempt_sessions",
                        "publish_mode", "local", "env", env))));
    }

    private void assertRejectedAdmission(String key, int existingRuns) {
        assertEquals(existingRuns, jdbcTemplate.queryForObject("SELECT count(*) FROM runs", Integer.class));
        assertEquals(existingRuns, jdbcTemplate.queryForObject("SELECT count(*) FROM run_repositories", Integer.class));
        assertEquals(0, jdbcTemplate.queryForObject("SELECT count(*) FROM run_input_files", Integer.class));
        assertEquals(0, jdbcTemplate.queryForObject("SELECT count(*) FROM idempotency_keys WHERE idempotency_key = ?",
                Integer.class, key));
        verifyNoInteractions(workerTransport);
    }

    @Test
    void rollbackReleasesProjectLockWithoutLeavingBlockingRun() throws Exception {
        var schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.SKIP);
        var first = prepare(command(schedule, "main", "run_console", false));
        var second = prepare(command(schedule, "main", "run_console", false));
        try (var worker = java.util.concurrent.Executors.newSingleThreadExecutor()) {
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
        int bindingsBefore = jdbcTemplate.queryForObject("select count(*) from run_repositories", Integer.class);
        doAnswer(call -> {
            RunScheduleEntity value = call.getArgument(0);
            if (value.getLastRunId() != null) { throw new IllegalStateException("injected finalization failure"); }
            return call.callRealMethod();
        }).when(schedulePort).saveAndFlush(any());
        assertThrows(IllegalStateException.class, () -> trigger(schedule.getId()));
        assertEquals(runsBefore, jdbcTemplate.queryForObject("select count(*) from runs", Integer.class));
        assertEquals(auditsBefore, jdbcTemplate.queryForObject("select count(*) from audit_events", Integer.class));
        assertEquals(bindingsBefore, jdbcTemplate.queryForObject("select count(*) from run_repositories", Integer.class));
        assertNull(schedulePort.findById(schedule.getId()).orElseThrow().getLastRunId());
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

    @ParameterizedTest
    @EnumSource(RunScheduleOverlapStrategy.class)
    void globalConflictPreservesPreviousRunAndDoesNotRewritePending(RunScheduleOverlapStrategy strategy) {
        var schedule = createActiveDueSchedule(strategy);
        var previousTemplate = activeRunForSchedule(schedule);
        previousTemplate.setStatus(RunStatus.COMPLETED);
        var previous = persistScheduleBlocker(previousTemplate);
        var blockerTemplate = activeRunForSchedule(schedule);
        blockerTemplate.setScheduleId(null);
        var blocker = persistScheduleBlocker(blockerTemplate);
        schedule.setLastRunId(previous.getId());
        schedule.setLastRunStatus("completed");
        var saved = schedulePort.save(schedule);
        Instant fire = saved.getNextFireAt();
        clearInvocations(scheduledWake, workerTransport);

        dispatchScheduleTick();

        var blocked = schedulePort.findById(schedule.getId()).orElseThrow();
        assertEquals(previous.getId(), blocked.getLastRunId());
        assertEquals("completed", blocked.getLastRunStatus());
        assertTrue(blocked.getNextFireAt().isAfter(fire));
        assertEquals(strategy == RunScheduleOverlapStrategy.QUEUE_ONE, blocked.isQueueOnePending());
        if (strategy == RunScheduleOverlapStrategy.START_ANYWAY) {
            assertEquals("SCHEDULE_RUN_PARALLELISM_BLOCKED", blocked.getLastLaunchErrorCode());
            assertTrue(blocked.getLastLaunchErrorMessage().contains(blocker.getId().toString()));
        } else {
            assertNull(blocked.getLastLaunchErrorCode());
        }
        assertEquals(1, jdbcTemplate.queryForObject("SELECT count(*) FROM runs WHERE schedule_id=?", Integer.class, schedule.getId()));
        verify(scheduledWake, never()).wakeAfterCommit(any(), any());
        verify(workerTransport, never()).wake(any());

        if (strategy == RunScheduleOverlapStrategy.QUEUE_ONE) {
            assertEquals(fire, calendar.pendingFire(schedule.getId()));
            dispatchScheduleTick();
            var retained = schedulePort.findById(schedule.getId()).orElseThrow();
            assertEquals(blocked.getResourceVersion(), retained.getResourceVersion());
            assertEquals(blocked.getNextFireAt(), retained.getNextFireAt());
            assertTrue(retained.isQueueOnePending());
            assertEquals(fire, calendar.pendingFire(schedule.getId()));
            assertEquals(previous.getId(), retained.getLastRunId());
            assertEquals("completed", retained.getLastRunStatus());
            assertEquals(1, jdbcTemplate.queryForObject("SELECT count(*) FROM runs WHERE schedule_id=?", Integer.class, schedule.getId()));
            verify(scheduledWake, never()).wakeAfterCommit(any(), any());

            var completedBlocker = runRepository.findById(blocker.getId()).orElseThrow();
            completedBlocker.setStatus(RunStatus.COMPLETED);
            runRepository.save(completedBlocker);
            dispatchScheduleTick();

            var launched = schedulePort.findById(schedule.getId()).orElseThrow();
            assertNotNull(launched.getLastRunId());
            assertNotEquals(previous.getId(), launched.getLastRunId());
            assertFalse(launched.isQueueOnePending());
            assertNull(calendar.pendingFire(schedule.getId()));
            assertNull(launched.getLastLaunchErrorCode());
            assertEquals(fire, runRepository.findById(launched.getLastRunId()).orElseThrow().getScheduledFor());
            assertEquals(2, jdbcTemplate.queryForObject("SELECT count(*) FROM runs WHERE schedule_id=?", Integer.class, schedule.getId()));
            verify(scheduledWake, times(1)).wakeAfterCommit(any(), eq(launched.getLastRunId()));
        } else {
            assertNull(calendar.pendingFire(schedule.getId()));
        }
    }

    @Test
    void dueScheduleSkipsOwnActiveRunWithoutPreparing() {
        var schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.SKIP);
        var blocker = persistScheduleBlocker(activeRunForSchedule(schedule));
        clearInvocations(preparation);

        dispatchScheduleTick();

        var updated = schedulePort.findById(schedule.getId()).orElseThrow();
        assertTrue(updated.getNextFireAt().isAfter(schedule.getNextFireAt()));
        assertNull(calendar.pendingFire(schedule.getId()));
        assertFalse(updated.isQueueOnePending());
        assertNull(updated.getLastLaunchErrorCode());
        assertEquals(1, jdbcTemplate.queryForObject("SELECT count(*) FROM runs WHERE schedule_id=?", Integer.class, schedule.getId()));
        assertNotNull(runRepository.findById(blocker.getId()).orElseThrow());
        verify(preparation, never()).prepareRun(any(), any());
    }

    @Test
    void manualTriggerPreservesCalendarOnGlobalBranchConflict() {
        var schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.QUEUE_ONE);
        var blocker = persistScheduleBlocker(activeRunForSchedule(schedule));
        var before = schedulePort.findById(schedule.getId()).orElseThrow();
        clearInvocations(workerTransport);

        var result = trigger(schedule.getId());

        assertEquals("SCHEDULE_RUN_PARALLELISM_BLOCKED", result.getLastLaunchErrorCode());
        assertTrue(result.getLastLaunchErrorMessage().contains(blocker.getId().toString()));
        assertEquals(before.getNextFireAt(), result.getNextFireAt());
        assertEquals(before.getLastRunId(), result.getLastRunId());
        assertFalse(result.isQueueOnePending());
        assertNull(calendar.pendingFire(schedule.getId()));
        assertEquals(1, jdbcTemplate.queryForObject("SELECT count(*) FROM runs WHERE schedule_id=?", Integer.class, schedule.getId()));
        verify(workerTransport, never()).wake(any());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void knownCalendarPreparationFailureConsumesPendingAndKeepsLastRun(boolean conflict) {
        var schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.QUEUE_ONE);
        var template = activeRunForSchedule(schedule);
        template.setStatus(RunStatus.COMPLETED);
        var previous = persistScheduleBlocker(template);
        schedule.setLastRunId(previous.getId());
        schedule.setLastRunStatus("completed");
        var fire = schedule.getNextFireAt();
        schedule.setNextFireAt(Instant.now().plusSeconds(1800).truncatedTo(java.time.temporal.ChronoUnit.MICROS));
        schedule.setQueueOnePending(true);
        var saved = schedulePort.save(schedule);
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> calendar.setPendingFire(schedule.getId(), fire));
        RuntimeException failure = conflict ? new ru.hgd.sdlc.domain.shared.ConflictException("unrelated conflict")
                : new ru.hgd.sdlc.domain.shared.ValidationException("invalid configuration");
        clearInvocations(preparation, scheduledWake);
        doThrow(failure).when(preparation).prepareRun(any(), isNull());
        var logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(RunScheduleService.class);
        var appender = new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        try {
            dispatchScheduleTick();
            dispatchScheduleTick();
            var updated = schedulePort.findById(schedule.getId()).orElseThrow();
            assertFalse(updated.isQueueOnePending());
            assertNull(calendar.pendingFire(schedule.getId()));
            assertEquals(saved.getNextFireAt(), updated.getNextFireAt());
            assertEquals(previous.getId(), updated.getLastRunId());
            assertEquals("completed", updated.getLastRunStatus());
            assertEquals("SCHEDULE_RUN_CREATE_FAILED", updated.getLastLaunchErrorCode());
            assertEquals(failure.getMessage(), updated.getLastLaunchErrorMessage());
            assertTrue(appender.list.stream().anyMatch(event -> event.getFormattedMessage().contains(
                    "schedule_run_create_failed schedule_id=" + schedule.getId()) && event.getThrowableProxy() != null
                    && failure.getMessage().equals(event.getThrowableProxy().getMessage())));
            verify(preparation, times(1)).prepareRun(any(), isNull());
            verify(scheduledWake, never()).wakeAfterCommit(any(), any());
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    void simultaneousDispatchersConsumeOnePendingOnlyOnce() throws Exception {
        settingsService.updateAllowParallelRuns(true, "test");
        awaitWorkerSettingsApplied(worker.identity().workerId());
        var schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.QUEUE_ONE);
        var now = java.time.Instant.now();
        schedule.setQueueOnePending(true);
        schedule.setNextFireAt(now.plusSeconds(1800));
        schedulePort.save(schedule);
        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                calendar.setPendingFire(schedule.getId(), now.minusSeconds(30)));
        var prepared = new java.util.concurrent.CyclicBarrier(2);
        doAnswer(call -> {
            Object result = call.callRealMethod();
            prepared.await(15, java.util.concurrent.TimeUnit.SECONDS);
            return result;
        }).when(preparation).prepareRun(any(), isNull());
        var firstTask = SchedulerTaskData.create(SchedulerJobName.RUN_SCHEDULE_DISPATCH, null, now);
        var secondTask = SchedulerTaskData.create(SchedulerJobName.RUN_SCHEDULE_DISPATCH, null, now.plusSeconds(1));
        journal.createOrRead(firstTask);
        journal.createOrRead(secondTask);
        // The global handler serializes invocations inside a JVM. A second real job instance models another replica.
        var replica = fixtureContext.getAutowireCapableBeanFactory().createBean(RunScheduleDispatchJob.class);
        var replicaHandler = new ScheduledJobHandler() {
            @Override
            public SchedulerJobName job() {
                return SchedulerJobName.RUN_SCHEDULE_DISPATCH;
            }

            @Override
            public SchedulerJobResult execute(Context context) {
                return replica.dispatchScheduled(context, scheduledWake);
            }
        };
        try (var replicaExecutor = new SchedulerInvocationExecutor(journal, java.util.List.of(replicaHandler),
                        Duration.ofMinutes(1), Duration.ofSeconds(10));
             var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> scheduler.execute(firstTask.invocationId(), SchedulerTarget.global()));
            var second = pool.submit(() -> replicaExecutor.execute(secondTask.invocationId(), SchedulerTarget.global()));
            assertEquals(SchedulerExecutionState.SUCCEEDED, first.get(20, java.util.concurrent.TimeUnit.SECONDS).state());
            assertEquals(SchedulerExecutionState.SUCCEEDED, second.get(20, java.util.concurrent.TimeUnit.SECONDS).state());
        } finally {
            fixtureContext.getAutowireCapableBeanFactory().destroyBean(replica);
        }
        assertEquals(1, jdbcTemplate.queryForObject("select count(*) from runs where schedule_id = ?",
                Integer.class, schedule.getId()));
        assertFalse(schedulePort.findById(schedule.getId()).orElseThrow().isQueueOnePending());
        assertNull(calendar.pendingFire(schedule.getId()));
        verify(scheduledWake, times(1)).wakeAfterCommit(any(), any());
    }

    @Test
    void scheduledExecutorRejectionKeepsConsumedPendingAndDurableRun() {
        var schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.QUEUE_ONE);
        var now = Instant.now();
        schedule.setQueueOnePending(true);
        schedule.setNextFireAt(now.plusSeconds(1800));
        schedulePort.save(schedule);
        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                calendar.setPendingFire(schedule.getId(), now.minusSeconds(30)));
        var rejected = new java.util.concurrent.atomic.AtomicInteger();
        var dispatcher = new OwnedRunDispatcher(worker.identity(), queue, () -> true,
                task -> {
                    rejected.incrementAndGet();
                    throw new java.util.concurrent.RejectedExecutionException("Fixture executor rejected wake");
                }, run -> fail("Rejected work must not advance"), stop -> fail("Stop was not requested"));
        doAnswer(call -> dispatcher.wake(call.getArgument(0), call.getArgument(1)))
                .when(ownedDispatcher).wake(eq(worker.identity()), any(UUID.class));

        dispatchScheduleTick();

        var updated = schedulePort.findById(schedule.getId()).orElseThrow();
        UUID runId = updated.getLastRunId();
        assertNotNull(runId);
        assertEquals(1, rejected.get());
        assertFalse(updated.isQueueOnePending());
        assertNull(calendar.pendingFire(schedule.getId()));
        assertEquals("created", updated.getLastRunStatus());
        assertNull(updated.getLastLaunchErrorCode());
        assertEquals(RunStatus.CREATED, runRepository.findStatusById(runId).orElseThrow());
        assertEquals(0, jdbcTemplate.queryForObject("SELECT count(*) FROM node_executions WHERE run_id=?",
                Integer.class, runId));

        wakeOwnedRun(runId);
        waitForRunStatus(runId, Duration.ofSeconds(15), RunStatus.COMPLETED);
        assertEquals(1, jdbcTemplate.queryForObject("SELECT count(*) FROM runs WHERE schedule_id=?",
                Integer.class, schedule.getId()));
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
        }).when(workerTransport).wake(any());
        RunScheduleEntity triggered = trigger(schedule.getId());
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
        }).when(workerTransport).wake(any());

        var runId = createRunViaApi(loginFresh("admin", "admin"), schedule.getProjectId(), schedule.getFlowCanonicalName(),
                "verify committed worker wake", "isolated_attempt_sessions", "require_all_gates");

        verify(workerTransport).wake(runId);
    }

    @Test
    void committedCreatedRunCompletesWhenTheOwnerReceivesWake() throws Exception {
        var schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.SKIP);
        UUID runId = createRunViaApi(loginFresh("admin", "admin"), schedule.getProjectId(),
                schedule.getFlowCanonicalName(), "Execute committed Run on the owner");
        assertEquals(RunStatus.CREATED, runRepository.findStatusById(runId).orElseThrow());
        verify(workerTransport).wake(runId);

        wakeOwnedRun(runId);
        assertEquals(RunStatus.COMPLETED, waitForRunStatus(runId, Duration.ofSeconds(15), RunStatus.COMPLETED).getStatus());
        assertEquals(1, jdbcTemplate.queryForObject("""
                SELECT count(*) FROM node_executions WHERE run_id=? AND status='SUCCEEDED'
                """, Integer.class, runId));
    }

    @Test
    void stopReturnsAcceptedAndWakesOnlyAfterItsFirstIntentCommits() throws Exception {
        var schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.SKIP);
        UUID runId = trigger(schedule.getId()).getLastRunId();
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
        wakeOwnedRun(runId);
        assertEquals(RunStatus.CANCELLED, waitForRunStatus(runId, Duration.ofSeconds(15), RunStatus.CANCELLED).getStatus());
        assertEquals(0, jdbcTemplate.queryForObject("SELECT count(*) FROM node_executions WHERE run_id=?",
                Integer.class, runId));
    }

    @ParameterizedTest
    @EnumSource(value = RunStatus.class, names = {"CREATED", "RUNNING", "QUEUED", "WAITING_EXTERNAL_GATE"})
    void stopCanLockAScheduledRunWhileTheWorkerWaitsForItsSchedule(RunStatus initialStatus)
            throws Exception {
        var schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.SKIP);
        UUID runId = trigger(schedule.getId()).getLastRunId();
        jdbcTemplate.update("UPDATE runs SET status = ? WHERE id = ?", initialStatus.name(), runId);
        var snapshot = queue.findOwnedRun(worker.identity(), runId).orElseThrow();
        assertEquals(initialStatus, snapshot.status());
        RunWork fence = snapshot.fence();
        assertTrue(Boolean.TRUE.equals(new TransactionTemplate(transactionManager)
                .execute(status -> queue.lockForTransition(fence, initialStatus))));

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
                var worker = pool.submit(() -> new TransactionTemplate(transactionManager)
                        .execute(status -> queue.lockForTransition(fence, initialStatus)));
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

    @Test
    void pauseDuringPreparationPreventsFinalization() {
        var schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.SKIP);
        doAnswer(call -> {
            Object prepared = call.callRealMethod();
            schedules.pause(schedule.getId());
            return prepared;
        }).when(preparation).prepareRun(any(), isNull());
        assertThrows(ValidationException.class, () -> trigger(schedule.getId()));
        assertNull(schedulePort.findById(schedule.getId()).orElseThrow().getLastRunId());
        verify(workerTransport, never()).wake(any());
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
