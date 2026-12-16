package ru.hgd.sdlc.runtime;

import liquibase.Contexts;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.adapters.persistence.execution.RunWorkerQueueRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.execution.WorkerRegistryRepositoryImpl;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerAdapter;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Registration;
import ru.hgd.sdlc.application.execution.port.out.WorkerWakeSender;
import ru.hgd.sdlc.application.execution.service.RunWorkerApplicationService;
import ru.hgd.sdlc.application.execution.service.RunWorkerWakeRouter;
import ru.hgd.sdlc.application.execution.service.WorkerPlacementService;
import ru.hgd.sdlc.application.execution.service.WorkerRouteDirectory;

import ru.hgd.sdlc.domain.execution.RunStatus;

import java.net.URI;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Testcontainers(disabledWithoutDocker = true)
class OwnedRunQueuePostgresTest {
    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");
    private static final Duration FRESHNESS = Duration.ofSeconds(120);
    private static final OffsetDateTime CREATED = OffsetDateTime.parse("2026-01-01T10:00:00Z");
    private static final UUID PROJECT = UUID.randomUUID();

    private static JdbcTemplate jdbc;
    private static WorkerRegistryRepositoryImpl registry;
    private static RunWorkerQueueRepository queue;
    private static WorkerPlacementService placement;
    private static TransactionTemplate transaction;

    @BeforeAll
    static void migrate() throws Exception {
        var source = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(source);
        var named = new NamedParameterJdbcTemplate(source);
        registry = new WorkerRegistryRepositoryImpl(named);
        queue = new RunWorkerQueueRepositoryImpl(named, registry, true);
        placement = new WorkerPlacementService(registry, queue);
        transaction = new TransactionTemplate(new DataSourceTransactionManager(source));
        try (var connection = source.getConnection(); var resources = new ClassLoaderResourceAccessor()) {
            var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            new Liquibase("db/changelog/test-worker-execution-v2-schema.yaml", resources, database)
                    .update(new Contexts("worker-v2-schema"));
        }
    }

    @BeforeEach
    void clearRunsAndRegistrations() {
        jdbc.execute("TRUNCATE runs, run_workers CASCADE");
    }

    @Test
    void pendingGateReferenceClearsAndItsAcceptedBytesCascadeWhenGateIsRemoved() {
        var owner = ready("worker-a", 3);
        var run = insertRun(owner.workerId(), "WAITING_GATE", "PENDING", "RUN_CONSOLE", CREATED, false);
        var execution = UUID.randomUUID();
        var gate = UUID.randomUUID();
        var command = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO node_executions(id, run_id, node_id, node_kind, attempt_no, status, started_at)
                VALUES (?, ?, 'input', 'human_input', 1, 'WAITING_GATE', ?)
                """, execution, run, CREATED);
        jdbc.update("""
                INSERT INTO gate_instances(id, run_id, node_execution_id, node_id, gate_kind, status, opened_at)
                VALUES (?, ?, ?, 'input', 'HUMAN_INPUT', 'AWAITING_INPUT', ?)
                """, gate, run, execution, CREATED);

        assertThat(jdbc.queryForObject("SELECT pending_gate_id FROM runs WHERE id = ?", UUID.class, run)).isNull();
        assertThatThrownBy(() -> jdbc.update("UPDATE runs SET pending_gate_id = ? WHERE id = ?", UUID.randomUUID(), run))
                .isInstanceOf(DataIntegrityViolationException.class);
        jdbc.update("UPDATE runs SET pending_gate_id = ? WHERE id = ?", gate, run);
        jdbc.update("""
                INSERT INTO run_input_files(run_id, source_id, file_no, gate_id, file_name, content)
                VALUES (?, ?, 0, ?, 'answer.txt', ?)
                """, run, command, gate, new byte[] {1, 2, 3});
        assertThat(jdbc.queryForObject("SELECT pending_gate_id FROM runs WHERE id = ?", UUID.class, run))
                .isEqualTo(gate);
        assertThat(jdbc.queryForObject("SELECT content FROM run_input_files WHERE source_id = ?", byte[].class, command))
                .containsExactly(new byte[] {1, 2, 3});

        jdbc.update("DELETE FROM gate_instances WHERE id = ?", gate);
        assertThat(jdbc.queryForObject("SELECT pending_gate_id FROM runs WHERE id = ?", UUID.class, run)).isNull();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM run_input_files WHERE source_id = ?", Long.class, command))
                .isZero();
    }

    @Test
    void queueReadsOnlyTheOwnerAndPagesWithStopFirstAndStableOrder() {
        ready("worker-a", 3);
        ready("worker-b", 3);
        var earlier = insertRun("worker-a", "QUEUED", "PENDING", "RUN_CONSOLE", CREATED, false, new UUID(0, 1));
        var tied = insertRun("worker-a", "CREATED", "PENDING", "RUN_CONSOLE", CREATED, false, new UUID(0, 2));
        var publish = insertRun("worker-a", "WAITING_PUBLISH", "PENDING", "RUN_CONSOLE", CREATED.plusMinutes(1), false);
        var stop = insertRun("worker-a", "STOPPING", "RUNNING", "RUN_CONSOLE", CREATED.plusHours(1), false);
        var benchmark = insertRun("worker-a", "QUEUED", "PENDING", "BENCHMARK", CREATED.minusDays(1), false);
        insertRun("worker-a", "WAITING_PUBLISH", "RUNNING", "RUN_CONSOLE", CREATED, false);
        insertRun("worker-a", "QUEUED", "PENDING", "RUN_CONSOLE", CREATED, true);
        insertRun("worker-a", "WAITING_GATE", "PENDING", "RUN_CONSOLE", CREATED, false);
        var foreign = insertRun("worker-b", "STOPPING", "PENDING", "RUN_CONSOLE", CREATED, false);

        var first = queue.findDueOwned("worker-a", null, 2);
        assertThat(first).extracting(RunWorkerQueueRepository.DueRun::runId).containsExactly(stop, earlier);
        var second = queue.findDueOwned("worker-a", first.getLast(), 2);
        assertThat(second).extracting(RunWorkerQueueRepository.DueRun::runId).containsExactly(tied, publish);
        var third = queue.findDueOwned("worker-a", second.getLast(), 2);
        assertThat(third).extracting(RunWorkerQueueRepository.DueRun::runId).containsExactly(benchmark);
        assertThat(queue.findDueOwned("worker-a", third.getLast(), 2)).isEmpty();
        assertThat(queue.findDueOwned("worker-b", null, 2))
                .extracting(RunWorkerQueueRepository.DueRun::runId).containsExactly(foreign);
        assertThat(queue.findOwner(publish)).contains("worker-a");
        assertThat(queue.findOwner(UUID.randomUUID())).isEmpty();
        assertThat(queue.countReadyByWorker(List.of("worker-a", "worker-b"))).isEqualTo(Map.of("worker-a", 4L));
        assertThat(queue.countReadyByWorker(List.of())).isEmpty();
    }

    @Test
    void benchmarkCandidateEntersOnlyItsOwnersQueueAfterPreparation() {
        var owner = ready("worker-a", 3);
        var neighbor = ready("worker-b", 3);
        var candidate = insertRun(owner.workerId(), "CREATED", "PENDING", "BENCHMARK", CREATED, false);
        var normal = insertRun(owner.workerId(), "CREATED", "PENDING", "RUN_CONSOLE", CREATED, false);
        var foreign = insertRun(neighbor.workerId(), "CREATED", "PENDING", "BENCHMARK", CREATED, false);
        var workers = List.of(owner.workerId(), neighbor.workerId());

        assertThat(queue.findOwnedRun(owner, candidate)).isPresent();
        assertThat(queue.findDispatchable(owner, candidate)).isEmpty();
        assertThat(queue.findDispatchable(owner, normal)).isPresent();
        assertThat(queue.findDueOwned(owner.workerId(), null, 10))
                .extracting(RunWorkerQueueRepository.DueRun::runId).containsExactly(normal);
        assertThat(queue.findDueOwned(neighbor.workerId(), null, 10)).isEmpty();
        assertThat(queue.countReadyByWorker(workers)).isEqualTo(Map.of(owner.workerId(), 1L));

        jdbc.update("UPDATE runs SET status = 'QUEUED' WHERE id = ?", candidate);

        assertThat(queue.findDispatchable(owner, candidate).orElseThrow().stage())
                .isEqualTo(RunWorkerQueueRepository.DispatchableRun.Stage.QUEUED);
        assertThat(queue.findDispatchable(neighbor, candidate)).isEmpty();
        assertThat(queue.findDispatchable(neighbor, foreign)).isEmpty();
        assertThat(queue.findDueOwned(owner.workerId(), null, 10))
                .extracting(RunWorkerQueueRepository.DueRun::runId).containsExactly(normal, candidate);
        assertThat(queue.countReadyByWorker(workers)).isEqualTo(Map.of(owner.workerId(), 2L));
    }

    @Test
    void launchInputRetainsOriginalBytesUntilItsRunIsDeleted() {
        var owner = ready("worker-a", 3);
        var run = insertRun(owner.workerId(), "CREATED", "PENDING", "RUN_CONSOLE", CREATED, false);
        assertThat(jdbc.queryForList("""
                SELECT column_name FROM information_schema.columns
                WHERE table_schema = 'public' AND table_name = 'run_input_files' ORDER BY ordinal_position
                """, String.class)).containsExactly("run_id", "source_id", "file_no", "gate_id", "file_name", "content");
        assertThat(jdbc.queryForObject("""
                SELECT data_type FROM information_schema.columns
                WHERE table_schema = 'public' AND table_name = 'run_input_files' AND column_name = 'content'
                """, String.class)).isEqualTo("bytea");

        byte[] binary = {0, 1, (byte) 0xff, 13, 10};
        String insert = """
                INSERT INTO run_input_files(run_id, source_id, file_no, file_name, content)
                VALUES (?, ?, ?, 'original.docx', ?)
                """;
        jdbc.update(insert, run, run, 0, binary);
        assertThat(jdbc.queryForObject("SELECT content FROM run_input_files WHERE run_id = ?", byte[].class, run))
                .containsExactly(binary);
        assertThatThrownBy(() -> jdbc.update(insert, run, run, 0, binary))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, run, run, -1, binary))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, run, UUID.randomUUID(), 1, binary))
                .isInstanceOf(DataIntegrityViolationException.class);

        var rejected = UUID.randomUUID();
        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
            insertRun(owner.workerId(), "CREATED", "PENDING", "RUN_CONSOLE", CREATED, false, rejected);
            jdbc.update(insert, rejected, rejected, 0, binary);
            jdbc.update(insert, rejected, rejected, -1, binary);
        })).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM runs WHERE id = ?", Long.class, rejected))
                .isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM run_input_files WHERE run_id = ?", Long.class, rejected))
                .isZero();

        jdbc.update("UPDATE runs SET cleared_at = ? WHERE id = ?", CREATED, run);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM run_input_files WHERE run_id = ?", Long.class, run))
                .isEqualTo(1);
        jdbc.update("DELETE FROM runs WHERE id = ?", run);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM run_input_files WHERE run_id = ?", Long.class, run))
                .isZero();
    }

    @Test
    void workerClaimIsBoundToOneOwnerIncarnationVersionNodeAndAttempt() {
        var first = ready("worker-a", 3);
        var second = ready("worker-b", 3);
        var run = insertRun(first.workerId(), "QUEUED", "PENDING", "RUN_CONSOLE", CREATED, false);
        var attempt = UUID.randomUUID();
        jdbc.update("UPDATE runs SET resource_version = 12 WHERE id = ?", run);
        jdbc.update("""
                INSERT INTO node_executions(id, run_id, node_id, node_kind, attempt_no, status, started_at)
                VALUES (?, ?, 'start', 'shell', 2, 'RUNNING', ?)
                """, attempt, run, CREATED);

        var selected = queue.findDispatchable(first, run).orElseThrow();
        assertThat(selected.stage()).isEqualTo(RunWorkerQueueRepository.DispatchableRun.Stage.QUEUED);
        assertThat(selected.fence()).isEqualTo(new ru.hgd.sdlc.application.execution.RunWork(
                run, first.workerId(), first.incarnationId(), 12, "start", attempt));
        assertThat(queue.findDispatchable(second, run)).isEmpty();

        var replacement = new Identity(first.workerId(), UUID.randomUUID());
        jdbc.update("UPDATE run_workers SET incarnation_id = ? WHERE worker_id = ?",
                replacement.incarnationId(), replacement.workerId());
        assertThat(queue.findDispatchable(first, run)).isEmpty();
        assertThat(queue.findDispatchable(replacement, run).orElseThrow().fence().incarnationId())
                .isEqualTo(replacement.incarnationId());
    }

    @Test
    void transitionRequiresTheOriginalStatusVersionNodeAndAttempt() {
        var owner = ready("worker-a", 3);
        var run = insertRun(owner.workerId(), "QUEUED", "PENDING", "RUN_CONSOLE", CREATED, false);
        var queued = queue.findDispatchable(owner, run).orElseThrow().fence();
        assertThat(transaction.<Boolean>execute(status -> queue.lockForTransition(queued, RunStatus.QUEUED))).isTrue();

        jdbc.update("UPDATE runs SET status = 'STOPPING', resource_version = resource_version + 1 WHERE id = ?", run);
        var stopping = queue.findDispatchable(owner, run).orElseThrow().fence();
        assertThat(transaction.<Boolean>execute(status -> queue.lockForTransition(queued, RunStatus.QUEUED))).isFalse();
        assertThat(transaction.<Boolean>execute(status -> queue.lockForTransition(queued, RunStatus.STOPPING))).isFalse();
        assertThat(transaction.<Boolean>execute(status -> queue.lockForTransition(stopping, RunStatus.STOPPING))).isTrue();

        var wrongNode = new RunWork(run, owner.workerId(), owner.incarnationId(), stopping.resourceVersion(),
                "another-node", null);
        assertThat(transaction.<Boolean>execute(status -> queue.lockForTransition(wrongNode, RunStatus.STOPPING))).isFalse();
        var attempt = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO node_executions(id, run_id, node_id, node_kind, attempt_no, status, started_at)
                VALUES (?, ?, 'start', 'shell', 1, 'RUNNING', ?)
                """, attempt, run, CREATED);
        assertThat(transaction.<Boolean>execute(status -> queue.lockForTransition(stopping, RunStatus.STOPPING))).isFalse();
        var withAttempt = queue.findDispatchable(owner, run).orElseThrow().fence();
        assertThat(withAttempt.attemptId()).isEqualTo(attempt);
        assertThat(transaction.<Boolean>execute(status -> queue.lockForTransition(withAttempt, RunStatus.STOPPING))).isTrue();
    }

    @Test
    void oldWorkerCannotFinishStopAfterAConcurrentIncarnationChange() throws Exception {
        var original = ready("worker-a", 3);
        var run = insertRun(original.workerId(), "STOPPING", "PENDING", "RUN_CONSOLE", CREATED, false);
        var stale = queue.findDispatchable(original, run).orElseThrow().fence();
        var replacement = new Identity(original.workerId(), UUID.randomUUID());
        var waitingPid = new CompletableFuture<Integer>();
        try (var worker = Executors.newSingleThreadExecutor()) {
            var pending = transaction.execute(status -> {
                jdbc.update("UPDATE run_workers SET incarnation_id = ? WHERE worker_id = ?",
                        replacement.incarnationId(), replacement.workerId());

                var finish = worker.submit(() -> transaction.execute(inner -> {
                    waitingPid.complete(jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class));
                    return queue.lockForTransition(stale, RunStatus.STOPPING);
                }));
                await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
                    assertThat(waitingPid).isCompleted();
                    assertThat(jdbc.queryForObject("SELECT wait_event_type FROM pg_stat_activity WHERE pid = ?",
                            String.class, waitingPid.join())).isEqualTo("Lock");
                });
                return finish;
            });
            assertThat(pending.get(10, TimeUnit.SECONDS)).isFalse();
        }

        assertThat(jdbc.queryForObject("SELECT status FROM runs WHERE id = ?", String.class, run))
                .isEqualTo("STOPPING");
        var current = queue.findDispatchable(replacement, run).orElseThrow().fence();
        assertThat(transaction.<Boolean>execute(status -> queue.lockForTransition(current, RunStatus.STOPPING))).isTrue();
    }

    @Test
    void schemaRequiresARegisteredOwnerWithoutAnImplicitDefault() {
        assertThatThrownBy(() -> insertRun(null, "CREATED", "PENDING", "RUN_CONSOLE", CREATED, false))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insertRun("missing", "CREATED", "PENDING", "RUN_CONSOLE", CREATED, false))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.queryForObject("SELECT indexdef FROM pg_indexes WHERE indexname = 'idx_runs_worker_dispatch'",
                String.class)).contains("(worker_id, status, created_at)");
    }

    @Test
    void placementChoosesTheShortestEligibleQueueAndUsesStableNameForATie() {
        var later = ready("worker-z", 3);
        var earlier = ready("worker-a", 3);
        var drained = ready("worker-d", 3);
        assertThat(registry.beginDrain(drained)).isTrue();
        ready("worker-zero", 0);
        ready("worker-stale", 8);
        jdbc.update("UPDATE run_workers SET last_heartbeat_at = now() - interval '3 minutes' WHERE worker_id = 'worker-stale'");

        insertRun("worker-a", "WAITING_PUBLISH", "RUNNING", "RUN_CONSOLE", CREATED, false);
        insertRun("worker-a", "STOPPING", "PENDING", "RUN_CONSOLE", CREATED, false);
        var tied = transaction.execute(status -> placement.select("qwen", 7, FRESHNESS));
        assertThat(tied).contains(earlier);

        insertRun("worker-a", "WAITING_PUBLISH", "PENDING", "RUN_CONSOLE", CREATED, false);
        var shortest = transaction.execute(status -> placement.select("qwen", 7, FRESHNESS));
        assertThat(shortest).contains(later);
        var incompatible = transaction.execute(status -> placement.select("qwen", 8, FRESHNESS));
        assertThat(incompatible).isEmpty();
    }

    @Test
    void routedWakeReadsTheCommittedOwnerWithNoTransactionAndSkipsRollback() {
        var owner = ready("worker-a", 3);
        var calls = new AtomicInteger();
        var router = new RunWorkerWakeRouter(queue, new WorkerRouteDirectory(registry), (route, runId) -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            assertThat(route.identity()).isEqualTo(owner);
            assertThat(queue.findOwner(runId)).contains(owner.workerId());
            calls.incrementAndGet();
            return WorkerWakeSender.Outcome.DELIVERED;
        });
        var interceptor = new TransactionInterceptor();
        interceptor.setTransactionManager(transaction.getTransactionManager());
        interceptor.setTransactionAttributeSource(new AnnotationTransactionAttributeSource());
        var proxy = new ProxyFactory(router);
        proxy.addAdvice(interceptor);
        var service = new RunWorkerApplicationService((RunWorkerAdapter) proxy.getProxy());

        transaction.executeWithoutResult(status -> {
            var id = insertRun(owner.workerId(), "CREATED", "PENDING", "RUN_CONSOLE", CREATED, false);
            service.wakeAfterCommit(id);
            assertThat(calls.get()).isZero();
        });
        assertThat(calls.get()).isEqualTo(1);

        transaction.executeWithoutResult(status -> {
            var id = insertRun(owner.workerId(), "CREATED", "PENDING", "RUN_CONSOLE", CREATED, false);
            service.wakeAfterCommit(id);
            status.setRollbackOnly();
        });
        assertThat(calls.get()).isEqualTo(1);
    }

    @Test
    void competingCreatorsCanChooseTheSameOwnerWithoutBlockingOtherWorkers() throws Exception {
        var earlier = ready("worker-a", 3);
        var later = ready("worker-b", 3);
        var reserved = new CompletableFuture<Identity>();
        var release = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var first = workers.submit(() -> transaction.executeWithoutResult(status -> {
                try {
                    var selected = placement.select("qwen", 7, FRESHNESS).orElseThrow();
                    insertRun(selected.workerId(), "CREATED", "PENDING", "RUN_CONSOLE", CREATED, false);
                    reserved.complete(selected);
                    assertTrue(release.await(15, TimeUnit.SECONDS));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(interrupted);
                } catch (RuntimeException | AssertionError failure) {
                    reserved.completeExceptionally(failure);
                    throw failure;
                }
            }));
            try {
                assertThat(reserved.get(10, TimeUnit.SECONDS)).isEqualTo(earlier);
                var second = workers.submit(() -> transaction.execute(status -> {
                    var selected = placement.select("qwen", 7, FRESHNESS).orElseThrow();
                    insertRun(selected.workerId(), "CREATED", "PENDING", "RUN_CONSOLE", CREATED, false);
                    return selected;
                }));
                assertThat(second.get(10, TimeUnit.SECONDS)).isEqualTo(earlier);
                assertThat(workers.submit(() -> registry.heartbeat(later, 3)).get(10, TimeUnit.SECONDS)).isTrue();
                release.countDown();
                first.get(10, TimeUnit.SECONDS);
                assertThat(queue.countReadyByWorker(List.of(earlier.workerId(), later.workerId())))
                        .containsExactlyEntriesOf(Map.of(earlier.workerId(), 2L));
                var next = transaction.execute(status -> placement.select("qwen", 7, FRESHNESS));
                assertThat(next).contains(later);
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void placementChoosesAnotherWorkerWhenItsPreferredCandidateStartsDraining() throws Exception {
        var earlier = ready("worker-a", 3);
        var later = ready("worker-b", 3);
        var placementPid = new CompletableFuture<Integer>();
        var selected = new CompletableFuture<Identity>();
        var release = new CountDownLatch(1);
        try (var workers = Executors.newSingleThreadExecutor()) {
            try {
                var placing = transaction.execute(status -> {
                    assertThat(registry.beginDrain(earlier)).isTrue();
                    var pending = workers.submit(() -> transaction.executeWithoutResult(placementStatus -> {
                        placementPid.complete(jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class));
                        selected.complete(placement.select("qwen", 7, FRESHNESS).orElseThrow());
                        try {
                            assertTrue(release.await(15, TimeUnit.SECONDS));
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            throw new AssertionError(interrupted);
                        }
                    }));
                    await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(jdbc.queryForObject(
                            "SELECT wait_event_type FROM pg_stat_activity WHERE pid = ?", String.class,
                            placementPid.get(10, TimeUnit.SECONDS))).isEqualTo("Lock"));
                    return pending;
                });
                assertThat(selected.get(10, TimeUnit.SECONDS)).isEqualTo(later);
                assertThat(jdbc.queryForObject(
                        "SELECT worker_id FROM run_workers WHERE worker_id = ? FOR UPDATE NOWAIT", String.class,
                        earlier.workerId())).isEqualTo(earlier.workerId());
                release.countDown();
                placing.get(10, TimeUnit.SECONDS);
            } finally {
                release.countDown();
            }
        }
    }

    private Identity ready(String workerId, int capacity) {
        var identity = new Identity(workerId, UUID.randomUUID());
        assertThat(registry.insertStarting(new Registration(identity, URI.create("http://" + workerId + ":8080"),
                "/workspace/" + workerId, "qwen", capacity))).isTrue();
        jdbc.update("UPDATE run_workers SET settings_applied_revision = 7 WHERE worker_id = ?", workerId);
        assertThat(registry.markReady(identity, 7)).isTrue();
        return identity;
    }

    private UUID insertRun(String owner, String status, String publishStatus, String launchSource,
            OffsetDateTime created, boolean cleared) {
        return insertRun(owner, status, publishStatus, launchSource, created, cleared, UUID.randomUUID());
    }

    private UUID insertRun(String owner, String status, String publishStatus, String launchSource,
            OffsetDateTime created, boolean cleared, UUID id) {
        jdbc.update("""
                INSERT INTO runs(id, worker_id, project_id, target_branch, flow_canonical_name, flow_snapshot_json,
                    status, current_node_id, feature_request, created_by, created_at, work_branch, gate_mode,
                    launch_source, publish_status, cleared_at)
                VALUES (?, ?, ?, 'main', 'fixture@1', '{}', ?, 'start', 'fixture', 'test', ?, 'work',
                    'REQUIRE_ALL_GATES', ?, ?, ?)
                """, id, owner, PROJECT, status, created, launchSource, publishStatus, cleared ? created : null);
        return id;
    }
}
