package ru.hgd.sdlc.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.DockerClientFactory;
import ru.hgd.sdlc.adapters.persistence.execution.OwnedWorkspaceRetentionStoreImpl;
import ru.hgd.sdlc.adapters.persistence.execution.WorkerRegistryRepositoryImpl;
import ru.hgd.sdlc.adapters.plugin.agent.acp.OpenCodeSessionCleanup;
import ru.hgd.sdlc.adapters.plugin.shared.LaunchTicket;
import ru.hgd.sdlc.adapters.plugin.shared.LaunchTicketStore;
import ru.hgd.sdlc.adapters.plugin.shared.ManagedProcessController;
import ru.hgd.sdlc.adapters.plugin.shared.OwnedRunWorkspaceRetentionArea;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerWorkspaceLease;
import ru.hgd.sdlc.application.execution.port.out.OwnedWorkspaceRetentionArea;
import ru.hgd.sdlc.application.execution.port.out.RunWorkspaceCleanupLogRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.service.OwnedRunWorkspaceRetention;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.settings.WorkspaceRetentionSettings;
import ru.hgd.sdlc.application.shared.port.out.DiskSpacePort;
import ru.hgd.sdlc.bootstrap.WorkerSchemaTestDatabase;
import ru.hgd.sdlc.domain.execution.RunWorkspaceCleanupLogEntity;
import ru.hgd.sdlc.domain.execution.WorkspaceCleanupReason;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@EnabledOnOs(OS.LINUX)
class WorkerPartialRetentionPostgresTest {
    private static PostgreSQLContainer<?> database;
    private final OpenCodeSessionCleanup sessions = mock(OpenCodeSessionCleanup.class);
    private Runnable afterLogSaved = () -> {};

    private static JdbcTemplate jdbc;
    private static JdbcTransactionManager transactions;
    private static WorkerRegistryRepositoryImpl registry;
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
        registry = new WorkerRegistryRepositoryImpl(new NamedParameterJdbcTemplate(source));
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
    void sharedPvcScopeDoesNotMeasureOrClearNeighborsAndPreservesPins() throws Exception {
        var volume = volume("shared");
        try (var first = worker(volume); var second = worker(volume)) {
            var owned = run(first, "COMPLETED", 10);
            var neighbor = run(second, "COMPLETED", 10);
            var running = run(first, "RUNNING", 10);
            var snapshot = run(first, "FAILED", 10);
            jdbc.update("""
                    INSERT INTO failure_snapshot_operations(id,run_id,request_key,branch_name,requested_by,status,
                        repository_states_json,created_at,updated_at) VALUES (?,?,'pin','snapshot','actor','PENDING','{}',now(),now())
                    """, UUID.randomUUID(), snapshot);
            var debug = run(first, "FAILED", 10);
            jdbc.update("""
                    INSERT INTO debug_continuations(id,run_id,request_key,checkpoint_node_execution_id,draft_resource_version,
                        frozen_payload_json,status,created_at,updated_at) VALUES (?,?,'pin',?,0,'{}','NEEDS_RESTORE',now(),now())
                    """, UUID.randomUUID(), debug, UUID.randomUUID());
            var benchmark = run(first, "COMPLETED", 10);
            jdbc.update("UPDATE runs SET benchmark_protected=true WHERE id=?", benchmark);
            jdbc.update("""
                    INSERT INTO run_input_files(run_id,source_id,file_no,file_name,content) VALUES (?,?,0,'original',?)
                    """, owned, owned, new byte[] {1, 2});
            Files.createSymbolicLink(first.runPath(owned).resolve("link"), second.runPath(neighbor));
            var busy = run(first, "COMPLETED", 10);
            var unresolved = run(first, "COMPLETED", 10);
            first.activities().holdForUnconfirmedProcess(unresolved, UUID.randomUUID());

            var retention = retention(first, first.area(), 0, path -> {
                throw new AssertionError("Age-only retention must not measure disk capacity");
            });
            try (var writer = first.activities().enterWriter(busy)) {
                assertThat(retention.cleanup("test", false).deletedRunCount()).isEqualTo(1);
            }

            assertThat(first.runPath(owned).resolve("payload")).doesNotExist();
            assertThat(first.runPath(owned).resolve("link")).doesNotExist();
            assertThat(first.runPath(owned).resolve(".hgsdlc/checkpoint")).exists();
            assertThat(clearedAt(owned)).isNotNull();
            assertThat(jdbc.queryForObject("SELECT content FROM run_input_files WHERE run_id=?", byte[].class, owned))
                    .containsExactly(1, 2);
            for (var protectedRun : List.of(neighbor, running, snapshot, debug, benchmark, busy, unresolved)) {
                assertThat(first.runPath(protectedRun).resolve("payload")).exists();
                assertThat(clearedAt(protectedRun)).isNull();
            }
            assertThat(jdbc.queryForObject("SELECT count(*) FROM workspace_cleanup_jobs", Integer.class)).isZero();
        }
    }

    @Test
    void lowDiskUsesOwnerVolumeWhileDraining() throws Exception {
        try (var first = worker(volume("first")); var second = worker(volume("second"))) {
            var owned = run(first, "COMPLETED", 1);
            var other = run(second, "COMPLETED", 1);
            var waiting = run(first, "WAITING_GATE", 1);
            assertThat(registry.beginDrain(first.session().identity())).isTrue();
            var measured = new AtomicReference<Path>();
            var retention = retention(first, first.area(), 1, path -> {
                measured.set(path);
                return new DiskSpacePort.DiskSpace(0, 100000);
            });
            assertThat(retention.cleanup("prelaunch", true).deletedRunCount()).isEqualTo(1);
            assertThat(measured.get()).isEqualTo(first.area().root());
            assertThat(clearedAt(owned)).isNotNull();
            assertThat(clearedAt(other)).isNull();
            assertThat(clearedAt(waiting)).isNull();
            assertThat(second.runPath(other).resolve("payload")).exists();
        }
    }

    @Test
    void retriesAnInterruptedPhysicalPassAfterTheClearedMarkerCommits() throws Exception {
        try (var first = worker(volume("retry"))) {
            var run = run(first, "COMPLETED", 10);
            Files.writeString(first.runPath(run).resolve("another"), "left over");
            var failed = new AtomicBoolean();
            var faulty = new OwnedWorkspaceRetentionArea() {
                @Override public Path root() { return first.area().root(); }
                @Override public boolean mounted() { return first.area().mounted(); }
                @Override public boolean noNativeWriters(UUID id) throws IOException {
                    return first.area().noNativeWriters(id);
                }

                @Override
                public Optional<RunDirectory> openRun(UUID id) throws IOException {
                    return first.area().openRun(id).map(directory -> new RunDirectory() {
                        @Override public boolean hasContentsToDelete() { return directory.hasContentsToDelete(); }
                        @Override public void close() throws IOException { directory.close(); }

                        @Override
                        public void finishCleanup(BooleanSupplier permit) throws IOException { directory.finishCleanup(permit); }

                        @Override
                        public Deletion deleteContents(BooleanSupplier permit,
                                WorkspaceCleanupReason reason) throws IOException {
                            if (failed.compareAndSet(false, true)) {
                                assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
                                assertThat(clearedAt(id)).isNotNull();
                                Files.delete(first.runPath(id).resolve("payload"));
                                throw new IOException("injected partial deletion");
                            }
                            return directory.deleteContents(permit, reason);
                        }

                        @Override
                        public Deletion deleteSessions(BooleanSupplier permit) throws IOException {
                            return directory.deleteSessions(permit);
                        }
                    });
                }
            };
            var retention = retention(first, faulty, 0, path -> new DiskSpacePort.DiskSpace(0, 0));
            assertThat(retention.cleanup("test", false).deletedRunCount()).isZero();
            var persisted = clearedAt(run);
            assertThat(persisted).isNotNull();
            assertThat(first.runPath(run).resolve("another")).exists();

            assertThat(retention.cleanup("test", false).deletedRunCount()).isEqualTo(1);
            assertThat(clearedAt(run)).isEqualTo(persisted);
            assertThat(jdbc.queryForObject("SELECT resource_version FROM runs WHERE id=?", Long.class, run)).isEqualTo(1);
            assertThat(first.runPath(run).resolve("another")).doesNotExist();
            assertThat(first.runPath(run).resolve(".hgsdlc/checkpoint")).exists();
        }
    }

    @Test
    void refusesSymlinkedRunAndThenRefusesTheLostVolumeBeforeProbingDisk() throws Exception {
        try (var first = worker(volume("guard"))) {
            var run = run(first, "COMPLETED", 10);
            var moved = Files.move(first.runPath(run), temp.resolve("outside-run"));
            Files.createSymbolicLink(first.runPath(run), moved);
            var retention = retention(first, first.area(), 0, path -> {
                throw new AssertionError("Unexpected disk probe");
            });
            assertThat(retention.cleanup("test", false).deletedRunCount()).isZero();
            assertThat(moved.resolve("payload")).exists();
            assertThat(clearedAt(run)).isNull();

            Files.writeString(first.area().root().resolve(".hgsdlc-volume-id"), UUID.randomUUID().toString());
            assertThat(retention(first, first.area(), 1, path -> {
                throw new AssertionError("Must not probe a replaced volume");
            }).cleanup("prelaunch", true).skipped()).isTrue();
        }
    }

    @Test
    void leavesFilesAndMarkerAloneWhileDurableNativeTicketsStillReferToTheRun() throws Exception {
        try (var first = worker(volume("native-ticket"))) {
            var terminalRun = run(first, "COMPLETED", 10);
            var gateRun = run(first, "WAITING_GATE", 10);
            var unrelated = run(first, "COMPLETED", 10);
            var identity = first.session().identity();
            first.tickets().persist(new LaunchTicket(first.volumeId(), identity.workerId(),
                    identity.incarnationId(), terminalRun, UUID.randomUUID(), first.runPath(terminalRun), null, null));
            first.tickets().persist(new LaunchTicket(first.volumeId(), identity.workerId(),
                    identity.incarnationId(), UUID.randomUUID(), UUID.randomUUID(), first.runPath(gateRun), null, null));

            assertThat(retention(first, first.area(), 0, path -> new DiskSpacePort.DiskSpace(0, 0))
                    .cleanup("test", false).deletedRunCount()).isEqualTo(1);
            assertThat(first.runPath(terminalRun).resolve("payload")).exists();
            assertThat(first.runPath(gateRun).resolve("payload")).exists();
            assertThat(clearedAt(terminalRun)).isNull();
            assertThat(clearedAt(gateRun)).isNull();
            assertThat(first.runPath(unrelated).resolve("payload")).doesNotExist();
            assertThat(first.tickets().readAll()).hasSize(2);
        }
    }

    @Test
    void recordsCompletionAfterTheLastChildWasRemovedButTheAuditWriteWasLost() throws Exception {
        try (var first = worker(volume("lost-cleanup-log"))) {
            var run = run(first, "COMPLETED", 10);
            jdbc.update("UPDATE runs SET cleared_at=?, resource_version=1 WHERE id=?", now.minusHours(1), run);
            Files.delete(first.runPath(run).resolve("payload"));
            var retention = retention(first, first.area(), 0, path -> new DiskSpacePort.DiskSpace(0, 0));

            var completed = retention.cleanup("test", false);
            assertThat(completed.deletedRunCount()).isEqualTo(1);
            assertThat(completed.bytesFreed()).isZero();
            assertThat(clearedAt(run)).isEqualTo(now.minusHours(1));
            assertThat(jdbc.queryForObject("SELECT resource_version FROM runs WHERE id=?", Long.class, run)).isEqualTo(1L);
            assertThat(first.runPath(run).resolve(".hgsdlc/checkpoint")).exists();
            assertThat(retention.cleanup("test", false).deletedRunCount()).isZero();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM run_workspace_cleanup_log WHERE run_id=?",
                    Integer.class, run)).isEqualTo(1);
        }
    }

    @Test
    void slowSessionCleanupDoesNotBlockDiskRecoveryForNewRuns() throws Exception {
        try (var worker = worker(volume("concurrent"))) {
            var id = run(worker, "COMPLETED", 10);
            var path = worker.runPath(id);
            String digest = "d".repeat(64);
            Files.createFile(path.resolve(".opencode-shared-" + digest));
            var other = run(worker, "COMPLETED", 1);
            var service = retention(worker, worker.area(), 1, ignored -> new DiskSpacePort.DiskSpace(0, 100000));
            org.mockito.Mockito.doAnswer(call -> {
                assertThat(worker.runPath(other).resolve("payload")).doesNotExist();
                var recent = run(worker, "COMPLETED", 1);
                var result = service.cleanup("prelaunch", true);
                assertThat(result.skipped()).isFalse();
                assertThat(result.bytesFreed()).isEqualTo(10);
                assertThat(worker.runPath(recent).resolve("payload")).doesNotExist();
                assertThat(call.getArgument(2, BooleanSupplier.class).getAsBoolean()).isTrue();
                return null;
            }).when(sessions).clean(eq(path), eq(digest), any());
            var result = service.cleanup("system", false);
            assertThat(result.deletedRunCount()).isEqualTo(2);
            assertThat(result.bytesFreed()).isEqualTo(20);
            verify(sessions).clean(eq(path), eq(digest), any());
        }
    }

    @Test
    void prelaunchFreesDiskAndDefersSharedSessionsUntilSuccessfulRetry() throws Exception {
        try (var first = worker(volume("deferred"))) {
            var id = run(first, "COMPLETED", 1);
            var path = first.runPath(id);
            String digest = "d".repeat(64);
            var marker = Files.createFile(path.resolve(".opencode-shared-" + digest));
            var source = Files.writeString(temp.resolve("auth.json"), "fixture");
            Files.createSymbolicLink(Files.createDirectory(path.resolve(".codex-home")).resolve("auth.json"), source);
            var service = retention(first, first.area(), 1, ignored -> new DiskSpacePort.DiskSpace(0, 100000));
            var deferred = service.cleanup("prelaunch", true);
            assertThat(deferred.bytesFreed()).isEqualTo(10);
            assertThat(deferred.deletedRunCount()).isZero();
            assertThat(clearedAt(id)).isNotNull();
            assertThat(source).hasContent("fixture");
            assertThat(path.resolve(".codex-home")).doesNotExist();
            assertThat(path.resolve("payload")).doesNotExist();
            var pending = Path.of(marker + ".LOW_SPACE.10");
            assertThat(pending).exists();
            verifyNoInteractions(sessions);

            doThrow(new IOException("unavailable")).doAnswer(call -> {
                assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
                assertThat(call.getArgument(2, BooleanSupplier.class).getAsBoolean()).isTrue();
                return null;
            }).when(sessions).clean(eq(path), eq(digest), any());
            assertThat(service.cleanup("system", false).deletedRunCount()).isZero();
            assertThat(pending).exists();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM run_workspace_cleanup_log WHERE run_id=?", Integer.class, id)).isZero();
            var result = service.cleanup("system", false);
            assertThat(result.deletedRunCount()).isEqualTo(1);
            assertThat(result.bytesFreed()).isZero();
            assertThat(path.resolve(".hgsdlc/checkpoint")).exists();
            assertThat(pending).doesNotExist();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM run_workspace_cleanup_log WHERE run_id=? AND reason='LOW_SPACE' AND size_bytes=10",
                    Integer.class, id)).isEqualTo(1);
        }
    }

    @Test
    void retriesFailedAuditWithOriginalBytesAndReasonAfterSessionCleanup() throws Exception {
        try (var first = worker(volume("failed-audit"))) {
            var id = run(first, "COMPLETED", 10);
            var path = first.runPath(id);
            String digest = "a".repeat(64);
            var marker = Files.createFile(path.resolve(".opencode-shared-" + digest));
            var service = retention(first, first.area(), 0, ignored -> new DiskSpacePort.DiskSpace(0, 0));

            // PostgreSQL rejects a missing triggered_by when saving the cleanup log.
            assertThatThrownBy(() -> service.cleanup(null, false)).isInstanceOf(DataIntegrityViolationException.class);
            assertThat(path.resolve("payload")).doesNotExist();
            var pending = Path.of(marker + ".AGE.10");
            assertThat(pending).exists();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM run_workspace_cleanup_log WHERE run_id=?", Integer.class, id)).isZero();

            var retry = service.cleanup("system", false);
            assertThat(retry.deletedRunCount()).isEqualTo(1);
            assertThat(retry.bytesFreed()).isZero();
            assertThat(pending).doesNotExist();
            verify(sessions, times(2)).clean(eq(path), eq(digest), any());
            assertThat(jdbc.queryForList("SELECT size_bytes FROM run_workspace_cleanup_log WHERE run_id=? AND reason='AGE'",
                    Long.class, id)).containsExactly(10L);
        }
    }

    @Test
    void retainsMarkerWithoutLosingSuccessWhenWorkerIsFencedAfterAudit() throws Exception {
        try (var first = worker(volume("lost-owner"))) {
            var id = run(first, "COMPLETED", 10);
            var marker = Files.createFile(first.runPath(id).resolve(".opencode-shared-" + "c".repeat(64)));
            var service = retention(first, first.area(), 0, ignored -> new DiskSpacePort.DiskSpace(0, 0));
            afterLogSaved = () -> assertThat(registry.quarantine(first.session().identity())).isTrue();

            var result = service.cleanup("system", false);

            assertThat(result.deletedRunCount()).isEqualTo(1);
            assertThat(result.bytesFreed()).isEqualTo(10);
            assertThat(Path.of(marker + ".AGE.10")).exists();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM run_workspace_cleanup_log WHERE run_id=?", Integer.class, id)).isEqualTo(1);
        }
    }

    @Test
    void localDatabaseAndSidecarsAreRemovedWithoutStartingAnAgent() throws Exception {
        try (var first = worker(volume("local"))) {
            var id = run(first, "COMPLETED", 10);
            Path db = Files.createDirectory(first.runPath(id).resolve(".opencode-run"));
            for (String suffix : List.of("", "-wal", "-shm")) Files.createFile(db.resolve("opencode.db" + suffix));
            var service = retention(first, first.area(), 0, path -> new DiskSpacePort.DiskSpace(0, 0));
            assertThat(service.cleanup("system", false).deletedRunCount()).isEqualTo(1);
            assertThat(db).doesNotExist();
            verifyNoInteractions(sessions);
        }
    }

    private Path volume(String name) throws IOException {
        var root = Files.createDirectory(temp.resolve(name)).toRealPath();
        Files.writeString(root.resolve(".hgsdlc-volume-id"), UUID.randomUUID().toString());
        return root;
    }

    private Worker worker(Path root) throws IOException, InterruptedException {
        var id = new Identity("retention-" + UUID.randomUUID(), UUID.randomUUID());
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
            return new Worker(session, lease, new OwnedRunWorkspaceRetentionArea(root, lease, processes, sessions),
                    processes.activities(), volumeId, tickets);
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

    private OffsetDateTime clearedAt(UUID run) {
        return jdbc.queryForObject("SELECT cleared_at FROM runs WHERE id=?", OffsetDateTime.class, run);
    }

    private OwnedRunWorkspaceRetention retention(Worker worker, OwnedWorkspaceRetentionArea area, int diskMinimum,
            DiskSpacePort disk) {
        var settings = mock(WorkspaceRetentionSettings.class);
        when(settings.getDiskMinFreeGb()).thenReturn(diskMinimum);
        when(settings.getWorkspaceRetentionDaysActive()).thenReturn(7);
        when(settings.getWorkspaceRetentionDaysTerminal()).thenReturn(7);
        var logs = mock(RunWorkspaceCleanupLogRepository.class);
        when(logs.saveAll(anyList())).thenAnswer(call -> {
            List<RunWorkspaceCleanupLogEntity> entries = call.getArgument(0);
            for (var entry : entries) {
                jdbc.update("""
                        INSERT INTO run_workspace_cleanup_log(id,cleaned_at,run_id,run_status,size_bytes,reason,triggered_by)
                        VALUES (?,?,?,?,?,?,?)
                        """, entry.getId(), now, entry.getRunId(), entry.getRunStatus().name(), entry.getSizeBytes(),
                        entry.getReason().name(), entry.getTriggeredBy());
            }
            afterLogSaved.run();
            return entries;
        });
        return new OwnedRunWorkspaceRetention(worker.session(), registry, worker.activities(),
                new OwnedWorkspaceRetentionStoreImpl(jdbc), area, settings, disk, () -> now.toInstant().truncatedTo(ChronoUnit.SECONDS),
                logs, transactions);
    }

    private record Worker(WorkerRegistrationSession session, WorkerWorkspaceLease lease,
                          OwnedWorkspaceRetentionArea area, RunActivityRegistry activities, UUID volumeId,
                          LaunchTicketStore tickets) implements AutoCloseable {
        Path runPath(UUID id) {
            return area.root().resolve("runs").resolve(id.toString());
        }

        @Override public void close() throws IOException { lease.close(); }
    }
}
