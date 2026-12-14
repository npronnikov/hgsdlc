package ru.hgd.sdlc.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.adapters.persistence.execution.WorkerRegistryRepositoryImpl;
import ru.hgd.sdlc.adapters.plugin.shared.LaunchTicketStore;
import ru.hgd.sdlc.adapters.plugin.shared.MacOsProcessGroups;
import ru.hgd.sdlc.adapters.plugin.shared.ManagedProcessController;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerWorkspaceLease;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Entry;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.RecoveryConfirmation;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.RecoveryProblem;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.RecoveryProblemCode;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Registration;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.WorkerRouteDirectory;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessExecutionRequest;

import javax.sql.DataSource;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

@Testcontainers(disabledWithoutDocker = true)
class WorkerRegistryPostgresTest {
    private static final String SCHEMA = "db/changelog/138-worker-execution-v2-schema.sql";

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private static DriverManagerDataSource dataSource;
    private static JdbcTemplate jdbc;
    private static WorkerRegistryRepository registry;

    @BeforeAll
    static void migrateRegistry() throws Exception {
        dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(dataSource);
        var proxy = new ProxyFactory(new WorkerRegistryRepositoryImpl(new NamedParameterJdbcTemplate(dataSource)));
        var transactions = new TransactionInterceptor();
        transactions.setTransactionManager(new DataSourceTransactionManager(dataSource));
        transactions.setTransactionAttributeSource(new AnnotationTransactionAttributeSource());
        proxy.addAdvice(transactions);
        registry = (WorkerRegistryRepository) proxy.getProxy();
        try (var connection = dataSource.getConnection(); var resources = new ClassLoaderResourceAccessor()) {
            var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            new Liquibase("db/changelog/009-idempotency.sql", resources, database).update(new Contexts());
            new Liquibase(SCHEMA, resources, database).update(new Contexts(),
                    new LabelExpression("!run-owner and !run-input-files and !run-pending-gate and !run-push-intent"));
            new Liquibase("db/changelog/144-worker-operator-shutdown.sql", resources, database).update(new Contexts());
            new Liquibase("db/changelog/146-worker-operator-recovery.sql", resources, database).update(new Contexts());
        }
    }

    @AfterEach
    void clearRegistry() {
        jdbc.execute("TRUNCATE run_workers");
    }

    @Test
    void registrySchemaContainsOnlyPlannedRegistrationData() {
        assertThat(jdbc.queryForList("""
                SELECT column_name FROM information_schema.columns
                WHERE table_schema = 'public' AND table_name = 'run_workers'
                """, String.class)).containsExactlyInAnyOrder("worker_id", "incarnation_id", "endpoint_uri",
                "state", "last_heartbeat_at", "capacity", "workspace_root", "execution_profile_key",
                "settings_applied_revision", "schedule_leader", "catalog_owner", "settings_apply_json", "workspace_binding_id",
                "operator_shutdown_requested_at", "operator_shutdown_requested_by", "operator_shutdown_completed_at",
                "platform_shutdown_started_at", "recovery_problem_json", "recovery_confirmations_json");
        assertThat(jdbc.queryForList("SELECT tablename FROM pg_tables WHERE schemaname = 'public'", String.class))
                .containsExactlyInAnyOrder("run_workers", "idempotency_keys", "databasechangelog", "databasechangeloglock");
        assertThatThrownBy(() -> insert("wrong-state", "ONLINE", 1)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insert("negative-capacity", "STARTING", -1))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void replacementRetainsTheOriginalWorkspaceBinding() {
        var original = new Identity("worker-0", UUID.randomUUID());
        var next = new Identity(original.workerId(), UUID.randomUUID());
        var endpoint = URI.create("http://worker-0:8080");
        var binding = UUID.randomUUID();
        assertThat(registry.insertStarting(new Registration(original, endpoint, "/workspace", "qwen", 1, binding))).isTrue();
        assertThat(registry.replaceStarting(new Registration(next, endpoint, "/workspace", "qwen", 1, UUID.randomUUID()),
                original.incarnationId())).isFalse();
        assertThat(registry.replaceStarting(new Registration(next, endpoint, "/workspace", "qwen", 1),
                original.incarnationId())).isFalse();
        assertThat(registry.replaceStarting(new Registration(next, endpoint, "/workspace", "qwen", 1, binding),
                original.incarnationId())).isTrue();
        assertThat(registry.findByWorkerId(original.workerId()).orElseThrow().registration().workspaceBindingId())
                .isEqualTo(binding);
    }

    @Test
    void concurrentRecoveryConfirmationsSurviveReplacement() throws Exception {
        var current = new Identity("recovering-worker", UUID.randomUUID());
        var replacement = new Identity(current.workerId(), UUID.randomUUID());
        var binding = UUID.randomUUID();
        var volume = UUID.randomUUID();
        var endpoint = URI.create("http://worker.test");
        var first = UUID.randomUUID();
        var second = UUID.randomUUID();
        var unresolved = Set.of(first, second);
        var freshness = Duration.ofMinutes(2);
        assertThat(registry.insertStarting(new Registration(current, endpoint, "/workspace", "qwen", 1, binding))).isTrue();
        assertThat(registry.updateRecoveryProblem(current, new RecoveryProblem(
                RecoveryProblemCode.WAITING_FOR_PREVIOUS_WRITERS, volume, unresolved, unresolved))).isTrue();

        RecoveryConfirmation accepted;
        try (var pool = Executors.newFixedThreadPool(2)) {
            var start = new CountDownLatch(1);
            var decisions = List.of(first, second).stream().map(predecessor -> pool.submit(() -> {
                start.await();
                return registry.confirmRecovery(current, predecessor, "Verified stop", "operator", "Operator", freshness)
                        .orElseThrow();
            })).toList();
            start.countDown();
            accepted = decisions.getFirst().get(5, TimeUnit.SECONDS);
            assertThat(decisions.getLast().get(5, TimeUnit.SECONDS).predecessorIncarnationId()).isEqualTo(second);
        }

        assertThat(registry.replaceStarting(new Registration(replacement, endpoint, "/workspace", "qwen", 1, binding),
                current.incarnationId())).isTrue();
        var persisted = registry.findRecovery(replacement, freshness).orElseThrow();
        assertThat(persisted.problem()).isNull();
        assertThat(persisted.confirmations()).extracting(RecoveryConfirmation::predecessorIncarnationId)
                .containsExactlyInAnyOrder(first, second);
        assertThat(registry.confirmRecovery(current, first, "Verified stop", "operator", "Operator", freshness))
                .contains(accepted);
        assertThat(registry.confirmRecovery(current, first, "Different comment", "operator", "Operator", freshness))
                .isEmpty();
    }

    @Test
    void routeSnapshotsDoNotWaitForRegistryWritersAndCanRefreshWithoutAnEvent() throws Exception {
        var original = readyWorker("worker-0", 3, "qwen", 7);
        var directory = new WorkerRouteDirectory(registry);
        directory.refreshIfDue(Duration.ofSeconds(60));
        var oldRoute = directory.lookup(original.workerId()).orElseThrow();
        assertThat(oldRoute.identity()).isEqualTo(original);
        assertThat(oldRoute.state()).isEqualTo(State.READY);

        var updated = new Registration(
                new Identity(original.workerId(), UUID.randomUUID()),
                URI.create("http://worker-0.changed.svc:8080"), "/tmp/workspace", "qwen", 3);
        try (var connection = dataSource.getConnection();
             var executor = Executors.newSingleThreadExecutor()) {
            connection.setAutoCommit(false);
            var uncommitted = new WorkerRegistryRepositoryImpl(
                    new NamedParameterJdbcTemplate(new SingleConnectionDataSource(connection, true)));
            try {
                assertThat(uncommitted.replaceStarting(updated, original.incarnationId())).isTrue();
                var whileLocked = executor.submit(() -> {
                    directory.refreshAfterMismatch(original);
                    return directory.lookup(original.workerId()).orElseThrow();
                });
                assertThat(whileLocked.get(5, TimeUnit.SECONDS)).isEqualTo(oldRoute);
                connection.commit();
            } finally {
                connection.rollback();
            }
        }

        assertThat(directory.lookup(original.workerId())).contains(oldRoute);
        directory.refreshAfterMismatch(original);
        var replacement = directory.lookup(original.workerId()).orElseThrow();
        assertThat(replacement.identity()).isEqualTo(updated.identity());
        assertThat(replacement.endpoint()).isEqualTo(updated.endpoint());
        assertThat(replacement.state()).isEqualTo(State.STARTING);
        applySettings(updated.identity(), 7);
        assertThat(registry.markReady(updated.identity(), 7)).isTrue();
        assertThat(registry.beginDrain(updated.identity())).isTrue();

        directory.refreshAfterMismatch(original);
        assertThat(directory.lookup(original.workerId())).contains(replacement);
        var added = readyWorker("worker-1", 1, "qwen", 7);
        assertThat(directory.lookup(added.workerId()).orElseThrow().identity()).isEqualTo(added);
        assertThat(directory.lookup(original.workerId()).orElseThrow().state()).isEqualTo(State.DRAINING);
    }

    @Test
    void concurrentReadyTransitionsClaimOnePermanentCatalogOwner() throws Exception {
        var first = registration("catalog-first", 1);
        var second = registration("catalog-second", 1);
        for (var candidate : List.of(first, second)) {
            assertThat(registry.insertStarting(candidate)).isTrue();
            applySettings(candidate.identity(), 7);
        }

        try (var executor = Executors.newFixedThreadPool(2)) {
            var start = new CountDownLatch(1);
            var results = List.of(first, second).stream().map(candidate -> executor.submit(() -> {
                start.await();
                boolean ready = registry.markReady(candidate.identity(), 7);
                registry.claimCatalogOwner(candidate.identity());
                return ready;
            })).toList();
            start.countDown();
            for (var result : results) {
                assertThat(result.get(5, TimeUnit.SECONDS)).isTrue();
            }
        }

        var owners = List.of(entry(first.identity()), entry(second.identity())).stream().filter(Entry::catalogOwner).toList();
        assertThat(owners).hasSize(1);
        var owner = owners.getFirst().registration().identity();
        var heartbeat = entry(owner).lastHeartbeatAt();
        jdbc.update("UPDATE run_workers SET last_heartbeat_at = ? WHERE worker_id = ?",
                OffsetDateTime.now().minusMinutes(2), owner.workerId());
        var stale = entry(owner).lastHeartbeatAt();
        assertThat(stale).isBefore(heartbeat);
        assertThat(registry.markStale(owner, stale, Duration.ofMinutes(1))).isTrue();
        assertThat(entry(owner).catalogOwner()).isTrue();
        var third = readyWorker("catalog-third", 1, "qwen", 7);
        registry.claimCatalogOwner(third);
        assertThat(entry(third).catalogOwner()).isFalse();
        assertThat(registry.findReadyCatalogOwner(Duration.ofMinutes(1))).isEmpty();
    }

    @Test
    void scheduledLeadershipAndCatalogOwnershipAreIndependentlyUnique() {
        insert("first", "READY", 1);
        insert("second", "STARTING", 2);
        jdbc.update("UPDATE run_workers SET schedule_leader = true, catalog_owner = true WHERE worker_id = 'first'");
        assertThatThrownBy(() -> jdbc.update("UPDATE run_workers SET schedule_leader = true WHERE worker_id = 'second'"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE run_workers SET catalog_owner = true WHERE worker_id = 'second'"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void replacementUsesDatabaseClockAndResetsReadinessAndScheduleLeadership() {
        var first = registration("dc/hgsdlc/worker-0", 3);
        var replacement = registration(first.identity().workerId(), 5);
        Instant before = databaseTime();
        assertThat(registry.insertStarting(first)).isTrue();
        Entry started = entry(first.identity());
        assertThat(started.registration()).isEqualTo(first);
        assertThat(started.state()).isEqualTo(State.STARTING);
        assertThat(started.lastHeartbeatAt()).isBetween(before, databaseTime());
        assertThat(registry.insertStarting(replacement)).isFalse();
        assertThat(registry.markReady(first.identity(), 7)).isFalse();
        jdbc.update("""
                UPDATE run_workers SET settings_applied_revision = 7, settings_apply_json = '{}',
                    schedule_leader = true, catalog_owner = true WHERE worker_id = ?
                """, first.identity().workerId());
        assertThat(registry.markReady(first.identity(), 7)).isTrue();
        assertThat(registry.replaceStarting(first, first.identity().incarnationId())).isFalse();
        assertThat(entry(first.identity()).state()).isEqualTo(State.READY);

        assertThat(registry.replaceStarting(replacement, first.identity().incarnationId())).isTrue();
        Entry transferred = entry(replacement.identity());
        assertThat(transferred.registration()).isEqualTo(replacement);
        assertThat(transferred.state()).isEqualTo(State.STARTING);
        assertThat(transferred.scheduleLeader()).isFalse();
        assertThat(transferred.catalogOwner()).isTrue();
        assertThat(transferred.settingsAppliedRevision()).isEqualTo(-1);
        assertThat(transferred.settingsApplyJson()).isNull();
        assertThat(registry.heartbeat(first.identity(), 9)).isFalse();
        assertThat(registry.beginDrain(first.identity())).isFalse();
        assertThat(registry.markReady(first.identity(), 7)).isFalse();
        assertThat(registry.markStale(first.identity(), started.lastHeartbeatAt(), Duration.ofSeconds(1))).isFalse();
        assertThat(entry(replacement.identity())).isEqualTo(transferred);
    }

    @Test
    void drainingReleasesScheduleLeadership() {
        var current = readyWorker("worker-0", 3, "qwen", 7);
        jdbc.update("UPDATE run_workers SET schedule_leader = true WHERE worker_id = ?", current.workerId());

        assertThat(registry.beginDrain(current)).isTrue();

        assertThat(entry(current).state()).isEqualTo(State.DRAINING);
        assertThat(entry(current).scheduleLeader()).isFalse();
    }

    @Test
    void startupRequiresExclusiveWorkspaceAndReadyRequiresRecoveryAndAppliedSettings() {
        var exclusive = new AtomicBoolean();
        var recovered = new AtomicBoolean();
        var capacity = new AtomicInteger(3);
        var worker = session("worker-0", exclusive, recovered, capacity);

        assertThatThrownBy(worker::registerStarting).isInstanceOf(IllegalStateException.class);
        assertThat(registry.findByWorkerId("worker-0")).isEmpty();
        exclusive.set(true);
        worker.registerStarting();
        assertThat(entry(worker.identity()).state()).isEqualTo(State.STARTING);
        assertThat(worker.acceptsWork()).isFalse();
        applySettings(worker.identity(), 7);

        assertThat(worker.publishReady(7, ignored -> true)).isFalse();
        capacity.set(5);
        assertThat(worker.heartbeat()).isTrue();
        assertThat(entry(worker.identity()).state()).isEqualTo(State.STARTING);
        assertThat(entry(worker.identity()).registration().capacity()).isEqualTo(5);

        recovered.set(true);
        assertThat(worker.publishReady(8, ignored -> true)).isFalse();
        assertThat(worker.publishReady(7, ignored -> true)).isTrue();
        assertThat(worker.acceptsWork()).isTrue();
        assertThat(entry(worker.identity()).state()).isEqualTo(State.READY);
    }

    @Test
    @EnabledOnOs(OS.MAC)
    void replacementRemainsStartingUntilAllPreviousProcessGroupsHaveExited(@TempDir Path temp) throws Exception {
        Path volume = temp.toRealPath();
        UUID instanceId = UUID.randomUUID();
        Files.writeString(volume.resolve(".hgsdlc-volume-id"), instanceId.toString());
        var first = new Identity("worker-0", UUID.randomUUID());
        var next = new Identity(first.workerId(), UUID.randomUUID());
        var endpoint = URI.create("http://worker-0:8080");
        var timeout = Duration.ofSeconds(4);
        Process previous;
        try (var lease = WorkerWorkspaceLease.acquire(volume, instanceId, first.workerId())) {
            var tickets = new LaunchTicketStore(lease.launchDirectory(), instanceId, first.workerId(), new ObjectMapper());
            var processes = new WorkerRunProcesses(lease, instanceId, first,
                    new ManagedProcessController(tickets, new MacOsProcessGroups(tickets)));
            var firstSession = new WorkerRegistrationSession(first, endpoint, volume.toString(), "qwen",
                    registry, () -> 1, lease::isHeld, processes::previousWritersGone);
            firstSession.registerStarting();
            applySettings(first, 7);
            processes.recoverPreviousLaunches(timeout);
            assertThat(firstSession.publishReady(7, ignored -> true)).isTrue();
            previous = processes.spawn(new ProcessExecutionRequest(UUID.randomUUID(), List.of("/bin/sleep", "120"),
                    volume, 120, null, null, true));
        }

        // Releasing the original lease leaves its OS process and ticket behind.
        try (var lease = WorkerWorkspaceLease.acquire(volume, instanceId, next.workerId());
             var stdin = previous.getOutputStream()) {
            var tickets = new LaunchTicketStore(lease.launchDirectory(), instanceId, next.workerId(), new ObjectMapper());
            var processes = new WorkerRunProcesses(lease, instanceId, next,
                    new ManagedProcessController(tickets, new MacOsProcessGroups(tickets)));
            try {
                var replacement = new WorkerRegistrationSession(next, endpoint, volume.toString(), "qwen",
                        registry, () -> 1, lease::isHeld, processes::previousWritersGone);
                replacement.registerStarting();
                applySettings(next, 7);
                assertThat(registry.heartbeat(first, 1)).isFalse();
                assertThat(entry(next).state()).isEqualTo(State.STARTING);
                assertThat(replacement.publishReady(7, ignored -> true)).isFalse();
                assertThat(replacement.acceptsWork()).isFalse();
                assertThat(previous.isAlive()).isTrue();

                processes.recoverPreviousLaunches(timeout);
                assertThat(previous.waitFor(5, TimeUnit.SECONDS)).isTrue();
                assertThat(tickets.readAll()).isEmpty();
                assertThat(replacement.publishReady(7, ignored -> true)).isTrue();
                assertThat(entry(next).state()).isEqualTo(State.READY);
            } finally {
                if (!processes.previousWritersGone()) {
                    processes.recoverPreviousLaunches(timeout);
                }
            }
        }
    }

    @Test
    void replacedJvmClosesAdmissionAndShutdownHeartbeatPreservesDrain() {
        var exclusive = new AtomicBoolean(true);
        var recovered = new AtomicBoolean(true);
        var capacity = new AtomicInteger(4);
        var original = session("worker-0", exclusive, recovered, capacity);
        original.registerStarting();
        applySettings(original.identity(), 7);
        assertThat(original.publishReady(7, ignored -> true)).isTrue();

        var replacement = session("worker-0", exclusive, recovered, capacity);
        assertThat(replacement.identity().incarnationId()).isNotEqualTo(original.identity().incarnationId());
        replacement.registerStarting();
        assertThat(original.heartbeat()).isFalse();
        assertThat(original.acceptsWork()).isFalse();
        assertThat(entry(replacement.identity()).state()).isEqualTo(State.STARTING);

        applySettings(replacement.identity(), 7);
        assertThat(replacement.publishReady(7, ignored -> true)).isTrue();
        replacement.beginShutdown();
        assertThat(replacement.acceptsWork()).isFalse();
        assertThat(replacement.heartbeat()).isTrue();
        assertThat(entry(replacement.identity()).state()).isEqualTo(State.DRAINING);
    }

    @Test
    void replacementCannotChangeTheRootOfTheRegisteredWorkspace() {
        var original = readyWorker("worker-0", 3, "qwen", 7);
        var changed = new Registration(new Identity(original.workerId(), UUID.randomUUID()),
                URI.create("http://worker-0:8080"), "/different/workspace", "qwen", 3);

        assertThat(registry.replaceStarting(changed, original.incarnationId())).isFalse();
        assertThat(entry(original).registration().identity()).isEqualTo(original);
        assertThat(entry(original).registration().workspaceRoot()).isEqualTo("/tmp/workspace");
    }

    private WorkerRegistrationSession session(String workerId, AtomicBoolean exclusive, AtomicBoolean recovered,
            AtomicInteger capacity) {
        return new WorkerRegistrationSession(workerId, URI.create("http://worker:8080"), "/tmp/workspace", "qwen",
                registry, capacity::get, exclusive::get, recovered::get);
    }

    @Test
    void heartbeatCannotPromoteStartingOrRestoreDraining() {
        var worker = registration("worker-0", 4);
        assertThat(registry.insertStarting(worker)).isTrue();
        assertThat(registry.heartbeat(worker.identity(), 0)).isTrue();
        assertThat(entry(worker.identity()).registration().capacity()).isZero();
        Instant old = ageHeartbeat(worker.identity());
        assertThat(registry.markStale(worker.identity(), old, Duration.ofSeconds(120))).isFalse();
        assertThat(entry(worker.identity()).state()).isEqualTo(State.STARTING);
        applySettings(worker.identity(), 5);
        assertThat(registry.markReady(worker.identity(), 4)).isFalse();
        assertThat(registry.markReady(worker.identity(), 5)).isTrue();
        assertThat(registry.beginDrain(worker.identity())).isTrue();
        assertThat(registry.markReady(worker.identity(), 5)).isFalse();
        assertThat(registry.heartbeat(worker.identity(), 2)).isTrue();
        Instant last = ageHeartbeat(worker.identity());
        assertThat(registry.markStale(worker.identity(), last, Duration.ofSeconds(120))).isFalse();
        assertThat(entry(worker.identity()).state()).isEqualTo(State.DRAINING);
    }

    @Test
    void staleDetectionRechecksHeartbeatAndOnlyTheSameJvmRecovers() {
        var current = registration("worker-0", 4);
        assertThat(registry.insertStarting(current)).isTrue();
        applySettings(current.identity(), 5);
        assertThat(registry.markReady(current.identity(), 5)).isTrue();
        Duration timeout = Duration.ofSeconds(120);
        Instant earlierHeartbeat = ageHeartbeat(current.identity());
        assertThat(registry.heartbeat(current.identity(), 4)).isTrue();
        assertThat(registry.markStale(current.identity(), earlierHeartbeat, timeout)).isFalse();
        assertThat(registry.markStale(current.identity(), entry(current.identity()).lastHeartbeatAt(), timeout)).isFalse();

        Instant staleHeartbeat = ageHeartbeat(current.identity());
        assertThat(registry.markStale(current.identity(), staleHeartbeat, timeout)).isTrue();
        assertThat(entry(current.identity()).state()).isEqualTo(State.UNREACHABLE);
        assertThat(registry.heartbeat(new Identity(current.identity().workerId(), UUID.randomUUID()), 7)).isFalse();
        assertThat(registry.heartbeat(current.identity(), 4)).isTrue();
        assertThat(entry(current.identity()).state()).isEqualTo(State.READY);
    }

    @Test
    void quarantinedIncarnationCannotResumeAndReplacementCanBecomeReady() {
        var first = readyWorker("quarantined", 3, "qwen", 5);
        assertThat(registry.quarantine(first)).isTrue();
        assertThat(entry(first).state()).isEqualTo(State.UNREACHABLE);
        assertThat(entry(first).registration().capacity()).isZero();
        assertThat(registry.heartbeat(first, 9)).isFalse();
        assertThat(registry.recordSettingsApplied(first, 6, 9)).isFalse();
        assertThat(registry.recordSettingsApplyFailure(first, 6)).isFalse();
        assertThat(registry.beginDrain(first)).isFalse();
        placementTransaction(dataSource).executeWithoutResult(status ->
                assertThat(registry.lockCurrentIncarnation(first)).isFalse());

        var replacement = registration(first.workerId(), 3);
        assertThat(registry.replaceStarting(replacement, first.incarnationId())).isTrue();
        assertThat(registry.quarantine(first)).isFalse();
        assertThat(registry.recordSettingsApplied(replacement.identity(), 6, 3)).isTrue();
        assertThat(registry.markReady(replacement.identity(), 6)).isTrue();
        assertThat(registry.heartbeat(replacement.identity(), 3)).isTrue();
    }

    @Test
    void twoReplacementsOfOneIncarnationDoNotBothWin() throws Exception {
        var existing = registration("worker-0", 4);
        var first = registration(existing.identity().workerId(), 2);
        var second = registration(existing.identity().workerId(), 5);
        var start = new CountDownLatch(1);
        assertThat(registry.insertStarting(existing)).isTrue();
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> {
                assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                return registry.replaceStarting(first, existing.identity().incarnationId());
            });
            var b = pool.submit(() -> {
                assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                return registry.replaceStarting(second, existing.identity().incarnationId());
            });
            start.countDown();
            boolean firstWon = a.get(10, TimeUnit.SECONDS);
            assertThat(b.get(10, TimeUnit.SECONDS)).isNotEqualTo(firstWon);
            assertThat(entry(existing.identity()).registration()).isEqualTo(firstWon ? first : second);
        }
    }

    @Test
    void staleUpdateWaitingOnHeartbeatLockRechecksTheCommittedRow() throws Exception {
        var worker = registration("worker-0", 4);
        assertThat(registry.insertStarting(worker)).isTrue();
        applySettings(worker.identity(), 5);
        assertThat(registry.markReady(worker.identity(), 5)).isTrue();
        Instant observed = ageHeartbeat(worker.identity());
        try (var renewalConnection = dataSource.getConnection();
             var sweepConnection = dataSource.getConnection();
             var executor = Executors.newSingleThreadExecutor()) {
            renewalConnection.setAutoCommit(false);
            var renewalSource = new SingleConnectionDataSource(renewalConnection, true);
            var sweepSource = new SingleConnectionDataSource(sweepConnection, true);
            var renewal = new WorkerRegistryRepositoryImpl(new NamedParameterJdbcTemplate(renewalSource));
            var sweeper = new WorkerRegistryRepositoryImpl(new NamedParameterJdbcTemplate(sweepSource));
            int sweepPid = new JdbcTemplate(sweepSource).queryForObject("SELECT pg_backend_pid()", Integer.class);
            try {
                assertThat(renewal.heartbeat(worker.identity(), 2)).isTrue();
                var stale = executor.submit(() -> sweeper.markStale(worker.identity(), observed, Duration.ofSeconds(120)));
                await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(jdbc.queryForObject(
                        "SELECT wait_event_type FROM pg_stat_activity WHERE pid = ?", String.class, sweepPid))
                        .isEqualTo("Lock"));
                renewalConnection.commit();
                assertThat(stale.get(10, TimeUnit.SECONDS)).isFalse();
            } finally {
                renewalConnection.rollback();
            }
        }
        assertThat(entry(worker.identity()).state()).isEqualTo(State.READY);
        assertThat(entry(worker.identity()).registration().capacity()).isEqualTo(2);
    }

    @Test
    void placementLocksAndFiltersCompatibleFreshWorkers() {
        var first = readyWorker("worker-0", 2, "qwen", 7);
        var second = readyWorker("worker-1", 4, "qwen", 7);
        readyWorker("worker-2", 0, "qwen", 7);
        readyWorker("worker-3", 2, "other-profile", 7);
        readyWorker("worker-4", 2, "qwen", 6);
        var stale = readyWorker("worker-5", 2, "qwen", 7);
        ageHeartbeat(stale);
        var draining = readyWorker("worker-6", 2, "qwen", 7);
        assertThat(registry.beginDrain(draining)).isTrue();
        assertThat(registry.insertStarting(registration("worker-7", 2))).isTrue();
        Duration timeout = Duration.ofSeconds(120);

        assertThatThrownBy(() -> registry.lockAssignableWorkers("qwen", 7, timeout))
                .isInstanceOf(IllegalStateException.class);
        var eligible = placementTransaction(dataSource).execute(
                status -> registry.lockAssignableWorkers("qwen", 7, timeout));
        assertThat(eligible).containsExactly(first, second);
    }

    @Test
    void unrelatedRunWritesCanShareTheSameWorkerRegistrationLock() {
        var current = readyWorker("worker-0", 3, "qwen", 7);
        try (var writer = Executors.newSingleThreadExecutor()) {
            placementTransaction(dataSource).executeWithoutResult(status -> {
                assertThat(registry.lockCurrentIncarnation(current)).isTrue();
                var otherRun = writer.submit(() -> placementTransaction(dataSource).execute(
                        second -> registry.lockCurrentIncarnation(current)));
                assertThat(org.junit.jupiter.api.Assertions.assertDoesNotThrow(
                        () -> otherRun.get(3, TimeUnit.SECONDS))).isTrue();
            });
        }
    }

    @Test
    void staleHeartbeatScanUsesDatabaseTimeAndPagesOnlyReadyRegistrations() {
        var first = readyWorker("worker-a", 3, "qwen", 7);
        var last = readyWorker("worker-z", 3, "qwen", 7);
        var draining = readyWorker("worker-d", 3, "qwen", 7);
        readyWorker("worker-fresh", 3, "qwen", 7);
        var starting = registration("worker-starting", 3);
        assertThat(registry.insertStarting(starting)).isTrue();
        assertThat(registry.beginDrain(draining)).isTrue();
        var firstObserved = ageHeartbeat(first);
        var lastObserved = ageHeartbeat(last);
        ageHeartbeat(draining);
        ageHeartbeat(starting.identity());

        var timeout = Duration.ofSeconds(120);
        var page = registry.findStaleHeartbeats(timeout, null, 1);
        assertThat(page).containsExactly(new WorkerRegistryRepository.Heartbeat(first, firstObserved));
        assertThat(registry.findStaleHeartbeats(timeout, first.workerId(), 1))
                .containsExactly(new WorkerRegistryRepository.Heartbeat(last, lastObserved));
        assertThat(registry.findStaleHeartbeats(timeout, last.workerId(), 1)).isEmpty();
    }

    @Test
    void workerCommitWaitingForReplacementCannotUseThePreviousIncarnation() throws Exception {
        var original = readyWorker("worker-0", 3, "qwen", 7);
        var replacement = registration(original.workerId(), 2);

        assertThatThrownBy(() -> registry.lockCurrentIncarnation(original))
                .isInstanceOf(IllegalStateException.class);
        try (var replacementConnection = dataSource.getConnection();
             var writerConnection = dataSource.getConnection();
             var writer = Executors.newSingleThreadExecutor()) {
            replacementConnection.setAutoCommit(false);
            var replacementSource = new SingleConnectionDataSource(replacementConnection, true);
            var writerSource = new SingleConnectionDataSource(writerConnection, true);
            var replacements = new WorkerRegistryRepositoryImpl(new NamedParameterJdbcTemplate(replacementSource));
            var writes = new WorkerRegistryRepositoryImpl(new NamedParameterJdbcTemplate(writerSource));
            int writerPid = new JdbcTemplate(writerSource).queryForObject("SELECT pg_backend_pid()", Integer.class);
            try {
                assertThat(replacements.replaceStarting(replacement, original.incarnationId())).isTrue();
                var write = writer.submit(() -> placementTransaction(writerSource).execute(
                        status -> writes.lockCurrentIncarnation(original)));
                await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(jdbc.queryForObject(
                        "SELECT wait_event_type FROM pg_stat_activity WHERE pid = ?", String.class, writerPid))
                        .isEqualTo("Lock"));
                replacementConnection.commit();
                assertThat(write.get(10, TimeUnit.SECONDS)).isFalse();
                var current = placementTransaction(writerSource).execute(
                        status -> writes.lockCurrentIncarnation(replacement.identity()));
                assertThat(current).isTrue();
            } finally {
                replacementConnection.rollback();
            }
        }
    }

    @Test
    void placementRereadsAfterTheLockAndExcludesRowsItDidNotLock() throws Exception {
        var holder = readyWorker("worker-0", 2, "qwen", 7);
        ageHeartbeat(holder);
        try (var renewalConnection = dataSource.getConnection();
             var placementConnection = dataSource.getConnection();
             var executor = Executors.newSingleThreadExecutor()) {
            renewalConnection.setAutoCommit(false);
            var renewalSource = new SingleConnectionDataSource(renewalConnection, true);
            var placementSource = new SingleConnectionDataSource(placementConnection, true);
            var renewal = new WorkerRegistryRepositoryImpl(new NamedParameterJdbcTemplate(renewalSource));
            var placement = new WorkerRegistryRepositoryImpl(new NamedParameterJdbcTemplate(placementSource));
            int placementPid = new JdbcTemplate(placementSource).queryForObject("SELECT pg_backend_pid()", Integer.class);
            try {
                assertThat(renewal.heartbeat(holder, 2)).isTrue();
                var candidates = executor.submit(() -> placementTransaction(placementSource).execute(
                        status -> placement.lockAssignableWorkers("qwen", 7, Duration.ofSeconds(120))));
                await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(jdbc.queryForObject(
                        "SELECT wait_event_type FROM pg_stat_activity WHERE pid = ?", String.class, placementPid))
                        .isEqualTo("Lock"));
                var newWorker = readyWorker("worker-1", 2, "qwen", 7);
                renewalConnection.commit();
                assertThat(candidates.get(10, TimeUnit.SECONDS)).containsExactly(holder);
                var next = placementTransaction(dataSource).execute(
                        status -> registry.lockAssignableWorkers("qwen", 7, Duration.ofSeconds(120)));
                assertThat(next).containsExactly(holder, newWorker);
            } finally {
                renewalConnection.rollback();
            }
        }
    }

    private TransactionTemplate placementTransaction(DataSource source) {
        var transaction = new TransactionTemplate(new DataSourceTransactionManager(source));
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return transaction;
    }

    private Identity readyWorker(String workerId, int capacity, String profile, long revision) {
        var registration = new Registration(new Identity(workerId, UUID.randomUUID()), URI.create("http://worker:8080"),
                "/tmp/workspace", profile, capacity);
        assertThat(registry.insertStarting(registration)).isTrue();
        applySettings(registration.identity(), revision);
        assertThat(registry.markReady(registration.identity(), revision)).isTrue();
        return registration.identity();
    }

    private Registration registration(String workerId, int capacity) {
        return new Registration(new Identity(workerId, UUID.randomUUID()), URI.create("http://worker:8080"),
                "/tmp/workspace", "qwen", capacity);
    }

    private Entry entry(Identity identity) {
        return registry.findByWorkerId(identity.workerId()).orElseThrow();
    }

    private Instant databaseTime() {
        return jdbc.queryForObject("SELECT clock_timestamp()", (row, index) -> row.getObject(1, OffsetDateTime.class).toInstant());
    }

    private Instant ageHeartbeat(Identity identity) {
        return jdbc.queryForObject("""
                UPDATE run_workers SET last_heartbeat_at = clock_timestamp() - interval '3 minutes'
                WHERE worker_id = ? RETURNING last_heartbeat_at
                """, (row, index) -> row.getObject(1, OffsetDateTime.class).toInstant(), identity.workerId());
    }

    private void applySettings(Identity identity, long revision) {
        jdbc.update("UPDATE run_workers SET settings_applied_revision = ? WHERE worker_id = ?", revision, identity.workerId());
    }

    private void insert(String name, String state, int capacity) {
        jdbc.update("""
                INSERT INTO run_workers(worker_id, incarnation_id, endpoint_uri, state, last_heartbeat_at,
                    capacity, workspace_root, execution_profile_key)
                VALUES (?, ?, 'http://worker:8080', ?, clock_timestamp(), ?, '/tmp/workspace', 'qwen')
                """, name, UUID.randomUUID(), state, capacity);
    }
}
