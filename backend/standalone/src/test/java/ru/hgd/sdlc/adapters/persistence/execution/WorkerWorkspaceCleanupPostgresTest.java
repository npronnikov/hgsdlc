package ru.hgd.sdlc.adapters.persistence.execution;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;
import ru.hgd.sdlc.adapters.plugin.shared.LaunchTicketStore;
import ru.hgd.sdlc.adapters.plugin.shared.ManagedProcessController;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerWorkspaceCleanupExecutor;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerWorkspaceLease;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceCleanupQueue;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceCleanupQueue.Job;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceCleanupQueue.Kind;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.bootstrap.WorkerSchemaTestDatabase;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@EnabledOnOs(OS.LINUX)
class WorkerWorkspaceCleanupPostgresTest {
    private static PostgreSQLContainer<?> database;
    private static JdbcTemplate jdbc;
    private static JdbcTransactionManager transactions;
    private static WorkerRegistryRepositoryImpl registry;
    private static WorkspaceCleanupQueue queue;

    @TempDir
    Path temporary;

    @BeforeAll
    static void migrateDatabase() throws Exception {
        String url = System.getProperty("hgsdlc.test.native-postgres.url");
        String user = System.getProperty("hgsdlc.test.native-postgres.username");
        String password = System.getProperty("hgsdlc.test.native-postgres.password");
        if (url == null) {
            assumeTrue(DockerClientFactory.instance().isDockerAvailable(), "Requires disposable PostgreSQL");
            database = new PostgreSQLContainer<>("postgres:16-alpine");
            database.start();
            url = database.getJdbcUrl();
            user = database.getUsername();
            password = database.getPassword();
        }
        var source = new DriverManagerDataSource(url, user, password);
        jdbc = new JdbcTemplate(source);
        transactions = new JdbcTransactionManager(source);
        var named = new NamedParameterJdbcTemplate(source);
        registry = new WorkerRegistryRepositoryImpl(named, org.mockito.Mockito.mock(WorkerSettingQueries.class));
        queue = new WorkspaceCleanupQueueImpl(named);

        WorkerSchemaTestDatabase.migrate(source);
    }

    @AfterAll
    static void stopDatabase() {
        if (database != null) {
            database.stop();
        }
    }

    @ParameterizedTest(name = "shared PVC = {0}")
    @ValueSource(booleans = {true, false})
    void eachExecutorAcknowledgesOnlyItsOwnFourKindsAndKeepsUnqueuedSibling(boolean shared) throws Exception {
        var firstVolume = createVolume("first");
        var secondVolume = shared ? firstVolume : createVolume("second");
        try (var first = startWorker(firstVolume); var second = startWorker(secondVolume)) {
            var benchmark = UUID.randomUUID();
            var firstJobs = jobs(first, benchmark, 1);
            var secondJobs = jobs(second, benchmark, 2);
            var sibling = writeMarker(evidenceRoot(first, benchmark).resolve("case-3"), "unqueued sibling");
            new TransactionTemplate(transactions).executeWithoutResult(status -> {
                assertThat(queue.lockOwners(List.of(first.workerId(), second.workerId()))).isTrue();
                firstJobs.forEach(this::enqueue);
                secondJobs.forEach(this::enqueue);
            });

            // The neighboring Run remains busy while the first executor polls its own queue.
            var secondRun = secondJobs.getFirst();
            try (var permit = second.activities().enterWriter(UUID.fromString(secondRun.targetKey()))) {
                first.executor().poll();
                assertThat(queue.pending(first.workerId(), null, 10)).isEmpty();
                assertThat(queue.pending(second.workerId(), null, 10)).containsExactlyInAnyOrderElementsOf(secondJobs);
                firstJobs.forEach(job -> assertThat(job.path()).doesNotExist());
                secondJobs.forEach(job -> assertThat(job.path().resolve("marker")).exists());
                assertThat(sibling).hasContent("unqueued sibling");
            }

            assertThat(registry.beginDrain(second.identity())).isTrue();
            second.executor().poll();
            assertThat(queue.pending(second.workerId(), null, 10)).isEmpty();
            secondJobs.forEach(job -> assertThat(job.path()).doesNotExist());
            assertThat(sibling).hasContent("unqueued sibling");
            assertThat(Files.isDirectory(first.volume())).isTrue();
            assertThat(Files.isDirectory(second.volume())).isTrue();
        }
    }

    @Test
    void pendingDiagnosticsReportOfflineOwnersLegacyAgeAndErrors() throws Exception {
        Path volume = createVolume("queue-diagnostics");
        String workerId;
        List<Job> jobs;
        try (var worker = startWorker(volume)) {
            workerId = worker.workerId();
            jobs = jobs(worker, UUID.randomUUID(), 1);
            new TransactionTemplate(transactions).executeWithoutResult(status -> {
                assertThat(queue.lockOwners(List.of(workerId))).isTrue();
                jobs.forEach(this::enqueue);
            });
        }
        var run = jobs.getFirst();
        var legacy = jobs.get(1);
        OffsetDateTime enqueuedAt = OffsetDateTime.now().minusDays(2).withNano(0);
        jdbc.update("UPDATE workspace_cleanup_jobs SET enqueued_at=? WHERE worker_id=? AND target_key=?",
                enqueuedAt, workerId, run.targetKey());
        jdbc.update("UPDATE workspace_cleanup_jobs SET enqueued_at=NULL WHERE worker_id=? AND target_key=?",
                workerId, legacy.targetKey());
        queue.recordError(run, "Target process exit has not been confirmed");

        assertThat(queue.diagnostics()).filteredOn(status -> status.workerId().equals(workerId)).hasSize(3)
                .anySatisfy(status -> {
                    assertThat(status.kind()).isEqualTo("RUN");
                    assertThat(status.pending()).isOne();
                    assertThat(status.failed()).isOne();
                    assertThat(status.unknownAge()).isZero();
                    assertThat(status.oldestEnqueuedAt()).isEqualTo(enqueuedAt.toInstant());
                    assertThat(status.errors()).containsExactly("Target process exit has not been confirmed");
                })
                .anySatisfy(status -> {
                    assertThat(status.kind()).isEqualTo("BENCHMARK_EVIDENCE");
                    assertThat(status.pending()).isOne();
                    assertThat(status.failed()).isZero();
                    assertThat(status.unknownAge()).isOne();
                    assertThat(status.oldestEnqueuedAt()).isNull();
                })
                .anySatisfy(status -> {
                    assertThat(status.kind()).isEqualTo("ASSISTANT_CONVERSATION");
                    assertThat(status.pending()).isOne();
                    assertThat(status.oldestEnqueuedAt()).isNotNull();
                });
        jdbc.update("DELETE FROM workspace_cleanup_jobs WHERE worker_id=?", workerId);
    }

    private void enqueue(Job job) {
        queue.enqueue(job.workerId(), job.kind(), job.targetKey(), job.path());
    }

    private List<Job> jobs(Worker worker, UUID benchmark, int ordinal) throws IOException {
        var run = UUID.randomUUID();
        var evidenceCase = UUID.randomUUID();
        var assistant = UUID.randomUUID();
        var pending = List.of(
                new Job(worker.workerId(), Kind.RUN, run.toString(), worker.volume().resolve("runs").resolve(run.toString())),
                new Job(worker.workerId(), Kind.BENCHMARK_EVIDENCE, benchmark + "/" + evidenceCase + "/" + ordinal,
                        evidenceRoot(worker, benchmark).resolve("case-" + ordinal)),
                new Job(worker.workerId(), Kind.ASSISTANT_CONVERSATION, assistant.toString(),
                        worker.volume().resolve("assistant").resolve(assistant.toString())));
        for (Job job : pending) {
            writeMarker(job.path(), job.workerId() + "/" + job.kind());
        }
        return pending;
    }

    private Path createVolume(String name) throws IOException {
        var volume = Files.createDirectory(temporary.resolve(name)).toRealPath();
        Files.writeString(volume.resolve(".hgsdlc-volume-id"), UUID.randomUUID().toString());
        return volume;
    }

    private Worker startWorker(Path volume) throws IOException, InterruptedException {
        var identity = new Identity("full-cleanup-" + UUID.randomUUID(), UUID.randomUUID());
        var volumeId = UUID.fromString(Files.readString(volume.resolve(".hgsdlc-volume-id")));
        var lease = WorkerWorkspaceLease.acquire(volume, volumeId, identity.workerId());
        try {
            var tickets = new LaunchTicketStore(lease.launchDirectory(), volumeId, identity.workerId(), new ObjectMapper());
            var controller = new ManagedProcessController(tickets, mock(ManagedProcessController.PlatformProcessGroups.class));
            var processes = new WorkerRunProcesses(lease, volumeId, identity, controller);
            processes.recoverPreviousLaunches(Duration.ofSeconds(2));
            var session = new WorkerRegistrationSession(identity, URI.create("http://127.0.0.1:1"), volume.toString(),
                    "test", registry, () -> 1, lease::verifyMountedVolume, processes::previousWritersGone);
            session.registerStarting();
            assertThat(session.acknowledgeSettings(0, 1)).isTrue();
            new TransactionTemplate(transactions).executeWithoutResult(status ->
                    assertThat(session.publishReady(0, ignored -> true)).isTrue());

            var executor = new WorkerWorkspaceCleanupExecutor(queue, session, registry, lease, processes,
                    volume, jdbc, transactions);
            return new Worker(identity, lease, executor, volume, processes.activities());
        } catch (IOException | InterruptedException | RuntimeException | Error failure) {
            try {
                lease.close();
            } catch (IOException closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            throw failure;
        }
    }

    private static Path evidenceRoot(Worker worker, UUID benchmark) {
        return worker.volume().resolve("benchmark-evidence").resolve(benchmark.toString());
    }

    private static Path writeMarker(Path folder, String value) throws IOException {
        return Files.writeString(Files.createDirectories(folder).resolve("marker"), value);
    }

    private record Worker(Identity identity, WorkerWorkspaceLease lease, WorkerWorkspaceCleanupExecutor executor,
                          Path volume, RunActivityRegistry activities) implements AutoCloseable {
        String workerId() {
            return identity.workerId();
        }

        @Override
        public void close() throws IOException {
            lease.close();
        }
    }
}
