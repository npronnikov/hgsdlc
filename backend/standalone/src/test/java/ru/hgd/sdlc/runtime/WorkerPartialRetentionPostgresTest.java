package ru.hgd.sdlc.runtime;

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
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.DockerClientFactory;
import ru.hgd.sdlc.application.execution.port.out.RunChangeRecorder;
import ru.hgd.sdlc.adapters.persistence.execution.OwnedWorkspaceRetentionStoreImpl;
import ru.hgd.sdlc.adapters.persistence.execution.WorkerRegistryRepositoryImpl;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;
import org.springframework.mock.env.MockEnvironment;
import ru.hgd.sdlc.adapters.plugin.shared.LaunchTicket;
import ru.hgd.sdlc.adapters.plugin.shared.LaunchTicketStore;
import ru.hgd.sdlc.adapters.plugin.shared.ManagedProcessController;
import ru.hgd.sdlc.adapters.plugin.shared.OwnedRunWorkspaceRetentionArea;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerWorkspaceLease;
import ru.hgd.sdlc.application.execution.port.out.OwnedWorkspaceRetentionArea;
import ru.hgd.sdlc.application.execution.port.out.OwnedWorkspaceRetentionStore;
import ru.hgd.sdlc.application.execution.port.out.RunWorkspaceCleanupLogRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.service.OwnedRunWorkspaceRetention;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.settings.WorkspaceRetentionSettings;
import ru.hgd.sdlc.application.shared.port.out.DiskSpacePort;
import ru.hgd.sdlc.bootstrap.WorkerSchemaTestDatabase;
import ru.hgd.sdlc.domain.execution.RunWorkspaceCleanupLogEntity;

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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@EnabledOnOs(OS.LINUX)
class WorkerPartialRetentionPostgresTest {
    private static PostgreSQLContainer<?> database;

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
        registry = new WorkerRegistryRepositoryImpl(new NamedParameterJdbcTemplate(source),
                org.mockito.Mockito.mock(WorkerSettingQueries.class),
                new MockEnvironment().withProperty("hgsdlc.scheduler.legacy-timers", "false"));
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
            var healthy = run(first, "COMPLETED", 11);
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
                        public long deleteContents(BooleanSupplier permit) throws IOException {
                            if (id.equals(run) && failed.compareAndSet(false, true)) {
                                assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
                                assertThat(clearedAt(id)).isNotNull();
                                Files.delete(first.runPath(id).resolve("payload"));
                                throw new IOException("injected partial deletion");
                            }
                            return directory.deleteContents(permit);
                        }
                    });
                }
            };
            var retention = retention(first, faulty, 0, path -> new DiskSpacePort.DiskSpace(0, 0));
            assertThat(retention.cleanup("test", false).deletedRunCount()).isEqualTo(1);
            assertThat(clearedAt(healthy)).isNotNull();
            assertThat(first.runPath(healthy).resolve("payload")).doesNotExist();
            assertThat(first.runPath(healthy).resolve(".hgsdlc/checkpoint")).exists();
            assertThat(cleanupLogCount(healthy)).isEqualTo(1);
            assertThat(cleanupLogCount(run)).isZero();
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
    void ageUsesSeparateCutoffsAndLatestActivity() throws Exception {
        try (var worker = worker(volume("age-cutoffs"))) {
            var terminal = run(worker, "COMPLETED", 4);
            var fresh = run(worker, "COMPLETED", 1);
            var inactive = run(worker, "WAITING_GATE", 11);
            var recent = run(worker, "WAITING_GATE", 9);
            var withRecentAudit = run(worker, "FAILED", 4);
            Files.writeString(worker.runPath(terminal).resolve("payload"), "x".repeat(100));
            Files.writeString(worker.runPath(inactive).resolve("payload"), "old active");
            jdbc.update("""
                    INSERT INTO audit_events(id,run_id,sequence_no,event_type,event_time,actor_type,actor_id)
                    VALUES (?,?,1,'run_status_changed',?,'SYSTEM','runtime')
                    """, UUID.randomUUID(), withRecentAudit, now.minusDays(2));

            var retention = retention(worker, worker.area(), 0, path -> {
                throw new AssertionError("Age-only retention must not probe disk");
            }, 3, 10);
            var result = retention.cleanup("admin", false);
            assertThat(result.deletedRunCount()).isEqualTo(2);
            assertThat(result.bytesFreed()).isEqualTo(110L);
            assertCleaned(worker, terminal, "COMPLETED", "AGE", 100, "admin");
            assertCleaned(worker, inactive, "WAITING_GATE", "AGE", 10, "admin");
            for (UUID retained : List.of(fresh, recent, withRecentAudit)) {
                assertThat(worker.runPath(retained).resolve("payload")).exists();
                assertThat(clearedAt(retained)).isNull();
                assertThat(cleanupLogCount(retained)).isZero();
            }
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void rechecksStatusAfterCandidateSelection(boolean lowSpace) throws Exception {
        try (var worker = worker(volume("recheck"))) {
            var promoted = run(worker, lowSpace ? "FAILED" : "WAITING_GATE", lowSpace ? 1 : 11);
            var queued = lowSpace ? run(worker, "FAILED", 1) : null;
            var healthy = run(worker, lowSpace ? "COMPLETED" : "WAITING_GATE", lowSpace ? 1 : 12);
            var area = new OwnedWorkspaceRetentionArea() {
                @Override public Path root() { return worker.area().root(); }
                @Override public boolean mounted() { return worker.area().mounted(); }
                @Override public boolean noNativeWriters(UUID id) throws IOException {
                    return worker.area().noNativeWriters(id);
                }
                @Override public Optional<RunDirectory> openRun(UUID id) throws IOException {
                    var directory = worker.area().openRun(id);
                    if (id.equals(promoted)) jdbc.update("UPDATE runs SET status='RUNNING' WHERE id=?", id);
                    if (id.equals(queued)) jdbc.update("UPDATE runs SET status='QUEUED' WHERE id=?", id);
                    return directory;
                }
            };
            var retention = retention(worker, area, lowSpace ? 1 : 0,
                    path -> new DiskSpacePort.DiskSpace(0, 100000), 3, 10);

            assertThat(retention.cleanup("admin", lowSpace).deletedRunCount()).isOne();
            assertThat(worker.runPath(promoted).resolve("payload")).exists();
            assertThat(clearedAt(promoted)).isNull();
            assertThat(cleanupLogCount(promoted)).isZero();
            if (queued != null) {
                assertThat(worker.runPath(queued).resolve("payload")).exists();
                assertThat(clearedAt(queued)).isNull();
                assertThat(cleanupLogCount(queued)).isZero();
            }
            assertCleaned(worker, healthy, lowSpace ? "COMPLETED" : "WAITING_GATE",
                    lowSpace ? "LOW_SPACE" : "AGE", 10, "admin");
        }
    }

    @Test
    void refusesWrongStoredRunPath() throws Exception {
        try (var worker = worker(volume("wrong-path"))) {
            var run = run(worker, "COMPLETED", 10);
            var victim = Files.createDirectories(worker.area().root().resolve("runs/not-the-run"));
            var marker = Files.writeString(victim.resolve("payload"), "victim");
            jdbc.update("UPDATE runs SET workspace_root=? WHERE id=?", victim.toString(), run);

            var retention = retention(worker, worker.area(), 0, path -> new DiskSpacePort.DiskSpace(0, 0));
            assertThat(retention.cleanup("admin", false).deletedRunCount()).isZero();
            assertThat(marker).hasContent("victim");
            assertThat(worker.runPath(run).resolve("payload")).exists();
            assertThat(clearedAt(run)).isNull();
            assertThat(cleanupLogCount(run)).isZero();
        }
    }

    @Test
    void lowSpaceCleansOldestEligibleRunFirst() throws Exception {
        try (var worker = worker(volume("low-space-order"))) {
            var oldest = run(worker, "COMPLETED", 2);
            var running = run(worker, "RUNNING", 2);
            var newest = run(worker, "COMPLETED", 1);
            var probe = new AtomicInteger();
            var retention = retention(worker, worker.area(), 1, path ->
                    new DiskSpacePort.DiskSpace(probe.incrementAndGet() <= 2 ? 0 : 2L * 1024 * 1024 * 1024,
                            4L * 1024 * 1024 * 1024));

            var first = retention.cleanup("admin", true);
            assertThat(first.deletedRunCount()).isOne();
            assertThat(first.bytesFreed()).isEqualTo(10);
            assertCleaned(worker, oldest, "COMPLETED", "LOW_SPACE", 10, "admin");
            assertThat(worker.runPath(newest).resolve("payload")).exists();
            assertThat(clearedAt(newest)).isNull();
            assertThat(cleanupLogCount(newest)).isZero();
            assertThat(worker.runPath(running).resolve("payload")).exists();

            probe.set(0);
            assertThat(retention.cleanup("admin", true).deletedRunCount()).isOne();
            assertCleaned(worker, newest, "COMPLETED", "LOW_SPACE", 10, "admin");
            assertThat(worker.runPath(running).resolve("payload")).exists();
            assertThat(clearedAt(running)).isNull();
            assertThat(cleanupLogCount(running)).isZero();
        }
    }

    @Test
    void zeroDiskMinimumKeepsFreshRunWithoutDiskProbe() throws Exception {
        try (var worker = worker(volume("no-low-space"))) {
            var run = run(worker, "COMPLETED", 1);
            var retention = retention(worker, worker.area(), 0, path -> {
                throw new AssertionError("Zero disk minimum disables disk pressure checks");
            });
            var result = retention.cleanup("admin", false);
            assertThat(result.deletedRunCount()).isZero();
            assertThat(result.bytesFreed()).isZero();
            assertThat(worker.runPath(run).resolve("payload")).exists();
            assertThat(clearedAt(run)).isNull();
            assertThat(cleanupLogCount(run)).isZero();
        }
    }

    @Test
    void agePreservesUnresolvedFailureSnapshotAndPushedRepositoryResult() throws Exception {
        try (var worker = worker(volume("snapshot-age"))) {
            var run = run(worker, "FAILED", 10);
            var healthy = run(worker, "COMPLETED", 10);
            String localSha = "a".repeat(40);
            String pushedSha = "b".repeat(40);
            String states = """
                    {"main":{"status":"FAILED","snapshot_sha":"%s","push_status":"FAILED","error_code":"FAILURE_SNAPSHOT_PUSH_FAILED"},
                     "other":{"status":"PUSHED","snapshot_sha":"%s","remote_sha":"%s","push_status":"PUSHED","error_code":null}}
                    """.formatted(localSha, pushedSha, pushedSha);
            UUID operation = insertUnresolvedSnapshot(run, states);

            var retention = retention(worker, worker.area(), 0, path -> new DiskSpacePort.DiskSpace(0, 0));

            assertThat(retention.cleanup("admin", false).deletedRunCount()).isOne();
            assertCleaned(worker, healthy, "COMPLETED", "AGE", 10, "admin");
            assertUnresolvedSnapshotUnchanged(worker, run, operation, states);
        }
    }

    @Test
    void lowSpacePreservesUnresolvedFailureSnapshotAndRunningRun() throws Exception {
        try (var worker = worker(volume("snapshot-low-space"))) {
            var run = run(worker, "FAILED", 1);
            var running = run(worker, "RUNNING", 1);
            var healthy = run(worker, "COMPLETED", 1);
            String states = """
                    {"main":{"status":"CAPTURING","source_head_sha":null,"snapshot_sha":null,"remote_sha":null,"push_status":null,"error_code":null}}
                    """;
            UUID operation = insertUnresolvedSnapshot(run, states);
            String pinnedSha = "c".repeat(40);
            var pin = worker.runPath(run).resolve("main/.git/refs/hgdlc/failure-snapshots").resolve(operation.toString());
            Files.createDirectories(pin.getParent());
            Files.writeString(pin, pinnedSha);

            var retention = retention(worker, worker.area(), 1, path -> new DiskSpacePort.DiskSpace(0, 100000));

            assertThat(retention.cleanup("admin", true).deletedRunCount()).isOne();
            assertCleaned(worker, healthy, "COMPLETED", "LOW_SPACE", 10, "admin");
            assertUnresolvedSnapshotUnchanged(worker, run, operation, states);
            assertThat(pin).hasContent(pinnedSha);
            assertThat(worker.runPath(running).resolve("payload")).exists();
            assertThat(clearedAt(running)).isNull();
            assertThat(cleanupLogCount(running)).isZero();
        }
    }

    @Test
    void overlappingRetentionPassReturnsSkippedWithoutRescanning() throws Exception {
        try (var worker = worker(volume("single-pass"))) {
            var store = mock(OwnedWorkspaceRetentionStore.class);
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            String owner = worker.session().identity().workerId();
            when(store.findCandidates(owner)).thenAnswer(invocation -> {
                entered.countDown();
                assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
                return List.of();
            });
            var retention = retention(worker, worker.area(), 0, path -> new DiskSpacePort.DiskSpace(0, 0), 7, 7, store);
            try (var executor = Executors.newSingleThreadExecutor()) {
                var first = executor.submit(() -> retention.cleanup("admin", false));
                try {
                    assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
                    var second = retention.cleanup("admin", false);
                    assertThat(second.skipped()).isTrue();
                    assertThat(second.deletedRunCount()).isZero();
                    assertThat(second.bytesFreed()).isZero();
                    verify(store).findCandidates(owner);
                } finally {
                    release.countDown();
                }
                assertThat(first.get(10, TimeUnit.SECONDS).deletedRunCount()).isZero();
            }
        }
    }

    private UUID insertUnresolvedSnapshot(UUID run, String states) {
        UUID operation = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO failure_snapshot_operations(id,run_id,request_key,branch_name,requested_by,status,
                    repository_states_json,has_unresolved_local_snapshot,created_at,updated_at)
                VALUES (?,?,?,'snapshot','operator','FAILED',?,true,now(),now())
                """, operation, run, operation.toString(), states);
        return operation;
    }

    private void assertUnresolvedSnapshotUnchanged(Worker worker, UUID run, UUID operation, String states) {
        assertThat(worker.runPath(run).resolve("payload")).exists();
        assertThat(clearedAt(run)).isNull();
        assertThat(cleanupLogCount(run)).isZero();
        var record = jdbc.queryForMap("SELECT has_unresolved_local_snapshot,status,repository_states_json FROM failure_snapshot_operations WHERE id=?", operation);
        assertThat(record.get("has_unresolved_local_snapshot")).isEqualTo(true);
        assertThat(record.get("status")).isEqualTo("FAILED");
        assertThat(record.get("repository_states_json")).isEqualTo(states);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM audit_events WHERE run_id=? AND event_type='failure_snapshot_local_discarded'
                """, Integer.class, run)).isZero();
    }

    private int cleanupLogCount(UUID run) {
        return jdbc.queryForObject("SELECT count(*) FROM run_workspace_cleanup_log WHERE run_id=?", Integer.class, run);
    }

    private void assertCleaned(Worker worker, UUID run, String status, String reason, long bytes, String actor) {
        assertThat(worker.runPath(run).resolve("payload")).doesNotExist();
        assertThat(worker.runPath(run).resolve(".hgsdlc/checkpoint")).hasContent("keep");
        assertThat(clearedAt(run)).isNotNull();
        assertThat(cleanupLogCount(run)).isOne();
        var log = jdbc.queryForMap("""
                SELECT run_status,reason,size_bytes,triggered_by FROM run_workspace_cleanup_log WHERE run_id=?
                """, run);
        assertThat(log.get("run_status")).isEqualTo(status);
        assertThat(log.get("reason")).isEqualTo(reason);
        assertThat(log.get("size_bytes")).isEqualTo(bytes);
        assertThat(log.get("triggered_by")).isEqualTo(actor);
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
            return new Worker(session, lease, new OwnedRunWorkspaceRetentionArea(root, lease, processes),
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
        return retention(worker, area, diskMinimum, disk, 7, 7);
    }

    private OwnedRunWorkspaceRetention retention(Worker worker, OwnedWorkspaceRetentionArea area, int diskMinimum,
            DiskSpacePort disk, int terminalDays, int activeDays) {
        return retention(worker, area, diskMinimum, disk, terminalDays, activeDays,
                new OwnedWorkspaceRetentionStoreImpl(jdbc, mock(RunChangeRecorder.class)));
    }

    private OwnedRunWorkspaceRetention retention(Worker worker, OwnedWorkspaceRetentionArea area, int diskMinimum,
            DiskSpacePort disk, int terminalDays, int activeDays, OwnedWorkspaceRetentionStore store) {
        var settings = mock(WorkspaceRetentionSettings.class);
        when(settings.getDiskMinFreeGb()).thenReturn(diskMinimum);
        when(settings.getWorkspaceRetentionDaysActive()).thenReturn(activeDays);
        when(settings.getWorkspaceRetentionDaysTerminal()).thenReturn(terminalDays);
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
            return entries;
        });
        return new OwnedRunWorkspaceRetention(worker.session(), registry, worker.activities(),
                store, area, settings, disk, () -> now.toInstant().truncatedTo(ChronoUnit.SECONDS), logs, transactions);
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
