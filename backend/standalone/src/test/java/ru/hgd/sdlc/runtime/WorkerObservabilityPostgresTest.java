package ru.hgd.sdlc.runtime;

import ru.hgd.sdlc.bootstrap.TestSchedulerJobSelectionConfiguration;
import com.fasterxml.jackson.databind.ObjectMapper;
import liquibase.integration.spring.SpringLiquibase;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.adapters.persistence.execution.WorkerRegistryRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.serverstate.WorkerMetricSampleRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.execution.WorkerMetricOwnerFence;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerWorkspaceCleanupExecutor;
import ru.hgd.sdlc.application.idempotency.OperationGateway;
import ru.hgd.sdlc.application.idempotency.port.out.IdempotencyRepository;
import ru.hgd.sdlc.application.scheduling.SchedulerDiagnosticsQuery;
import ru.hgd.sdlc.application.scheduling.SchedulerExecution;
import ru.hgd.sdlc.application.scheduling.SchedulerLeaseLostException;
import ru.hgd.sdlc.application.scheduling.SchedulerInvocationExecutor;
import ru.hgd.sdlc.application.scheduling.SchedulerInvocationJournal;
import ru.hgd.sdlc.application.scheduling.SchedulerJobName;
import ru.hgd.sdlc.application.scheduling.SchedulerTaskData;
import ru.hgd.sdlc.application.scheduling.SchedulerTarget;
import ru.hgd.sdlc.application.scheduling.SchedulerExecutionState;
import ru.hgd.sdlc.bootstrap.ApiApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.bootstrap.WorkerObservabilityTestWorker;
import ru.hgd.sdlc.bootstrap.WorkerSchemaTestDatabase;
import ru.hgd.sdlc.domain.serverstate.ServerMetricHistory.Sample;
import ru.hgd.sdlc.application.serverstate.port.in.ServerMetricStore;
import ru.hgd.sdlc.application.serverstate.port.in.ServerMetricStore.MetricSample;
import ru.hgd.sdlc.application.serverstate.port.out.WorkerMetricBindings;
import ru.hgd.sdlc.domain.serverstate.ServerMetricHistory.Worker;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

@Testcontainers(disabledWithoutDocker = true)
class WorkerObservabilityPostgresTest {
    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private static final Duration TIMEOUT = Duration.ofSeconds(30);

    private static JdbcTemplate jdbc;
    private static WorkerRegistryRepositoryImpl registry;
    private static TransactionTemplate transaction;
    private final Identity first = new Identity("worker-a", UUID.randomUUID());

    @BeforeAll
    static void migrate() throws Exception {
        var dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(dataSource);
        registry = new WorkerRegistryRepositoryImpl(new NamedParameterJdbcTemplate(dataSource),
                org.mockito.Mockito.mock(ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries.class));
        transaction = new TransactionTemplate(new JdbcTransactionManager(dataSource));
        WorkerSchemaTestDatabase.migrate(dataSource);
    }

    @BeforeEach
    void clearSamples() {
        jdbc.execute("TRUNCATE worker_metric_samples, run_workers CASCADE");
    }

    @Test
    void finalSchemaApiReadsRenamedMetricsWithLiquibaseDisabled() {
        UUID sample = UUID.randomUUID();
        OffsetDateTime captured = jdbc.queryForObject("SELECT date_trunc('second', clock_timestamp())", OffsetDateTime.class);
        UUID incarnation = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO worker_metric_samples(id,captured_at,mem_used_bytes,mem_total_bytes,worker_id,incarnation_id)
                VALUES (?, ?, 13, 30, 'worker-1', ?)
                """, sample, captured, incarnation);

        try (var api = startApi("--spring.liquibase.enabled=false", "--hgsdlc.worker.execution-profile-key=local")) {
            assertThat(api.getBeansOfType(SpringLiquibase.class)).isEmpty();
            assertThat(api.getBeansOfType(WorkerWorkspaceCleanupExecutor.class)).isEmpty();
            var metrics = api.getBean(ServerMetricStore.class);
            var history = metrics.findHistory("worker-1", captured.toInstant().minusSeconds(1),
                    captured.toInstant().plusSeconds(1), 10);
            assertThat(history.workerId()).isEqualTo("worker-1");
            assertThat(history.latest().incarnationId()).isEqualTo(incarnation);
            assertThat(history.latest().memUsedBytes()).isEqualTo(13);
            assertThat(history.latest().memTotalBytes()).isEqualTo(30);
            assertThat(history.samples()).containsExactly(history.latest());
            metrics.save(new MetricSample(UUID.randomUUID(), Instant.now(), null, 0, 0));
            assertThat(jdbc.queryForList("SELECT id FROM worker_metric_samples", UUID.class)).containsExactly(sample);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM run_workers", Integer.class)).isZero();
        }
    }

    @Test
    void samplerUsesDatabaseTimeAndRejectsAnExpiredRegistration() {
        register(first);
        var writer = workerRepository(first);
        var outdatedLocalTime = Instant.now().minus(Duration.ofDays(1));
        var sample = sample(outdatedLocalTime);
        transaction.executeWithoutResult(status -> writer.save(sample));
        assertThat(jdbc.queryForObject("SELECT captured_at FROM worker_metric_samples WHERE id = ?",
                OffsetDateTime.class, sample.id()).toInstant()).isAfter(Instant.now().minusSeconds(10));

        jdbc.update("UPDATE run_workers SET last_heartbeat_at = now() - interval '1 hour' WHERE worker_id = ?",
                first.workerId());
        transaction.executeWithoutResult(status -> writer.save(sample(Instant.now())));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM worker_metric_samples", Integer.class)).isEqualTo(1);
    }

    @Test
    void readerKeepsTheWholeRangeAndRawLatestForTheSelectedOfflineWorker() {
        var second = new Identity("worker-b", UUID.randomUUID());
        register(first);
        register(second);
        var firstIncarnation = first.incarnationId();
        var replacement = new Identity(first.workerId(), UUID.randomUUID());
        var now = jdbc.queryForObject("SELECT date_trunc('second', clock_timestamp())", OffsetDateTime.class);
        var from = now.minusDays(7);
        jdbc.update("""
                INSERT INTO worker_metric_samples (
                    id, captured_at, cpu_percent, mem_used_bytes, mem_total_bytes, worker_id, incarnation_id
                )
                SELECT gen_random_uuid(), CAST(? AS timestamptz) + i * interval '100 seconds', 10, 7, 30, ?, ?
                FROM generate_series(0, 6000) AS i
                """, from, first.workerId(), firstIncarnation);
        retainRegistrationAsOffline(replacement);
        insert(replacement, now.minusSeconds(1), 97);
        insert(replacement, now.plusSeconds(60), 99);
        insert(second, now.minusSeconds(1), 25);

        var reader = workerRepository(null);
        var history = reader.findHistory(first.workerId(), from.toInstant(), now.toInstant(), 5000);
        assertThat(history.workerId()).isEqualTo(first.workerId());
        assertThat(history.samples()).hasSizeLessThanOrEqualTo(5000);
        assertThat(history.samples().getFirst().capturedAt()).isBefore(from.plusMinutes(5).toInstant());
        assertThat(history.samples().getLast().capturedAt()).isEqualTo(now.minusSeconds(1).toInstant());
        assertThat(history.samples()).extracting(Sample::cpuPercent).contains(10.0, 97.0).doesNotContain(25.0, 99.0);
        assertThat(history.samples()).extracting(Sample::incarnationId).contains(firstIncarnation, replacement.incarnationId());
        assertThat(history.latest().incarnationId()).isEqualTo(replacement.incarnationId());
        assertThat(history.latest().cpuPercent()).isEqualTo(97);

        var day = reader.findHistory(first.workerId(), now.minusDays(1).toInstant(), now.toInstant(), 5000);
        assertThat(day.samples().getFirst().capturedAt()).isBefore(now.minusDays(1).plusMinutes(5).toInstant());
        assertThat(day.samples().getLast()).isEqualTo(day.latest());
        assertThat(reader.findHistory(second.workerId(), from.toInstant(), now.toInstant(), 5000).samples())
                .extracting(Sample::cpuPercent).containsExactly(25.0);
        assertThat(reader.findWorkers())
                .extracting(Worker::workerId, Worker::incarnationId, Worker::online, Worker::state,
                        Worker::shutdownState, Worker::workspaceRoot, Worker::settingsAppliedRevision)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(first.workerId(), replacement.incarnationId(), false,
                                "UNREACHABLE", null, "/" + first.workerId(), -1L),
                        org.assertj.core.groups.Tuple.tuple(second.workerId(), second.incarnationId(), true,
                                "READY", null, "/" + second.workerId(), -1L));
    }

    @Test
    void replacedWorkerCannotWriteAndControlPlaneSchedulerPrunesExpiredOfflineSamples() {
        var second = new Identity("worker-b", UUID.randomUUID());
        register(first);
        register(second);
        var now = jdbc.queryForObject("SELECT clock_timestamp()", OffsetDateTime.class);
        insert(first, now.minusDays(8), 11);
        insert(first, now.minusDays(2), 12);
        insert(second, now.minusDays(8), 21);
        var replacement = new Identity(first.workerId(), UUID.randomUUID());
        retainRegistrationAsOffline(replacement);
        transaction.executeWithoutResult(status -> workerRepository(first).save(sample(Instant.EPOCH)));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM worker_metric_samples", Integer.class)).isEqualTo(3);

        try (var api = startApi("--hgsdlc.scheduler.enabled=true", "--test.scheduler.jobs=worker-metric-prune")) {
            api.getBean(ru.hgd.sdlc.application.settings.SystemSettingStore.class)
                    .updateServerMetricRetentionDays(7, "test");
            var journal = api.getBean(SchedulerInvocationJournal.class);
            var executor = api.getBean(SchedulerInvocationExecutor.class);
            var task = SchedulerTaskData.create(SchedulerJobName.WORKER_METRIC_PRUNE, null, Instant.now());
            journal.createOrRead(task);
            var result = executor.execute(task.invocationId(), SchedulerTarget.global());
            assertThat(result.state()).isEqualTo(SchedulerExecutionState.SUCCEEDED);
            assertThat(result.result().summary().processed()).isEqualTo(2);
            assertThat(executor.execute(task.invocationId(), SchedulerTarget.global())).isEqualTo(result);
        }
        assertThat(jdbc.queryForList("SELECT cpu_percent FROM worker_metric_samples", Double.class))
                .containsExactly(12.0);
    }

    @Test
    void idempotencyPruneUsesSharedJournalAndPreservesFreshAndPendingReceipts() throws Exception {
        var now = jdbc.queryForObject("SELECT clock_timestamp()", OffsetDateTime.class);
        var cutoff = now.minusHours(24);
        jdbc.update("""
                INSERT INTO idempotency_keys(id,idempotency_key,scope,request_hash,created_at,completed_at)
                SELECT gen_random_uuid(), 'expired-' || i, 'retention-test', 'hash', ?, ?
                FROM generate_series(1, 3001) i
                """, now.minusDays(2), cutoff);
        jdbc.update("""
                INSERT INTO idempotency_keys(id,idempotency_key,scope,request_hash,created_at,completed_at,response_status)
                VALUES (?, 'fresh', 'retention-test', 'hash', ?, ?, 201),
                       (?, 'pending', 'retention-test', 'hash', ?, NULL, NULL)
                """, UUID.randomUUID(), now.minusDays(2), now.minusHours(23), UUID.randomUUID(), now.minusDays(4));
        try (var apiA = startApi("--hgsdlc.scheduler.enabled=true", "--test.scheduler.jobs=idempotency-prune",
                    "--hgsdlc.scheduler.polling-interval=1h");
             var apiB = startApi("--hgsdlc.scheduler.enabled=true", "--test.scheduler.jobs=idempotency-prune",
                    "--hgsdlc.scheduler.polling-interval=1h")) {
            var diagnostics = apiB.getBean(SchedulerDiagnosticsQuery.class);
            await().atMost(TIMEOUT).untilAsserted(() ->
                    assertThat(diagnostics.snapshot().entries()).anyMatch(entry ->
                            entry.jobName().equals("idempotency-prune") && entry.instanceId().equals("global")));
            var task = SchedulerTaskData.create(SchedulerJobName.IDEMPOTENCY_PRUNE, null, Instant.now());
            var journal = apiA.getBean(SchedulerInvocationJournal.class);
            var receipts = apiA.getBean(IdempotencyRepository.class);
            journal.createOrRead(task);
            var interrupted = journal.claim(task.invocationId(), SchedulerTarget.global(), Duration.ofMinutes(5));
            assertThat(interrupted.accepted()).isTrue();
            assertThat(journal.<Integer>inFence(interrupted.lease(), () ->
                    receipts.deleteCompletedBefore(cutoff.toInstant(), 1000))).isEqualTo(1000);
            // First batch committed. Expire the original generation without completing its invocation.
            jdbc.update("UPDATE scheduler_job_executions SET lease_expires_at=now() - interval '1 second' WHERE invocation_id=?",
                    task.invocationId());
            assertThatThrownBy(() -> journal.inFence(interrupted.lease(), () ->
                    receipts.deleteCompletedBefore(cutoff.toInstant(), 1000)))
                    .isInstanceOf(SchedulerLeaseLostException.class);
            var operations = apiA.getBean(OperationGateway.class);
            var request = new OperationGateway.Request<>("active-replay", "retention-test", "hash", String.class);
            var accepted = operations.command(request, () -> {}, () -> null,
                    ignored -> new OperationGateway.Response<>(201, "original"));
            String expiringKey = jdbc.queryForObject("""
                    SELECT idempotency_key FROM idempotency_keys
                    WHERE scope='retention-test' AND completed_at <= ?
                    ORDER BY completed_at,id LIMIT 1
                    """, String.class, cutoff);
            jdbc.update("""
                    UPDATE idempotency_keys SET response_json=CAST(? AS jsonb), response_status=201
                    WHERE scope='retention-test' AND idempotency_key=?
                    """, "\"at-cutoff\"", expiringKey);
            var expiringRequest = new OperationGateway.Request<>(expiringKey, "retention-test", "hash", String.class);
            var concurrentRequest = new OperationGateway.Request<>("concurrent-reservation", "retention-test", "hash", String.class);
            SchedulerExecution result;
            // Hold one of the oldest eligible rows to establish that cleanup, replay and a new
            // reservation/completion really overlap on separate connections.
            try (var blocker = jdbc.getDataSource().getConnection()) {
                blocker.setAutoCommit(false);
                try (var lock = blocker.prepareStatement("""
                        SELECT id FROM idempotency_keys WHERE scope='retention-test' AND idempotency_key=? FOR UPDATE
                        """)) {
                    lock.setString(1, expiringKey);
                    try (var locked = lock.executeQuery()) {
                        assertThat(locked.next()).isTrue();
                    }
                }
                var resultFuture = CompletableFuture.supplyAsync(() ->
                        apiB.getBean(SchedulerInvocationExecutor.class).execute(task.invocationId(), SchedulerTarget.global()));
                try {
                    await().atMost(TIMEOUT).untilAsserted(() -> assertThat(jdbc.queryForObject("""
                            SELECT count(*) FROM pg_stat_activity WHERE datname=current_database()
                            AND wait_event_type='Lock' AND query ILIKE '%DELETE%' AND query ILIKE '%idempotency_keys%'
                            """, Integer.class)).isPositive());
                    assertThat(operations.command(request, () -> {}, () -> null, ignored -> {
                        throw new AssertionError("Fresh replay must not execute while pruning");
                    })).isEqualTo(accepted);
                    assertThat(operations.command(expiringRequest, () -> {}, () -> null, ignored -> {
                        throw new AssertionError("Existing receipt at cutoff must replay before deletion");
                    }).body()).isEqualTo("at-cutoff");
                    assertThat(operations.command(concurrentRequest, () -> {}, () -> null,
                            ignored -> new OperationGateway.Response<>(201, "concurrent")).body()).isEqualTo("concurrent");
                } finally {
                    blocker.commit();
                }
                result = resultFuture.get(30, TimeUnit.SECONDS);
            }
            assertThat(result.state()).isEqualTo(SchedulerExecutionState.SUCCEEDED);
            assertThat(result.attemptGeneration()).isEqualTo(2);
            assertThat(result.result().summary().processed()).isEqualTo(2001);
            assertThat(apiA.getBean(SchedulerInvocationExecutor.class).execute(task.invocationId(), SchedulerTarget.global()))
                    .isEqualTo(result);
            assertThat(operations.command(expiringRequest, () -> {}, () -> null,
                    ignored -> new OperationGateway.Response<>(201, "after-prune")).body()).isEqualTo("after-prune");
            var next = SchedulerTaskData.create(SchedulerJobName.IDEMPOTENCY_PRUNE, null, Instant.now().plusSeconds(3600));
            apiB.getBean(SchedulerInvocationJournal.class).createOrRead(next);
            var repeated = apiB.getBean(SchedulerInvocationExecutor.class).execute(next.invocationId(), SchedulerTarget.global());
            assertThat(repeated.result().summary().processed()).isZero();
            jdbc.update("UPDATE idempotency_keys SET completed_at=? WHERE scope='retention-test' AND idempotency_key='active-replay'", cutoff);
            var expired = SchedulerTaskData.create(SchedulerJobName.IDEMPOTENCY_PRUNE, null, Instant.now().plusSeconds(7200));
            apiB.getBean(SchedulerInvocationJournal.class).createOrRead(expired);
            assertThat(apiB.getBean(SchedulerInvocationExecutor.class).execute(expired.invocationId(), SchedulerTarget.global())
                    .result().summary().processed()).isEqualTo(1);
            assertThat(operations.command(request, () -> {}, () -> null,
                    ignored -> new OperationGateway.Response<>(201, "new")).body()).isEqualTo("new");
            assertThat(jdbc.queryForList("SELECT idempotency_key FROM idempotency_keys WHERE scope='retention-test' ORDER BY idempotency_key", String.class))
                    .containsExactly("active-replay", "concurrent-reservation", expiringKey, "fresh", "pending");
        } finally {
            jdbc.update("DELETE FROM idempotency_keys WHERE scope='retention-test'");
        }
    }

    @Test
    void twoApiReplicasReadTheSameOfflineHistoryWithoutContactingTheWorker() throws Exception {
        var second = new Identity("worker-b", UUID.randomUUID());
        register(first);
        register(second);
        var now = jdbc.queryForObject("SELECT clock_timestamp()", OffsetDateTime.class);
        insert(first, now.minusMinutes(1), 22);
        insert(second, now.minusMinutes(1), 78);
        retainRegistrationAsOffline(first);
        String range = "?from=" + now.minusMinutes(15).toInstant() + "&to=" + now.toInstant();

        try (var apiA = startApi(); var apiB = startApi(); var client = HttpClient.newHttpClient()) {
            var mapper = apiA.getBean(ObjectMapper.class);
            var login = client.send(HttpRequest.newBuilder(apiUri(apiA, "/api/auth/login"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("""
                            {"username":"admin","password":"admin"}
                            """)).build(), HttpResponse.BodyHandlers.ofString());
            assertThat(login.statusCode()).isEqualTo(200);
            var token = mapper.readTree(login.body()).path("data").path("token").asText();

            var requestA = get(client, apiA, "/api/runtime/server-state/metrics" + range + "&worker_id=worker-a", token);
            var requestB = get(client, apiB, "/api/runtime/server-state/metrics" + range + "&worker_id=worker-a", token);
            assertThat(requestA.statusCode()).isEqualTo(200);
            assertThat(requestB.statusCode()).isEqualTo(200);
            var data = mapper.readTree(requestA.body()).path("data");
            assertThat(mapper.readTree(requestB.body()).path("data")).isEqualTo(data);
            assertThat(data.path("worker_id").asText()).isEqualTo(first.workerId());
            assertThat(data.path("samples")).hasSize(1);
            assertThat(data.path("latest").path("cpu_percent").asDouble()).isEqualTo(22);
            assertThat(data.path("latest").path("incarnation_id").asText()).isEqualTo(first.incarnationId().toString());
            assertThat(get(client, apiB, "/api/runtime/acp/processes?worker_id=worker-a", token).statusCode())
                    .isEqualTo(503);
            assertThat(get(client, apiB, "/api/runtime/workspace-cleanup?worker_id=worker-a", token).statusCode())
                    .isEqualTo(503);
            assertThat(get(client, apiB, "/api/app-logs/stream?worker_id=worker-a", token).statusCode())
                    .isEqualTo(503);

            var directory = get(client, apiB, "/api/runtime/server-state/workers", token);
            assertThat(directory.statusCode()).isEqualTo(200);
            var workers = mapper.readTree(directory.body()).path("data").path("workers");
            assertThat(workers).hasSize(2);
            assertThat(workers.path(0).path("online").asBoolean()).isFalse();
            assertThat(workers.path(1).path("online").asBoolean()).isTrue();
            assertThat(workers.path(1).path("configured_capacity").asInt()).isEqualTo(1);
            assertThat(workers.path(1).path("queued_runs").asInt()).isZero();
            assertThat(workers.path(1).path("running_runs").asInt()).isZero();
            assertThat(get(client, apiA, "/api/runtime/server-state/metrics" + range, token).statusCode())
                    .isEqualTo(400);
            assertThat(get(client, apiA, "/api/runtime/server-state/workers", null).statusCode()).isEqualTo(401);
        }
    }

    @Test
    @Timeout(75)
    void platformOperatorDrainsOnlyTheAddressedReadyIncarnation() throws Exception {
        var owner = new Identity("lab/d4/worker-0", UUID.randomUUID());
        var neighbor = new Identity("lab/d4/worker-1", UUID.randomUUID());
        register(owner);
        register(neighbor);
        assertThat(registry.recordSettingsApplied(owner, 0, 1)).isTrue();
        assertThat(registry.recordSettingsApplied(neighbor, 0, 1)).isTrue();
        assertThat(registry.findAssignableWorkers("test", 0, TIMEOUT))
                .containsExactlyInAnyOrder(owner, neighbor);

        try (var api = startApi(); var client = HttpClient.newHttpClient()) {
            var mapper = api.getBean(ObjectMapper.class);
            String admin = login(client, api, mapper, "admin", "admin");
            String member = createMember(client, api, mapper, admin);
            assertThat(drain(client, api, mapper, owner, null)).isEqualTo(401);
            assertThat(drain(client, api, mapper, owner, member)).isEqualTo(403);
            assertThat(drain(client, api, mapper, new Identity(owner.workerId(), UUID.randomUUID()), admin))
                    .isEqualTo(409);
            assertThat(registry.findByWorkerId(owner.workerId()).orElseThrow().state()).isEqualTo(State.READY);
            assertThat(drain(client, api, mapper, owner, admin)).isEqualTo(204);
            assertThat(drain(client, api, mapper, owner, admin)).isEqualTo(204);
        }

        var drained = registry.findByWorkerId(owner.workerId()).orElseThrow();
        assertThat(drained.registration().identity()).isEqualTo(owner);
        assertThat(drained.state()).isEqualTo(State.DRAINING);
        assertThat(drained.scheduleLeader()).isFalse();
        assertThat(registry.heartbeat(owner, 1)).isTrue();
        assertThat(registry.findByWorkerId(owner.workerId()).orElseThrow().state()).isEqualTo(State.DRAINING);
        assertThat(registry.findAssignableWorkers("test", 0, TIMEOUT))
                .containsExactly(neighbor);
    }

    @Test
    @Timeout(75)
    void operatorShutdownAcceptsOnlyTheCurrentWorkerAndStopsNewPlacement() throws Exception {
        var target = new Identity("shutdown-target", UUID.randomUUID());
        var neighbor = new Identity("shutdown-neighbor", UUID.randomUUID());
        register(target);
        register(neighbor);
        assertThat(registry.recordSettingsApplied(target, 0, 1)).isTrue();
        assertThat(registry.recordSettingsApplied(neighbor, 0, 1)).isTrue();

        try (var api = startApi(); var client = HttpClient.newHttpClient()) {
            var mapper = api.getBean(ObjectMapper.class);
            String admin = login(client, api, mapper, "admin", "admin");
            String member = createMember(client, api, mapper, admin);
            assertThat(workerAction(client, api, mapper, target, member, "shutdown")).isEqualTo(403);
            assertThat(workerAction(client, api, mapper,
                    new Identity(target.workerId(), UUID.randomUUID()), admin, "shutdown")).isEqualTo(409);
            assertThat(workerAction(client, api, mapper, target, admin, "shutdown")).isEqualTo(202);
            assertThat(workerAction(client, api, mapper, target, admin, "shutdown")).isEqualTo(202);

            var directory = get(client, api, "/api/runtime/server-state/workers", admin);
            var workers = mapper.readTree(directory.body()).path("data").path("workers");
            var stopped = workers.path(1);
            assertThat(stopped.path("worker_id").asText()).isEqualTo(target.workerId());
            assertThat(stopped.path("state").asText()).isEqualTo("DRAINING");
            assertThat(stopped.path("shutdown_state").asText()).isEqualTo("STOPPING");
            assertThat(workers.path(0).path("state").asText()).isEqualTo("READY");
            assertThat(registry.findAssignableWorkers("test", 0, TIMEOUT))
                    .containsExactly(neighbor);
        }
    }

    private static int drain(HttpClient client, ConfigurableApplicationContext api, ObjectMapper mapper,
            Identity target, String token) throws Exception {
        return workerAction(client, api, mapper, target, token, "drain");
    }

    private static int workerAction(HttpClient client, ConfigurableApplicationContext api, ObjectMapper mapper,
            Identity target, String token, String action) throws Exception {
        var request = HttpRequest.newBuilder(apiUri(api, "/api/runtime/server-state/workers/" + action))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(Map.of(
                        "worker_id", target.workerId(), "incarnation_id", target.incarnationId()))));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return client.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    @Test
    @Timeout(75)
    void apiObservabilityRouteRemainsAbsentWithAnUnsupportedWireVersion() throws Exception {
        try (var api = startApi(); var client = HttpClient.newHttpClient()) {
            var mapper = api.getBean(ObjectMapper.class);
            String bearer = login(client, api, mapper, "admin", "admin");
            var request = HttpRequest.newBuilder(apiUri(api, "/internal/worker/observability/disk"))
                    .timeout(TIMEOUT).header("Authorization", "Bearer " + bearer)
                    .header("X-HGSDLC-Worker-Protocol-Version", "2")
                    .header("Content-Type", "multipart/form-data")
                    .method("GET", HttpRequest.BodyPublishers.ofString("missing multipart boundary"))
                    .build();

            var response = client.send(request, HttpResponse.BodyHandlers.ofString());

            assertThat(response.statusCode()).isEqualTo(404);
            assertThat(response.headers().firstValue("X-HGSDLC-Worker-Protocol-Version")).isEmpty();
            assertThat(mapper.readTree(response.body()).path("error").path("code").asText())
                    .isEqualTo("not_found");
        }
    }

    @Test
    @EnabledOnOs(OS.MAC)
    @Timeout(75)
    void routesDistinctLiveProbesAndLogFilesAcrossTwoWorkers(@TempDir Path temp) throws Exception {
        try (var apiA = startApi(); var apiB = startApi(); var client = HttpClient.newHttpClient();
                var workerA = startWorker(temp, "live-a", 2); var workerB = startWorker(temp, "live-b", 3)) {
            var mapper = apiA.getBean(ObjectMapper.class);
            String bearer = login(client, apiA, mapper, "admin", "admin");
            var acpA = get(client, apiA, "/api/runtime/acp/processes?worker_id=live-a", bearer);
            var acpB = get(client, apiB, "/api/runtime/acp/processes?worker_id=live-b", bearer);
            assertThat(acpA.statusCode()).isEqualTo(200);
            assertThat(acpB.statusCode()).isEqualTo(200);
            var stateA = mapper.readTree(acpA.body()).path("data");
            var stateB = mapper.readTree(acpB.body()).path("data");
            assertThat(stateA.path("live_processes").asInt()).isEqualTo(2);
            assertThat(stateB.path("live_processes").asInt()).isEqualTo(3);
            assertThat(stateA.path("worker_id").asText()).isEqualTo("live-a");
            assertThat(stateB.path("incarnation_id").asText()).isEqualTo(workerB.identity().incarnationId().toString());
            assertThat(stateB.path("captured_at").asText()).isNotBlank();
            assertThat(stateB.path("configured_threads").asInt())
                    .isGreaterThan(stateB.path("live_processes").asInt());

            var diskA = get(client, apiB, "/api/runtime/workspace-cleanup?worker_id=live-a", bearer);
            var diskB = get(client, apiA, "/api/runtime/workspace-cleanup?worker_id=live-b", bearer);
            assertThat(diskA.statusCode()).isEqualTo(200);
            assertThat(diskB.statusCode()).isEqualTo(200);
            assertThat(mapper.readTree(diskA.body()).path("data").path("disk").path("free_bytes").asInt()).isEqualTo(200);
            assertThat(mapper.readTree(diskB.body()).path("data").path("disk").path("free_bytes").asInt()).isEqualTo(300);

            var stale = HttpRequest.newBuilder(apiUri(workerA.context(), "/internal/worker/observability/acp"))
                    .header("Authorization", "Bearer " + bearer)
                    .header("X-HGSDLC-Worker-Id", workerA.identity().workerId())
                    .header("X-HGSDLC-Worker-Incarnation", UUID.randomUUID().toString())
                    .GET().build();
            assertThat(client.send(stale, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(503);
            assertThat(get(client, workerA.context(), "/internal/worker/observability/acp", null).statusCode()).isEqualTo(401);
            assertThat(get(client, apiA, "/api/app-logs/stream?worker_id=live-a", null).statusCode()).isEqualTo(401);
            String member = createMember(client, apiA, mapper, bearer);
            assertThat(get(client, apiA, "/api/runtime/acp/processes?worker_id=live-a", member).statusCode())
                    .isEqualTo(403);
            var direct = HttpRequest.newBuilder(apiUri(workerA.context(), "/internal/worker/observability/logs"))
                    .header("Authorization", "Bearer " + member)
                    .header("X-HGSDLC-Worker-Id", workerA.identity().workerId())
                    .header("X-HGSDLC-Worker-Incarnation", workerA.identity().incarnationId().toString())
                    .GET().build();
            assertThat(client.send(direct, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(403);
            assertThat(get(client, apiA, "/api/app-logs/stream?worker_id=live-a", member).statusCode()).isEqualTo(403);
            assertThat(get(client, apiA, "/api/runtime/workspace-cleanup?worker_id=live-a", member).statusCode())
                    .isEqualTo(200);
            var schedules = get(client, apiB, "/api/settings/jobs?worker_id=live-a", member);
            assertThat(schedules.statusCode()).isEqualTo(200);
            var jobs = mapper.readTree(schedules.body()).path("data");
            assertThat(jobs.path("local").findValuesAsText("name")).doesNotContain("worker-heartbeat");
            assertThat(jobs.path("worker").path("incarnationId").asText())
                    .isEqualTo(workerA.identity().incarnationId().toString());
            assertThat(jobs.path("worker").path("value").findValuesAsText("name"))
                    .contains("worker-heartbeat", "worker-run-queue", "server-metric-sample")
                    .doesNotContain("run-schedule-dispatch", "benchmark-report", "worker-external-gate-queue");
            var memberDirectory = get(client, apiB, "/api/runtime/server-state/workers", member);
            assertThat(mapper.readTree(memberDirectory.body()).path("data").path("workers").path(0).has("queued_runs"))
                    .isFalse();

            try (var logsA = openLogs(client, apiA, "live-a", bearer); var logsB = openLogs(client, apiB, "live-b", bearer)) {
                var snapshotA = mapper.readTree(frame(logsA, "snapshot"));
                var snapshotB = mapper.readTree(frame(logsB, "snapshot"));
                assertThat(snapshotA.path("content").asText()).contains("live-a-only").doesNotContain("live-b-only");
                assertThat(snapshotB.path("content").asText()).contains("live-b-only").doesNotContain("live-a-only");
                var originalCursor = snapshotA.path("cursor").asText();
                assertThat(originalCursor).startsWith(workerA.identity().incarnationId() + ":");

                // The new file is larger than the previous offset, so a size check cannot detect replacement.
                var replacement = workerA.logFile().resolveSibling("replacement.log");
                Files.writeString(replacement, "live-a-rotation-marker-" + "x".repeat(8192) + "\n");
                Files.move(replacement, workerA.logFile(), StandardCopyOption.REPLACE_EXISTING);
                var reset = mapper.readTree(frame(logsA, "reset"));
                assertThat(reset.path("content").asText()).contains("live-a-rotation-marker");
                assertThat(reset.path("cursor").asText()).isNotEqualTo(originalCursor);
                assertThat(reset.path("cursor").asText().split(":")[1]).isNotEqualTo(originalCursor.split(":")[1]);

                retainRegistrationAsOffline(new Identity(workerA.identity().workerId(), UUID.randomUUID()));
                var offline = mapper.readTree(frame(logsA, "offline"));
                assertThat(offline.path("incarnation_id").asText()).isEqualTo(workerA.identity().incarnationId().toString());
                assertThat(get(client, apiB, "/api/runtime/acp/processes?worker_id=live-a", bearer).statusCode())
                        .isEqualTo(503);
            }
        }
    }

    private static WorkerObservabilityTestWorker startWorker(Path temp, String name, int count) throws Exception {
        return WorkerObservabilityTestWorker.start(temp, name, count, POSTGRES.getJdbcUrl(),
                POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    private static String login(HttpClient client, ConfigurableApplicationContext context,
            ObjectMapper mapper, String username, String password) throws Exception {
        var request = HttpRequest.newBuilder(apiUri(context, "/api/auth/login"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(
                        Map.of("username", username, "password", password))))
                .build();
        var login = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(login.statusCode()).isEqualTo(200);
        return mapper.readTree(login.body()).path("data").path("token").asText();
    }

    private static String createMember(HttpClient client, ConfigurableApplicationContext context,
            ObjectMapper mapper, String admin) throws Exception {
        String username = "monitoring_member_" + UUID.randomUUID().toString().substring(0, 8);
        String password = "isolated-test-password";
        String path = "/api/admin/users";
        var create = HttpRequest.newBuilder(apiUri(context, path))
                .header("Authorization", "Bearer " + admin).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(Map.of(
                        "username", username, "password", password, "display_name", username,
                        "roles", List.of("FLOW_CONFIGURATOR"))))).build();
        var user = client.send(create, HttpResponse.BodyHandlers.ofString());
        assertThat(user.statusCode()).isEqualTo(201);
        String id = mapper.readTree(user.body()).path("data").path("id").asText();
        var patch = HttpRequest.newBuilder(apiUri(context, path + "/" + id))
                .header("Authorization", "Bearer " + admin).header("Content-Type", "application/json")
                .method("PATCH", HttpRequest.BodyPublishers.ofString("""
                        {"team_role":"TEAM_MEMBER","team_id":"00000000-0000-0000-0000-000000000001"}
                        """)).build();
        assertThat(client.send(patch, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(200);
        return login(client, context, mapper, username, password);
    }

    private static BufferedReader openLogs(HttpClient client, ConfigurableApplicationContext context,
            String workerId, String token) throws Exception {
        var request = HttpRequest.newBuilder(apiUri(context, "/api/app-logs/stream?worker_id=" + workerId))
                .header("Authorization", "Bearer " + token)
                .header("Accept", "text/event-stream")
                .GET().build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
        assertThat(response.statusCode()).isEqualTo(200);
        return new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8));
    }

    private static String frame(BufferedReader reader, String name) throws IOException {
        String line;
        boolean matching = false;
        while ((line = reader.readLine()) != null) {
            if (line.startsWith("event:")) {
                matching = line.substring(6).strip().equals(name);
            }
            if (matching && line.startsWith("data:")) {
                return line.substring(5).strip();
            }
        }
        throw new AssertionError("Stream closed before " + name);
    }

    private static ConfigurableApplicationContext startApi(String... overrides) {
        var arguments = new java.util.ArrayList<>(List.of("--server.address=127.0.0.1", "--server.port=0",
                        "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                        "--spring.datasource.username=" + POSTGRES.getUsername(),
                        "--spring.datasource.password=" + POSTGRES.getPassword(),
                        "--spring.jmx.enabled=false", "--hgsdlc.application.role=api",
                        "--hgsdlc.worker.execution-profile-key=test"));
        arguments.addAll(List.of(overrides));
        return StandaloneTestEnvironment.application(ApiApplication.class)
                .sources(TestSchedulerJobSelectionConfiguration.class)
                .run(arguments.toArray(String[]::new));
    }

    private static URI apiUri(ConfigurableApplicationContext context, String path) {
        return URI.create("http://127.0.0.1:" + ((WebServerApplicationContext) context).getWebServer().getPort() + path);
    }

    private static HttpResponse<String> get(HttpClient client, ConfigurableApplicationContext context,
            String path, String token) throws Exception {
        var request = HttpRequest.newBuilder(apiUri(context, path)).GET();
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static WorkerMetricSampleRepositoryImpl workerRepository(Identity worker) {
        return new WorkerMetricSampleRepositoryImpl(jdbc, new WorkerMetricBindings() {
            @Override public Optional<Owner> localOwner() {
                return Optional.ofNullable(worker).map(identity -> new Owner(identity.workerId(), identity.incarnationId()));
            }
            @Override public Duration heartbeatTimeout() { return TIMEOUT; }
            @Override public Optional<Instant> lockSampleOwner(Owner owner) {
                return new WorkerMetricOwnerFence(jdbc).lockReadyOrDraining(owner, TIMEOUT);
            }
            @Override public String legacyHistoryOwner() { return WorkerRegistryRepository.LEGACY_HISTORY_OWNER; }
            @Override public Worker withRecovery(Worker value) { return value; }
        });
    }

    private static void retainRegistrationAsOffline(Identity replacement) {
        jdbc.update("UPDATE run_workers SET incarnation_id = ?, state = 'UNREACHABLE' WHERE worker_id = ?",
                replacement.incarnationId(), replacement.workerId());
    }

    private static void insert(Identity worker, OffsetDateTime capturedAt, double cpu) {
        jdbc.update("""
                INSERT INTO worker_metric_samples (
                    id, captured_at, cpu_percent, mem_used_bytes, mem_total_bytes, worker_id, incarnation_id
                ) VALUES (?, ?, ?, 7, 30, ?, ?)
                """, UUID.randomUUID(), capturedAt, cpu, worker.workerId(), worker.incarnationId());
    }

    private static void register(Identity worker) {
        jdbc.update("""
                INSERT INTO run_workers (worker_id, incarnation_id, endpoint_uri, state, last_heartbeat_at,
                    capacity, workspace_root, execution_profile_key)
                VALUES (?, ?, 'http://127.0.0.1:1', 'READY', clock_timestamp(), 1, ?, 'test')
                """, worker.workerId(), worker.incarnationId(), "/" + worker.workerId());
    }

    private static MetricSample sample(Instant capturedAt) {
        return new MetricSample(UUID.randomUUID(), capturedAt, 12.5, 15, 30);
    }
}
