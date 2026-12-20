package ru.hgd.sdlc.adapters.persistence.execution;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.DockerClientFactory;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;
import ru.hgd.sdlc.adapters.plugin.shared.LaunchTicketStore;
import ru.hgd.sdlc.adapters.plugin.shared.ManagedProcessController;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerWorkspaceCleanupExecutor;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceCleanupQueue;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceCleanupQueue.Kind;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerWorkspaceLease;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.bootstrap.WorkerSchemaTestDatabase;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.mock;

@EnabledOnOs(OS.LINUX)
class WorkerPartialRetentionPostgresTest {
    private static PostgreSQLContainer<?> database;

    private static JdbcTemplate jdbc;
    private static JdbcTransactionManager transactions;
    private static WorkerRegistryRepositoryImpl registry;
    private static WorkspaceCleanupQueue queue;
    @TempDir
    Path temp;
    private final UUID project = UUID.randomUUID();
    private final OffsetDateTime now = OffsetDateTime.now().withNano(0);

    @BeforeAll
    static void migrate() throws Exception {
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
        registry = new WorkerRegistryRepositoryImpl(new NamedParameterJdbcTemplate(source),
                org.mockito.Mockito.mock(WorkerSettingQueries.class));
        queue = new WorkspaceCleanupQueueImpl(new NamedParameterJdbcTemplate(source));
        WorkerSchemaTestDatabase.migrate(source);
    }

    @AfterAll
    static void stopDatabase() {
        if (database != null) {
            database.stop();
        }
    }

    @BeforeEach
    void insertProject() {
        var team = UUID.randomUUID();
        var provider = UUID.randomUUID();
        jdbc.update("INSERT INTO teams(id,name,status,created_at,updated_at) VALUES (?,?,'ACTIVE',now(),now())",
                team, team.toString());
        jdbc.update("INSERT INTO scm_providers(id,name,scm_provider,created_at,updated_at) VALUES (?,?,'GITHUB',now(),now())",
                provider, provider.toString());
        jdbc.update("""
                INSERT INTO projects(id,name,status,team_id,scm_provider_id,created_at,updated_at)
                VALUES (?,?,'ACTIVE',?,?,now(),now())
                """, project, project.toString(), team, provider);
    }

    @Test
    void workerPollDoesNotDeleteExistingRunsEvenWithExpiredLegacyPolicy() throws Exception {
        var volume = volume("shared");
        try (var first = worker(volume); var second = worker(volume)) {
            var cleared = run(first, "COMPLETED", 10);
            jdbc.update("UPDATE runs SET cleared_at=? WHERE id=?", now.minusDays(9), cleared);
            Files.delete(first.runPath(cleared).resolve("payload"));
            var protectedRun = run(first, "COMPLETED", 10);
            jdbc.update("UPDATE runs SET benchmark_protected=true WHERE id=?", protectedRun);
            var active = run(first, "RUNNING", 10);
            var neighbor = run(second, "FAILED", 10);

            first.executor().poll();
            second.executor().poll();

            for (var id : List.of(cleared, protectedRun, active, neighbor)) {
                assertThat(jdbc.queryForObject("SELECT count(*) FROM runs WHERE id=?", Long.class, id)).isOne();
            }
            assertThat(first.runPath(cleared).resolve(".hgsdlc/checkpoint")).hasContent("keep");
            assertThat(first.runPath(protectedRun).resolve("payload")).hasContent("disposable");
            assertThat(first.runPath(active).resolve("payload")).hasContent("disposable");
            assertThat(second.runPath(neighbor).resolve("payload")).hasContent("disposable");
            assertThat(queue.pending(first.session().identity().workerId(), null, 10)).isEmpty();
        }
    }

    @Test
    void newIncarnationConsumesOfflineOwnersLegacyCleanupJobAndPreservesNeighbor() throws Exception {
        Path firstVolume = volume("offline");
        Path secondVolume = volume("online");
        String owner;
        UUID cleared;
        Path clearedPath;
        try (var first = worker(firstVolume)) {
            owner = first.session().identity().workerId();
            cleared = run(first, "COMPLETED", 10);
            clearedPath = first.runPath(cleared);
            jdbc.update("UPDATE runs SET cleared_at=? WHERE id=?", now.minusDays(9), cleared);
            Files.delete(clearedPath.resolve("payload"));
        }
        try (var second = worker(secondVolume)) {
            UUID neighbor = run(second, "FAILED", 10);
            // Simulate the single committed Control Plane transaction while its physical owner is offline.
            new TransactionTemplate(transactions).executeWithoutResult(status -> {
                assertThat(queue.lockOwners(List.of(owner))).isTrue();
                jdbc.update("DELETE FROM runs WHERE id=?", cleared);
                queue.enqueue(owner, Kind.RUN, cleared.toString(), clearedPath);
            });
            second.executor().poll();
            assertThat(clearedPath.resolve(".hgsdlc/checkpoint")).hasContent("keep");
            assertThat(queue.pending(owner, null, 10)).hasSize(1);
            try (var replacement = worker(firstVolume, owner)) {
                replacement.executor().poll();
                assertThat(queue.pending(owner, null, 10)).isEmpty();
                assertThat(clearedPath).doesNotExist();
                assertThat(second.runPath(neighbor).resolve("payload")).hasContent("disposable");
            }
        }
    }

    private Path volume(String name) throws IOException {
        var root = Files.createDirectory(temp.resolve(name)).toRealPath();
        Files.writeString(root.resolve(".hgsdlc-volume-id"), UUID.randomUUID().toString());
        return root;
    }

    private Worker worker(Path root) throws IOException, InterruptedException {
        return worker(root, "retention-" + UUID.randomUUID());
    }

    private Worker worker(Path root, String owner) throws IOException, InterruptedException {
        var id = new Identity(owner, UUID.randomUUID());
        var volumeId = UUID.fromString(Files.readString(root.resolve(".hgsdlc-volume-id")));
        var lease = WorkerWorkspaceLease.acquire(root, volumeId, id.workerId());
        try {
            var tickets = new LaunchTicketStore(lease.launchDirectory(), volumeId, id.workerId(), new ObjectMapper());
            var controller = new ManagedProcessController(tickets, mock(ManagedProcessController.PlatformProcessGroups.class));
            var processes = new WorkerRunProcesses(lease, volumeId, id, controller);
            processes.recoverPreviousLaunches(Duration.ofSeconds(2));
            var session = new WorkerRegistrationSession(id, URI.create("http://127.0.0.1:1"), root.toString(), "test",
                    registry, () -> 1, lease::isHeld, processes::previousWritersGone);
            session.registerStarting();
            assertThat(session.acknowledgeSettings(0, 1)).isTrue();
            new TransactionTemplate(transactions).executeWithoutResult(status ->
                    assertThat(session.publishReady(0, ignored -> true)).isTrue());
            return new Worker(session, lease, new WorkerWorkspaceCleanupExecutor(queue, session, registry,
                    lease, processes, root, jdbc, transactions), root);
        } catch (IOException | InterruptedException | RuntimeException | Error failure) {
            try {
                lease.close();
            } catch (IOException closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            throw failure;
        }
    }

    private UUID run(Worker worker, String status, int daysAgo) throws IOException {
        var id = UUID.randomUUID();
        var path = Files.createDirectories(worker.runPath(id));
        Files.writeString(path.resolve("payload"), "disposable");
        Files.createDirectory(path.resolve(".hgsdlc"));
        Files.writeString(path.resolve(".hgsdlc/checkpoint"), "keep");
        jdbc.update("""
                INSERT INTO runs(id,project_id,target_branch,flow_canonical_name,flow_snapshot_json,status,
                    current_node_id,feature_request,created_by,created_at,work_branch,gate_mode,launch_source,
                    workspace_root,worker_id)
                VALUES (?,?,'main','test@1','{}',?,'done','test','actor',?,?,
                    'REQUIRE_ALL_GATES','RUN_CONSOLE',?,?)
                """, id, project, status, now.minusDays(daysAgo), "retention-" + id, path.toString(),
                worker.session().identity().workerId());
        return id;
    }

    private record Worker(WorkerRegistrationSession session, WorkerWorkspaceLease lease,
                          WorkerWorkspaceCleanupExecutor executor, Path root) implements AutoCloseable {
        Path runPath(UUID id) {
            return root.resolve("runs").resolve(id.toString());
        }

        @Override public void close() throws IOException { lease.close(); }
    }
}
