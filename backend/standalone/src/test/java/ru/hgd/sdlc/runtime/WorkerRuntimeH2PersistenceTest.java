package ru.hgd.sdlc.runtime;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.execution.port.out.RunChangeRecorder;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;
import ru.hgd.sdlc.adapters.persistence.execution.OwnedRunScheduleStateImpl;
import ru.hgd.sdlc.adapters.persistence.execution.RunWorkerQueueRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.execution.WorkerRegistryRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.externalgate.OwnedExternalGateCallbackRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.idempotency.IdempotencyJpaRepository;
import ru.hgd.sdlc.adapters.persistence.idempotency.IdempotencyRepositoryImpl;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.OperatorShutdown;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Registration;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.bootstrap.WorkerSchemaTestDatabase;
import ru.hgd.sdlc.domain.idempotency.IdempotencyRecord;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

class WorkerRuntimeH2PersistenceTest {
    private static final Duration FRESHNESS = Duration.ofMinutes(2);
    private static final DriverManagerDataSource SOURCE = new DriverManagerDataSource(
            "jdbc:h2:mem:worker-runtime-" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "");
    private static final JdbcTemplate JDBC = new JdbcTemplate(SOURCE);
    private static final NamedParameterJdbcTemplate NAMED = new NamedParameterJdbcTemplate(JDBC);
    private static final TransactionTemplate TRANSACTION = new TransactionTemplate(new DataSourceTransactionManager(SOURCE));

    @BeforeAll
    static void migrate() throws Exception {
        WorkerSchemaTestDatabase.migrate(SOURCE);
    }

    @AfterAll
    static void shutdown() {
        JDBC.execute("SHUTDOWN");
    }

    @Test
    void workerBecomesAssignableAfterAcknowledgingSettings() {
        var registry = currentRegistry();
        var worker = new Identity("worker_solo", UUID.randomUUID());
        var registration = new Registration(worker, URI.create("http://localhost:18080"), "/workspace", "default", 1);
        assertThat(registry.insertStarting(registration)).isTrue();
        assertThat(registry.insertStarting(registration)).isFalse();
        assertThat(registry.findAssignableWorkers("default", 0, FRESHNESS)).doesNotContain(worker);
        assertThat(registry.recordSettingsApplyFailure(worker, 0)).isTrue();
        assertThat(registry.recordSettingsApplied(worker, 0, 1)).isTrue();
        assertThat(registry.findAssignableWorkers("default", 0, FRESHNESS)).doesNotContain(worker);
        assertThat(registry.markReady(worker, 0)).isTrue();
        assertThat(registry.heartbeat(worker, 1)).isTrue();

        TRANSACTION.executeWithoutResult(status -> {
            assertThat(registry.findAssignableWorkers("default", 0, FRESHNESS)).contains(worker);
            assertThat(registry.lockAssignableWorker(worker, "default", 1, FRESHNESS)).isFalse();
            assertThat(registry.lockAssignableWorker(worker, "default", 0, FRESHNESS)).isTrue();
            assertThat(registry.lockReadyIncarnations(Set.of(worker))).isTrue();
        });
        assertThat(registry.findByWorkerId(worker.workerId())).get().extracting(entry -> entry.registration())
                .isEqualTo(registration);
    }

    @Test
    void operatorShutdownResumesAcrossReplacementAndFencesTheStoppedGeneration() {
        var registry = currentRegistry();
        var original = new Identity("shutdown-recovery", UUID.randomUUID());
        var replacement = new Identity(original.workerId(), UUID.randomUUID());
        var restarted = new Identity(original.workerId(), UUID.randomUUID());
        var endpoint = URI.create("http://localhost:18080");
        UUID workspaceBinding = UUID.randomUUID();

        assertThat(registry.insertStarting(new Registration(original, endpoint, "/workspace/shutdown", "default",
                1, workspaceBinding))).isTrue();
        assertThat(registry.recordSettingsApplied(original, 0, 1)).isTrue();
        assertThat(registry.markReady(original, 0)).isTrue();
        assertThat(registry.requestOperatorShutdown(original, "operator", FRESHNESS)).isTrue();
        assertThat(registry.beginDrain(original)).isFalse();
        assertThat(registry.requestOperatorShutdown(original, "duplicate", FRESHNESS)).isTrue();
        assertThat(registry.replaceStarting(new Registration(replacement, endpoint, "/workspace/shutdown", "default",
                1, workspaceBinding), original.incarnationId())).isTrue();
        assertThat(registry.requestOperatorShutdown(original, "stale", FRESHNESS)).isFalse();
        assertThat(registry.findOperatorShutdown(replacement)).get()
                .extracting(OperatorShutdown::requestedBy).isEqualTo("operator");
        assertThat(registry.recordSettingsApplied(replacement, 0, 1)).isTrue();
        assertThat(registry.markReady(replacement, 0)).isFalse();
        assertThat(registry.beginOperatorShutdown(replacement)).isTrue();
        assertThat(registry.completeOperatorShutdown(replacement)).isTrue();
        assertThat(registry.findOperatorShutdown(replacement)).get()
                .extracting(OperatorShutdown::completed).isEqualTo(true);
        assertThat(registry.heartbeat(replacement, 1)).isFalse();
        assertThat(registry.requestOperatorShutdown(replacement, "duplicate", FRESHNESS)).isTrue();

        assertThat(registry.replaceStarting(new Registration(restarted, endpoint, "/workspace/shutdown", "default",
                1, workspaceBinding), replacement.incarnationId())).isTrue();
        assertThat(registry.findOperatorShutdown(restarted)).isEmpty();
        assertThat(registry.recordSettingsApplied(restarted, 0, 1)).isTrue();
        assertThat(registry.markReady(restarted, 0)).isTrue();
        assertThat(registry.beginDrain(restarted)).isTrue();
        assertThat(registry.requestOperatorShutdown(restarted, "too late", FRESHNESS)).isFalse();
    }

    @Test
    void calendarComparesUtcFiresInANonUtcDatabaseSession() {
        var calendar = new OwnedRunScheduleStateImpl(NAMED);
        var now = Instant.parse("2026-03-20T10:00:00Z");
        TRANSACTION.executeWithoutResult(status -> {
            JDBC.execute("SET TIME ZONE '+03:00'");
            var due = insertSchedule(now.minusSeconds(1));
            var future = insertSchedule(now.plusSeconds(1));
            assertThat(calendar.now()).isBetween(Instant.now().minusSeconds(10), Instant.now().plusSeconds(10));
            assertThat(calendar.dueIds(now, null, 10)).containsExactly(due);
            calendar.setPendingFire(future, now);
            assertThat(calendar.pendingFire(future)).isEqualTo(now);
            assertThat(calendar.dueIds(now, null, 10)).containsExactlyInAnyOrder(due, future);
        });
    }

    @Test
    void onlyTheGatePollQueueSelectsDuePollsForTheCurrentOwner() {
        var registry = currentRegistry();
        var queue = new RunWorkerQueueRepositoryImpl(NAMED, registry, org.mockito.Mockito.mock(WorkerSettingQueries.class));
        var gateOwner = new Identity("worker-gate", UUID.randomUUID());
        var run = insertPollingGate(gateOwner);
        assertThat(queue.findDueOwned(gateOwner.workerId(), null, 10)).isEmpty();
        assertThat(queue.findDispatchable(gateOwner, run)).isEmpty();
        assertThat(queue.findOwnedDueExternalGatePolls(gateOwner, null, 10))
                .extracting(RunWork::runId).containsExactly(run);
        assertThat(queue.findOwnedDueExternalGatePolls(
                new Identity(gateOwner.workerId(), UUID.randomUUID()), null, 10)).isEmpty();

        JDBC.update("""
                UPDATE run_workers SET last_heartbeat_at = DATEADD('MINUTE', -3, clock_timestamp())
                WHERE worker_id = ?
                """, gateOwner.workerId());
        assertThat(registry.findByWorkerId(gateOwner.workerId())).get()
                .extracting(entry -> entry.state()).isEqualTo(State.UNREACHABLE);
        assertThat(queue.findOwnedDueExternalGatePolls(gateOwner, null, 10)).isEmpty();
        assertThat(registry.heartbeat(gateOwner, 1)).isTrue();
        assertThat(queue.findOwnedDueExternalGatePolls(gateOwner, null, 10))
                .extracting(RunWork::runId).containsExactly(run);
    }

    @Test
    void externalGateDeadlinesUseDatabaseTime() {
        var callbacks = new OwnedExternalGateCallbackRepositoryImpl(JDBC, org.mockito.Mockito.mock(RunChangeRecorder.class));
        assertThat(callbacks.databaseNow()).isBetween(Instant.now().minusSeconds(10), Instant.now().plusSeconds(10));
    }

    @Test
    void databaseClockAdvancesDuringAnOpenTransaction() {
        var calendar = new OwnedRunScheduleStateImpl(NAMED);
        TRANSACTION.executeWithoutResult(status -> {
            Instant before = calendar.now();
            await().pollInSameThread().pollInterval(Duration.ofMillis(10)).atMost(Duration.ofSeconds(1))
                    .untilAsserted(() -> assertThat(calendar.now()).isAfter(before));
        });
    }

    @Test
    void scheduleTriggerCanReserveTheSameScopedReceiptOnlyOnce() {
        var factory = new LocalContainerEntityManagerFactoryBean();
        factory.setDataSource(SOURCE);
        factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
        factory.setPackagesToScan(IdempotencyRecord.class.getPackageName());
        factory.afterPropertiesSet();
        try (var emf = factory.getObject()) {
            var receipts = new JpaRepositoryFactory(SharedEntityManagerCreator.createSharedEntityManager(emf))
                    .getRepository(IdempotencyJpaRepository.class);
            var repository = new IdempotencyRepositoryImpl(receipts, JDBC);
            var transaction = new TransactionTemplate(new JpaTransactionManager(emf));
            transaction.executeWithoutResult(status -> {
                assertThat(repository.reserveInCurrentTransaction(receipt())).isTrue();
                assertThat(repository.reserveInCurrentTransaction(receipt())).isFalse();
            });
        }
    }

    @Test
    void receiptRetentionDeletesOnlyCompletedRowsAtOrBeforeCutoffInBoundedBatches() {
        String scope = "receipt-retention-" + UUID.randomUUID();
        Instant cutoff = Instant.parse("2026-01-01T10:00:00Z");
        var factory = new LocalContainerEntityManagerFactoryBean();
        factory.setDataSource(SOURCE);
        factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
        factory.setPackagesToScan(IdempotencyRecord.class.getPackageName());
        factory.afterPropertiesSet();
        try (var emf = factory.getObject()) {
            var receipts = new JpaRepositoryFactory(SharedEntityManagerCreator.createSharedEntityManager(emf))
                    .getRepository(IdempotencyJpaRepository.class);
            var repository = new IdempotencyRepositoryImpl(receipts, JDBC);
            var transaction = new TransactionTemplate(new JpaTransactionManager(emf));
            UUID actor = UUID.randomUUID();
            transaction.executeWithoutResult(status -> {
                for (String key : Set.of("expired", "boundary", "fresh", "pending")) {
                    var receipt = IdempotencyRecord.builder().id(UUID.randomUUID()).idempotencyKey(key)
                            .scope(scope).requestHash("hash").createdAt(cutoff.minusSeconds(100))
                            .actorUserId("expired".equals(key) ? null : actor).build();
                    assertThat(repository.reserveInCurrentTransaction(receipt)).isTrue();
                    if ("pending".equals(key)) {
                        continue;
                    }
                    receipt.setCompletedAt(switch (key) {
                        case "expired" -> cutoff.minusSeconds(1);
                        case "boundary" -> cutoff;
                        default -> cutoff.plusSeconds(1);
                    });
                    receipt.setResponseJson("\"result\"");
                    if ("expired".equals(key)) {
                        repository.saveAndFlush(receipt);
                    } else {
                        repository.completeOperation(receipt, 200);
                    }
                }
            });
            assertThat(transaction.<Integer>execute(status -> repository.deleteCompletedBefore(cutoff, 1))).isEqualTo(1);
            assertThat(repository.findByIdempotencyKeyAndScope("expired", scope)).isEmpty();
            assertThat(repository.findByIdempotencyKeyAndScope("boundary", scope)).isPresent();
            assertThat(transaction.<Integer>execute(status -> repository.deleteCompletedBefore(cutoff, 1))).isEqualTo(1);
            assertThat(transaction.<Integer>execute(status -> repository.deleteCompletedBefore(cutoff, 1))).isEqualTo(0);
            assertThat(repository.findByIdempotencyKeyAndScope("boundary", scope)).isEmpty();
            assertThat(repository.findByIdempotencyKeyAndScope("fresh", scope)).isPresent()
                    .get().extracting(IdempotencyRecord::getActorUserId).isEqualTo(actor);
            assertThat(repository.findByIdempotencyKeyAndScope("pending", scope)).isPresent()
                    .get().extracting(IdempotencyRecord::getCompletedAt).isNull();
        }
    }

    private static WorkerRegistryRepositoryImpl currentRegistry() {
        return new WorkerRegistryRepositoryImpl(NAMED,
                org.mockito.Mockito.mock(WorkerSettingQueries.class));
    }

    private static UUID insertSchedule(Instant nextFire) {
        UUID id = UUID.randomUUID();
        JDBC.update("""
                INSERT INTO run_schedules (id, project_id, flow_canonical_name, target_branch, feature_request,
                    ai_session_mode, publish_mode, gate_mode, cron_expr, timezone, overlap_strategy, status,
                    next_fire_at, created_by, created_at, updated_at, resource_version)
                VALUES (?, ?, 'fixture@1', 'main', 'fixture', 'ISOLATED_ATTEMPT_SESSIONS', 'LOCAL',
                    'REQUIRE_ALL_GATES', '0 0 0 * * *', 'UTC', 'SKIP', 'ACTIVE', ?, 'test',
                    CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0)
                """, id, UUID.randomUUID(), nextFire.atOffset(ZoneOffset.UTC));
        return id;
    }

    private static UUID insertPollingGate(Identity worker) {
        UUID project = UUID.randomUUID();
        UUID provider = UUID.randomUUID();
        JDBC.update("""
                INSERT INTO scm_providers (id, name, scm_provider, created_at, updated_at)
                VALUES (?, 'fixture', 'GITHUB', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, provider);
        JDBC.update("""
                INSERT INTO projects (id, name, status, team_id, scm_provider_id, created_at, updated_at)
                VALUES (?, 'fixture', 'ACTIVE', '00000000-0000-0000-0000-000000000001', ?,
                    CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, project, provider);
        JDBC.update("""
                INSERT INTO run_workers (worker_id, incarnation_id, endpoint_uri, state, last_heartbeat_at,
                    capacity, workspace_root, execution_profile_key)
                VALUES (?, ?, 'http://localhost:18080', 'READY', CURRENT_TIMESTAMP, 1, '/workspace', 'default')
                """, worker.workerId(), worker.incarnationId());
        UUID run = UUID.randomUUID();
        JDBC.update("""
                INSERT INTO runs (id, worker_id, project_id, target_branch, flow_canonical_name, flow_snapshot_json,
                    status, current_node_id, feature_request, created_by, created_at, work_branch, gate_mode,
                    launch_source, publish_status)
                VALUES (?, ?, ?, 'main', 'fixture@1', '{}', 'WAITING_EXTERNAL_GATE', 'gate', 'fixture', 'test',
                    CURRENT_TIMESTAMP, 'work', 'REQUIRE_ALL_GATES', 'SCHEDULE', 'PENDING')
                """, run, worker.workerId(), project);
        UUID attempt = UUID.randomUUID();
        JDBC.update("""
                INSERT INTO node_executions (id, run_id, node_id, node_kind, attempt_no, status, started_at)
                VALUES (?, ?, 'gate', 'external_gate', 1, 'WAITING_GATE', CURRENT_TIMESTAMP)
                """, attempt, run);
        JDBC.update("""
                INSERT INTO external_adapter_config (id, project_id, provider_type, display_name, active_display_name,
                    config_yaml, config_sha256, secret_ref, status, created_at, updated_at)
                VALUES ('jenkins@fixture', ?, 'jenkins', 'fixture', 'fixture', '{}',
                    'fixture', 'fixture', 'ACTIVE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, project);
        UUID binding = UUID.randomUUID();
        JDBC.update("""
                INSERT INTO run_external_gate_binding (id, run_id, node_id, adapter_id, config_yaml,
                    config_sha256, binding_source, bound_at)
                VALUES (?, ?, 'gate', 'jenkins@fixture', '{}', 'fixture', 'USER_SELECTED', CURRENT_TIMESTAMP)
                """, binding, run);
        JDBC.update("""
                INSERT INTO external_gate_execution (id, run_id, node_execution_id, node_id, binding_id,
                    adapter_id, provider_type, completion_mode, status, deadline_at, next_poll_at,
                    started_at, updated_at)
                VALUES (?, ?, ?, 'gate', ?, 'jenkins@fixture', 'jenkins', 'POLLING', 'WAITING',
                    DATEADD('MINUTE', 1, CURRENT_TIMESTAMP), DATEADD('SECOND', -1, CURRENT_TIMESTAMP),
                    CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), run, attempt, binding);
        return run;
    }

    private static IdempotencyRecord receipt() {
        return IdempotencyRecord.builder().id(UUID.randomUUID()).idempotencyKey("trigger")
                .scope("run_schedule_trigger:test").requestHash("fixture").createdAt(Instant.now()).build();
    }
}
