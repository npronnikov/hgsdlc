package ru.hgd.sdlc.runtime.application.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.ActiveProfiles;
import ru.hgd.sdlc.application.execution.command.CleanupWorkspacesCommand;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.FailureSnapshotRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.port.out.RunCleanupCandidate;
import ru.hgd.sdlc.application.execution.port.out.RunWorkspaceCleanupLogRepository;
import ru.hgd.sdlc.application.execution.result.CleanupWorkspaceResult;
import ru.hgd.sdlc.application.execution.service.RunWorkspaceCleanupService;
import ru.hgd.sdlc.application.execution.service.FailureSnapshotTxService;
import ru.hgd.sdlc.application.execution.service.FailureSnapshotService;
import ru.hgd.sdlc.application.execution.support.FailureSnapshotGitService;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.RunWorkflowLockService;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.DiskSpacePort;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.AuditEventEntity;
import ru.hgd.sdlc.domain.execution.FailureSnapshotOperationEntity;
import ru.hgd.sdlc.domain.execution.FailureSnapshotStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.execution.RunWorkspaceCleanupLogEntity;
import ru.hgd.sdlc.domain.execution.WorkspaceCleanupReason;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(RunWorkspaceCleanupServiceTest.FakeDiskSpaceConfig.class)
class RunWorkspaceCleanupServiceTest extends RuntimeIntegrationTestBase {

    private static final FakeDiskSpace FAKE_DISK_SPACE = new FakeDiskSpace();

    @Autowired
    private RunWorkspaceCleanupService cleanupService;

    @Autowired
    private RunWorkspaceCleanupLogRepository cleanupLogRepository;

    @Autowired
    private FailureSnapshotRepository snapshotRepository;

    @Autowired
    private FailureSnapshotService snapshotService;

    @Autowired
    private RunRepositoryRepository repositoryBindings;

    @Autowired
    private FailureSnapshotTxService snapshotTransactions;

    @Autowired
    private FailureSnapshotGitService snapshotGit;

    @Autowired
    private JsonPayloads json;

    @Autowired
    private SystemSettingStore systemSettingStore;

    @Autowired
    private RunWorkspacePaths runWorkspacePaths;

    @Autowired
    private WorkspacePort workspacePort;

    @Autowired
    private ClockPort clockPort;

    private Project project;
    private Path workspaceRoot;

    @TestConfiguration
    static class FakeDiskSpaceConfig {
        @Bean
        @Primary
        public DiskSpacePort fakeDiskSpacePort() {
            return FAKE_DISK_SPACE;
        }
    }

    static final class FakeDiskSpace implements DiskSpacePort {
        private final ConcurrentLinkedQueue<Long> usableValues = new ConcurrentLinkedQueue<>();

        void enqueueUsable(long... values) {
            usableValues.clear();
            for (long value : values) {
                usableValues.add(value);
            }
        }

        @Override
        public DiskSpace of(Path root) {
            Long usable = usableValues.poll();
            return new DiskSpace(usable == null ? Long.MAX_VALUE : usable, Long.MAX_VALUE);
        }
    }

    @BeforeEach
    void setUp() {
        resetRuntimeData();
        workspaceRoot = tempDir.resolve("workspace");
        settingsService.updateWorkspaceRoot(workspaceRoot.toAbsolutePath().toString(), "test");
        FAKE_DISK_SPACE.enqueueUsable(Long.MAX_VALUE);
        project = createProject("https://example.com/cleanup-repo.git");
    }

    @Test
    void ageCleansOldTerminalRunAndKeepsFreshRunAndHgsdlc() throws Exception {
        RunEntity oldRun = persistRun(RunStatus.COMPLETED, Instant.now().minus(4, ChronoUnit.DAYS));
        RunEntity freshRun = persistRun(RunStatus.COMPLETED, Instant.now().minus(1, ChronoUnit.HOURS));
        Path oldRoot = materializeWorkspace(oldRun, "x".repeat(100));
        Path freshRoot = materializeWorkspace(freshRun, "fresh content");

        CleanupWorkspaceResult result = cleanupService.cleanupWorkspaces(new CleanupWorkspacesCommand("admin"));

        assertEquals(1, result.deletedRunCount());
        assertEquals(100L, result.bytesFreed());
        assertFalse(Files.exists(oldRoot.resolve("main")));
        assertTrue(Files.exists(oldRoot.resolve(".hgsdlc").resolve("logs").resolve("agent.log")));
        assertEquals("platform-log", Files.readString(oldRoot.resolve(".hgsdlc").resolve("logs").resolve("agent.log")));
        assertTrue(Files.exists(freshRoot.resolve("main").resolve("README.md")));

        List<RunWorkspaceCleanupLogEntity> logRows = cleanupLogRepository.findTop100ByOrderByCleanedAtDescIdDesc();
        assertEquals(1, logRows.size());
        RunWorkspaceCleanupLogEntity row = logRows.get(0);
        assertEquals(oldRun.getId(), row.getRunId());
        assertEquals(RunStatus.COMPLETED, row.getRunStatus());
        assertEquals(WorkspaceCleanupReason.AGE, row.getReason());
        assertEquals(100L, row.getSizeBytes());
        assertEquals("admin", row.getTriggeredBy());
    }

    @Test
    void ageUsesActiveRetentionAndAuditEventActivity() throws Exception {
        RunEntity oldActiveRun = persistRun(RunStatus.WAITING_GATE, Instant.now().minus(11, ChronoUnit.DAYS));
        RunEntity recentActiveRun = persistRun(RunStatus.WAITING_GATE, Instant.now().minus(9, ChronoUnit.DAYS));
        RunEntity terminalRunWithRecentAudit = persistRun(RunStatus.FAILED, Instant.now().minus(4, ChronoUnit.DAYS));
        persistAuditEvent(terminalRunWithRecentAudit.getId(), Instant.now().minus(2, ChronoUnit.DAYS));
        materializeWorkspace(oldActiveRun, "old active");
        Path recentActiveRoot = materializeWorkspace(recentActiveRun, "recent active");
        Path terminalWithAuditRoot = materializeWorkspace(terminalRunWithRecentAudit, "terminal with audit");

        CleanupWorkspaceResult result = cleanupService.cleanupWorkspaces(new CleanupWorkspacesCommand("admin"));

        assertEquals(1, result.deletedRunCount());
        List<RunWorkspaceCleanupLogEntity> logRows = cleanupLogRepository.findTop100ByOrderByCleanedAtDescIdDesc();
        assertEquals(1, logRows.size());
        assertEquals(oldActiveRun.getId(), logRows.get(0).getRunId());
        assertEquals(WorkspaceCleanupReason.AGE, logRows.get(0).getReason());
        assertTrue(Files.exists(recentActiveRoot.resolve("main").resolve("README.md")));
        assertTrue(Files.exists(terminalWithAuditRoot.resolve("main").resolve("README.md")));
    }

    @Test
    void ageRechecksRunStatusBeforeDeletion() throws Exception {
        RunEntity promotedRun = persistRun(RunStatus.WAITING_GATE, Instant.now().minus(11, ChronoUnit.DAYS));
        RunEntity staleRun = persistRun(RunStatus.WAITING_GATE, Instant.now().minus(12, ChronoUnit.DAYS));
        Path promotedRoot = materializeWorkspace(promotedRun, "promoted");
        Path staleRoot = materializeWorkspace(staleRun, "stale");
        ExecutionRunRepository staleRepository = Mockito.mock(ExecutionRunRepository.class);
        Mockito.when(staleRepository.findAllCleanupCandidates()).thenReturn(List.of(
                cleanupCandidate(promotedRun),
                cleanupCandidate(staleRun)
        ));
        Mockito.when(staleRepository.findStatusById(promotedRun.getId())).thenReturn(Optional.of(RunStatus.RUNNING));
        Mockito.when(staleRepository.findStatusById(staleRun.getId())).thenReturn(Optional.of(RunStatus.WAITING_GATE));
        Mockito.when(staleRepository.markCleared(Mockito.eq(staleRun.getId()), Mockito.any()))
                .thenReturn(true);
        RunWorkspaceCleanupService staleService = new RunWorkspaceCleanupService(
                staleRepository,
                auditEventRepository,
                cleanupLogRepository,
                systemSettingStore,
                runWorkspacePaths,
                workspacePort,
                clockPort,
                FAKE_DISK_SPACE,
                new RunWorkflowLockService(), snapshotRepository, repositoryBindings,
                snapshotTransactions, snapshotGit, json
        );

        CleanupWorkspaceResult result = staleService.cleanupWorkspaces(new CleanupWorkspacesCommand("admin"));

        assertEquals(1, result.deletedRunCount());
        assertTrue(Files.exists(promotedRoot.resolve("main").resolve("README.md")));
        assertFalse(Files.exists(staleRoot.resolve("main")));
        List<RunWorkspaceCleanupLogEntity> logRows = cleanupLogRepository.findTop100ByOrderByCleanedAtDescIdDesc();
        assertEquals(1, logRows.size());
        assertEquals(staleRun.getId(), logRows.get(0).getRunId());
    }

    @Test
    void ageSkipsRunRootWithForeignLastSegment() throws Exception {
        RunEntity oldRun = persistRun(RunStatus.COMPLETED, Instant.now().minus(4, ChronoUnit.DAYS));
        Path victimRoot = workspaceRoot.resolve("not-a-run-id");
        Files.createDirectories(victimRoot.resolve("main"));
        Files.writeString(victimRoot.resolve("main").resolve("README.md"), "victim", StandardCharsets.UTF_8);
        RunCleanupCandidate lyingCandidate = new RunCleanupCandidate(
                oldRun.getId(),
                oldRun.getStatus(),
                oldRun.getCreatedAt(),
                oldRun.getQueuedAt(),
                oldRun.getStartedAt(),
                oldRun.getFinishedAt(),
                victimRoot.toString()
        );
        ExecutionRunRepository lyingRepository = Mockito.mock(ExecutionRunRepository.class);
        Mockito.when(lyingRepository.findAllCleanupCandidates()).thenReturn(List.of(lyingCandidate));
        RunWorkspaceCleanupService service = new RunWorkspaceCleanupService(
                lyingRepository,
                auditEventRepository,
                cleanupLogRepository,
                systemSettingStore,
                runWorkspacePaths,
                workspacePort,
                clockPort,
                FAKE_DISK_SPACE,
                new RunWorkflowLockService(), snapshotRepository, repositoryBindings,
                snapshotTransactions, snapshotGit, json
        );

        CleanupWorkspaceResult result = service.cleanupWorkspaces(new CleanupWorkspacesCommand("admin"));

        assertEquals(0, result.deletedRunCount());
        assertTrue(Files.exists(victimRoot.resolve("main").resolve("README.md")));
        assertTrue(cleanupLogRepository.findTop100ByOrderByCleanedAtDescIdDesc().isEmpty());
    }

    @Test
    void deletionFailureSkipsRunButCleansOthers() throws Exception {
        RunEntity failingRun = persistRun(RunStatus.COMPLETED, Instant.now().minus(4, ChronoUnit.DAYS));
        RunEntity healthyRun = persistRun(RunStatus.COMPLETED, Instant.now().minus(5, ChronoUnit.DAYS));
        Path failingRoot = materializeWorkspace(failingRun, "failing");
        Path healthyRoot = materializeWorkspace(healthyRun, "healthy");
        WorkspacePort flakyPort = Mockito.spy(workspacePort);
        Mockito.doThrow(new java.io.IOException("simulated disk failure"))
                .when(flakyPort).deleteIfExists(failingRoot.resolve("main").resolve("README.md"));
        RunWorkspaceCleanupService service = new RunWorkspaceCleanupService(
                runRepository,
                auditEventRepository,
                cleanupLogRepository,
                systemSettingStore,
                runWorkspacePaths,
                flakyPort,
                clockPort,
                FAKE_DISK_SPACE,
                new RunWorkflowLockService(), snapshotRepository, repositoryBindings,
                snapshotTransactions, snapshotGit, json
        );

        CleanupWorkspaceResult result = service.cleanupWorkspaces(new CleanupWorkspacesCommand("admin"));

        assertEquals(1, result.deletedRunCount());
        assertTrue(Files.exists(failingRoot.resolve("main").resolve("README.md")));
        assertFalse(Files.exists(healthyRoot.resolve("main")));
        assertTrue(Files.exists(healthyRoot.resolve(".hgsdlc").resolve("logs").resolve("agent.log")));
        List<RunWorkspaceCleanupLogEntity> logRows = cleanupLogRepository.findTop100ByOrderByCleanedAtDescIdDesc();
        assertEquals(1, logRows.size());
        assertEquals(healthyRun.getId(), logRows.get(0).getRunId());
    }

    @Test
    void deletionFailureStillMarksRunCleared() throws Exception {
        RunEntity failingRun = persistRun(RunStatus.FAILED, Instant.now().minus(4, ChronoUnit.DAYS));
        FailureSnapshotOperationEntity operation = snapshotOperation(failingRun, """
                {"main":{"status":"FAILED","source_head_sha":null,"snapshot_sha":"%s","remote_sha":null,"push_status":"FAILED","error_code":"FAILURE_SNAPSHOT_PUSH_FAILED"}}
                """.formatted("e".repeat(40)));
        Path failingRoot = materializeWorkspace(failingRun, "failing");
        WorkspacePort flakyPort = Mockito.spy(workspacePort);
        Mockito.doThrow(new java.io.IOException("simulated disk failure"))
                .when(flakyPort).deleteIfExists(failingRoot.resolve("main").resolve("README.md"));
        RunWorkspaceCleanupService service = new RunWorkspaceCleanupService(
                runRepository,
                auditEventRepository,
                cleanupLogRepository,
                systemSettingStore,
                runWorkspacePaths,
                flakyPort,
                clockPort,
                FAKE_DISK_SPACE,
                new RunWorkflowLockService(), snapshotRepository, repositoryBindings,
                snapshotTransactions, snapshotGit, json
        );

        CleanupWorkspaceResult result = service.cleanupWorkspaces(new CleanupWorkspacesCommand("admin"));

        assertEquals(0, result.deletedRunCount());
        assertTrue(Files.exists(failingRoot.resolve("main").resolve("README.md")));
        assertNotNull(runRepository.findById(failingRun.getId()).orElseThrow().getClearedAt());
        FailureSnapshotOperationEntity discarded = snapshotRepository.findByIdAndRunId(operation.getId(), failingRun.getId()).orElseThrow();
        assertFalse(discarded.isHasUnresolvedLocalSnapshot());
        assertEquals("LOCAL_SNAPSHOT_EXPIRED", ((java.util.Map<?, ?>) json.parseMap(discarded.getRepositoryStatesJson()).get("main")).get("error_code"));
        assertTrue(cleanupLogRepository.findTop100ByOrderByCleanedAtDescIdDesc().isEmpty());
    }

    @Test
    void lowSpaceCleansOldestFirstAndSkipsRunning() throws Exception {
        setSetting("runtime.disk_min_free_gb", "1");
        RunEntity oldestRun = persistRun(RunStatus.COMPLETED, Instant.now().minus(2, ChronoUnit.HOURS));
        RunEntity runningRun = persistRun(RunStatus.RUNNING, Instant.now().minus(90, ChronoUnit.MINUTES));
        RunEntity newestRun = persistRun(RunStatus.COMPLETED, Instant.now().minus(30, ChronoUnit.MINUTES));
        Path oldestRoot = materializeWorkspace(oldestRun, "oldest");
        Path runningRoot = materializeWorkspace(runningRun, "running");
        Path newestRoot = materializeWorkspace(newestRun, "newest");
        FAKE_DISK_SPACE.enqueueUsable(0L, 0L, 0L, 0L);

        CleanupWorkspaceResult result = cleanupService.cleanupWorkspaces(new CleanupWorkspacesCommand("admin"));

        assertEquals(2, result.deletedRunCount());
        assertFalse(Files.exists(oldestRoot.resolve("main")));
        assertTrue(Files.exists(oldestRoot.resolve(".hgsdlc").resolve("logs").resolve("agent.log")));
        assertTrue(Files.exists(runningRoot.resolve("main").resolve("README.md")));
        assertFalse(Files.exists(newestRoot.resolve("main")));
        assertTrue(Files.exists(newestRoot.resolve(".hgsdlc").resolve("logs").resolve("agent.log")));
        List<RunWorkspaceCleanupLogEntity> logRows = cleanupLogRepository.findTop100ByOrderByCleanedAtDescIdDesc();
        assertEquals(2, logRows.size());
        assertTrue(logRows.stream().allMatch(row -> row.getReason() == WorkspaceCleanupReason.LOW_SPACE));
        assertEquals(
                Set.of(oldestRun.getId(), newestRun.getId()),
                logRows.stream().map(RunWorkspaceCleanupLogEntity::getRunId).collect(Collectors.toSet())
        );
    }

    @Test
    void lowSpaceRechecksRunStatusBeforeDeletion() throws Exception {
        setSetting("runtime.disk_min_free_gb", "1");
        RunEntity promotedRun = persistRun(RunStatus.WAITING_GATE, Instant.now().minus(3, ChronoUnit.HOURS));
        RunEntity queuedRun = persistRun(RunStatus.WAITING_GATE, Instant.now().minus(2, ChronoUnit.HOURS));
        RunEntity terminalRun = persistRun(RunStatus.COMPLETED, Instant.now().minus(1, ChronoUnit.HOURS));
        Path promotedRoot = materializeWorkspace(promotedRun, "promoted");
        Path queuedRoot = materializeWorkspace(queuedRun, "queued");
        Path terminalRoot = materializeWorkspace(terminalRun, "terminal");
        ExecutionRunRepository staleRepository = Mockito.mock(ExecutionRunRepository.class);
        Mockito.when(staleRepository.findAllCleanupCandidates()).thenReturn(List.of(
                cleanupCandidate(promotedRun),
                cleanupCandidate(queuedRun),
                cleanupCandidate(terminalRun)
        ));
        Mockito.when(staleRepository.findStatusById(promotedRun.getId())).thenReturn(Optional.of(RunStatus.RUNNING));
        Mockito.when(staleRepository.findStatusById(queuedRun.getId())).thenReturn(Optional.of(RunStatus.QUEUED));
        Mockito.when(staleRepository.findStatusById(terminalRun.getId())).thenReturn(Optional.of(RunStatus.COMPLETED));
        Mockito.when(staleRepository.markCleared(Mockito.eq(terminalRun.getId()), Mockito.any()))
                .thenReturn(true);
        FAKE_DISK_SPACE.enqueueUsable(0L, 0L, 0L, 0L);
        RunWorkspaceCleanupService staleService = new RunWorkspaceCleanupService(
                staleRepository,
                auditEventRepository,
                cleanupLogRepository,
                systemSettingStore,
                runWorkspacePaths,
                workspacePort,
                clockPort,
                FAKE_DISK_SPACE,
                new RunWorkflowLockService(), snapshotRepository, repositoryBindings,
                snapshotTransactions, snapshotGit, json
        );

        CleanupWorkspaceResult result = staleService.cleanupWorkspaces(new CleanupWorkspacesCommand("admin"));

        assertEquals(1, result.deletedRunCount());
        assertTrue(Files.exists(promotedRoot.resolve("main").resolve("README.md")));
        assertTrue(Files.exists(queuedRoot.resolve("main").resolve("README.md")));
        assertFalse(Files.exists(terminalRoot.resolve("main")));
        assertTrue(Files.exists(terminalRoot.resolve(".hgsdlc").resolve("logs").resolve("agent.log")));
    }

    @Test
    void lowSpaceDisabledWhenMinFreeGbIsZero() throws Exception {
        setSetting("runtime.disk_min_free_gb", "0");
        RunEntity run = persistRun(RunStatus.COMPLETED, Instant.now().minus(1, ChronoUnit.HOURS));
        Path runRoot = materializeWorkspace(run, "kept");
        FAKE_DISK_SPACE.enqueueUsable(0L);

        CleanupWorkspaceResult result = cleanupService.cleanupWorkspaces(new CleanupWorkspacesCommand("admin"));

        assertEquals(0, result.deletedRunCount());
        assertEquals(0L, result.bytesFreed());
        assertTrue(Files.exists(runRoot.resolve("main").resolve("README.md")));
        assertTrue(cleanupLogRepository.findTop100ByOrderByCleanedAtDescIdDesc().isEmpty());
    }

    @Test
    void cleanupMarksClearedAtOnCleanedRunOnly() throws Exception {
        RunEntity oldRun = persistRun(RunStatus.COMPLETED, Instant.now().minus(4, ChronoUnit.DAYS));
        RunEntity freshRun = persistRun(RunStatus.COMPLETED, Instant.now().minus(1, ChronoUnit.HOURS));
        materializeWorkspace(oldRun, "old");
        materializeWorkspace(freshRun, "fresh");

        CleanupWorkspaceResult result = cleanupService.cleanupWorkspaces(new CleanupWorkspacesCommand("admin"));

        assertEquals(1, result.deletedRunCount());
        assertNotNull(runRepository.findById(oldRun.getId()).orElseThrow().getClearedAt());
        assertNull(runRepository.findById(freshRun.getId()).orElseThrow().getClearedAt());
    }

    @Test
    void ageDiscardsUnpushedFailureSnapshotAndRetainsPushedResult() throws Exception {
        RunEntity old = persistRun(RunStatus.FAILED, Instant.now().minus(4, ChronoUnit.DAYS));
        Path root = materializeWorkspace(old, "unpublished failure");
        String localSha = "a".repeat(40);
        String pushedSha = "b".repeat(40);
        FailureSnapshotOperationEntity operation = snapshotOperation(old, """
                {"main":{"status":"FAILED","source_head_sha":null,"snapshot_sha":"%s","remote_sha":null,"push_status":"FAILED","error_code":"FAILURE_SNAPSHOT_PUSH_FAILED"},
                 "other":{"status":"PUSHED","source_head_sha":null,"snapshot_sha":"%s","remote_sha":"%s","push_status":"PUSHED","error_code":null}}
                """.formatted(localSha, pushedSha, pushedSha));

        CleanupWorkspaceResult result = cleanupService.cleanupWorkspaces(new CleanupWorkspacesCommand("admin"));

        assertEquals(1, result.deletedRunCount());
        assertFalse(Files.exists(root.resolve("main")));
        FailureSnapshotOperationEntity updated = snapshotRepository.findByIdAndRunId(operation.getId(), old.getId()).orElseThrow();
        assertFalse(updated.isHasUnresolvedLocalSnapshot());
        assertEquals(FailureSnapshotStatus.PARTIAL, updated.getStatus());
        var states = json.parseMap(updated.getRepositoryStatesJson());
        assertEquals("LOCAL_SNAPSHOT_EXPIRED", ((java.util.Map<?, ?>) states.get("main")).get("error_code"));
        assertEquals(localSha, ((java.util.Map<?, ?>) states.get("main")).get("snapshot_sha"));
        assertEquals("PUSHED", ((java.util.Map<?, ?>) states.get("other")).get("status"));
        assertEquals(1, auditEventRepository.findMaxEventTimeGroupedByRunId().stream()
                .filter(row -> row.runId().equals(old.getId())).count());
        assertEquals(1, jdbcTemplate.queryForObject("SELECT count(*) FROM audit_events WHERE run_id = ? AND event_type = 'failure_snapshot_local_discarded'", Integer.class, old.getId()));
        assertThrows(ConflictException.class, () -> snapshotService.retryPush(old.getId(), operation.getId(), "tester"));
    }

    @Test
    void lowSpaceDiscardsPinnedIncompleteSnapshotWhileRunningWorkspaceStays() throws Exception {
        setSetting("runtime.disk_min_free_gb", "1");
        RunEntity failed = persistRun(RunStatus.FAILED, Instant.now().minus(2, ChronoUnit.HOURS));
        RunEntity running = persistRun(RunStatus.RUNNING, Instant.now().minus(3, ChronoUnit.HOURS));
        Path failedRoot = materializeWorkspace(failed, "failed");
        Path runningRoot = materializeWorkspace(running, "running");
        repositoryBindings.saveAll(List.of(RunRepositoryEntity.builder().id(UUID.randomUUID())
                .runId(failed.getId()).alias("main").repoUrl("file:///unused/repo.git")
                .targetBranch("main").workBranch("main").createdAt(Instant.now()).updatedAt(Instant.now()).build()));
        FailureSnapshotOperationEntity operation = snapshotOperation(failed, """
                {"main":{"status":"CAPTURING","source_head_sha":null,"snapshot_sha":null,"remote_sha":null,"push_status":null,"error_code":null}}
                """);
        String pinnedSha = "c".repeat(40);
        FailureSnapshotGitService pinnedGit = Mockito.mock(FailureSnapshotGitService.class);
        Mockito.when(pinnedGit.findPinnedSnapshotLocally(Mockito.any(), Mockito.any(), Mockito.eq(operation.getId())))
                .thenReturn(Optional.of(new FailureSnapshotGitService.CaptureResult("d".repeat(40), pinnedSha)));
        RunWorkspaceCleanupService service = cleanupServiceWith(pinnedGit);
        FAKE_DISK_SPACE.enqueueUsable(0L, 0L, 0L);

        CleanupWorkspaceResult result = service.cleanupWorkspaces(new CleanupWorkspacesCommand("admin"));

        assertEquals(1, result.deletedRunCount());
        assertFalse(Files.exists(failedRoot.resolve("main")));
        assertTrue(Files.exists(runningRoot.resolve("main").resolve("README.md")));
        FailureSnapshotOperationEntity updated = snapshotRepository.findByIdAndRunId(operation.getId(), failed.getId()).orElseThrow();
        assertFalse(updated.isHasUnresolvedLocalSnapshot());
        var state = (java.util.Map<?, ?>) json.parseMap(updated.getRepositoryStatesJson()).get("main");
        assertEquals(pinnedSha, state.get("snapshot_sha"));
        assertEquals("LOCAL_SNAPSHOT_DISCARDED_LOW_SPACE", state.get("error_code"));
        String payload = jdbcTemplate.queryForObject("SELECT payload_json FROM audit_events WHERE run_id = ? AND event_type = 'failure_snapshot_local_discarded'", String.class, failed.getId());
        assertTrue(payload.contains(pinnedSha));
        assertTrue(payload.contains("LOW_SPACE"));
        assertTrue(payload.contains(operation.getId().toString()));
        assertTrue(payload.contains("main"));
    }

    private FailureSnapshotOperationEntity snapshotOperation(RunEntity run, String states) {
        Instant created = run.getCreatedAt();
        return snapshotRepository.createIfAbsent(FailureSnapshotOperationEntity.builder()
                .id(UUID.randomUUID()).runId(run.getId()).requestKey(UUID.randomUUID().toString())
                .branchName("failure/" + run.getId()).requestedBy("tester")
                .status(FailureSnapshotStatus.FAILED).repositoryStatesJson(states)
                .hasUnresolvedLocalSnapshot(true).createdAt(created).updatedAt(created).build());
    }

    private RunWorkspaceCleanupService cleanupServiceWith(FailureSnapshotGitService git) {
        return new RunWorkspaceCleanupService(runRepository, auditEventRepository, cleanupLogRepository,
                systemSettingStore, runWorkspacePaths, workspacePort, clockPort, FAKE_DISK_SPACE,
                new RunWorkflowLockService(), snapshotRepository, repositoryBindings, snapshotTransactions, git, json);
    }

    @Test
    void prunesCleanupLogOlderThan90Days() {
        UUID staleRunId = UUID.randomUUID();
        UUID freshRunId = UUID.randomUUID();
        cleanupLogRepository.saveAll(List.of(
                logEntry(staleRunId, Instant.now().minus(91, ChronoUnit.DAYS)),
                logEntry(freshRunId, Instant.now().minus(1, ChronoUnit.DAYS))
        ));

        CleanupWorkspaceResult result = cleanupService.cleanupWorkspaces(new CleanupWorkspacesCommand("system"));

        assertEquals(0, result.deletedRunCount());
        List<RunWorkspaceCleanupLogEntity> remaining = cleanupLogRepository.findTop100ByOrderByCleanedAtDescIdDesc();
        assertEquals(1, remaining.size());
        assertEquals(freshRunId, remaining.get(0).getRunId());
    }

    @Test
    void skipsWhenCleanupAlreadyRunning() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutionRunRepository blockingRunRepository = Mockito.mock(ExecutionRunRepository.class);
        Mockito.when(blockingRunRepository.findAllCleanupCandidates()).thenAnswer(invocation -> {
            entered.countDown();
            release.await(10, TimeUnit.SECONDS);
            return List.<RunCleanupCandidate>of();
        });
        SystemSettingStore settingStore = Mockito.mock(SystemSettingStore.class);
        Mockito.when(settingStore.getWorkspaceRoot()).thenReturn("/tmp/workspace");
        ClockPort clockPort = Mockito.mock(ClockPort.class);
        Mockito.when(clockPort.now()).thenReturn(Instant.now());
        RunWorkspaceCleanupService guardedService = new RunWorkspaceCleanupService(
                blockingRunRepository,
                Mockito.mock(ExecutionAuditEventRepository.class),
                Mockito.mock(RunWorkspaceCleanupLogRepository.class),
                settingStore,
                Mockito.mock(RunWorkspacePaths.class),
                Mockito.mock(WorkspacePort.class),
                clockPort,
                FAKE_DISK_SPACE,
                new RunWorkflowLockService(), snapshotRepository, repositoryBindings,
                snapshotTransactions, snapshotGit, json
        );
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<CleanupWorkspaceResult> first = executor.submit(
                    () -> guardedService.cleanupWorkspaces(new CleanupWorkspacesCommand("test")));
            assertTrue(entered.await(10, TimeUnit.SECONDS), "first invocation did not start");
            CleanupWorkspaceResult second = guardedService.cleanupWorkspaces(new CleanupWorkspacesCommand("test"));
            assertEquals(0, second.deletedRunCount());
            assertEquals(0L, second.bytesFreed());
            assertTrue(second.skipped());
            Mockito.verify(blockingRunRepository, Mockito.times(1)).findAllCleanupCandidates();
            release.countDown();
            assertEquals(0, first.get(10, TimeUnit.SECONDS).deletedRunCount());
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

    private RunCleanupCandidate cleanupCandidate(RunEntity run) {
        return new RunCleanupCandidate(
                run.getId(),
                run.getStatus(),
                run.getCreatedAt(),
                run.getQueuedAt(),
                run.getStartedAt(),
                run.getFinishedAt(),
                run.getWorkspaceRoot()
        );
    }

    // Создаёт внутри корня рана каталоги данных агента (RUN_ROOT-скоуп из CodingAgents):
    // .qwen/projects/... и .codex-home/sessions/... — они должны удаляться при зачистке рана.
    private void materializeAgentData(Path runRoot) throws Exception {
        Path qwenProjects = runRoot.resolve(".qwen").resolve("projects");
        Files.createDirectories(qwenProjects);
        Files.writeString(qwenProjects.resolve("session.jsonl"), "qwen-session", StandardCharsets.UTF_8);
        Path codexSessions = runRoot.resolve(".codex-home").resolve("sessions");
        Files.createDirectories(codexSessions);
        Files.writeString(codexSessions.resolve("rollout.jsonl"), "codex-session", StandardCharsets.UTF_8);
    }

    private long agentDataBytes(Path runRoot) throws Exception {
        return Files.size(runRoot.resolve("main").resolve("README.md"))
                + Files.size(runRoot.resolve(".qwen").resolve("projects").resolve("session.jsonl"))
                + Files.size(runRoot.resolve(".codex-home").resolve("sessions").resolve("rollout.jsonl"));
    }

    @Test
    void terminalRunOlderRetention_clearsAgentDataDirs() throws Exception {
        RunEntity oldRun = persistRun(RunStatus.COMPLETED, Instant.now().minus(4, ChronoUnit.DAYS));
        Path root = materializeWorkspace(oldRun, "code");
        materializeAgentData(root);
        assertTrue(Files.exists(root.resolve(".qwen")));
        assertTrue(Files.exists(root.resolve(".codex-home")));

        CleanupWorkspaceResult result = cleanupService.cleanupWorkspaces(new CleanupWorkspacesCommand("admin"));

        assertEquals(1, result.deletedRunCount());
        assertFalse(Files.exists(root.resolve(".qwen")));
        assertFalse(Files.exists(root.resolve(".codex-home")));
        assertFalse(Files.exists(root.resolve("main")));
        assertTrue(Files.exists(root.resolve(".hgsdlc").resolve("logs").resolve("agent.log")));
    }

    @Test
    void missingAgentDirs_cleanupSucceeds() throws Exception {
        RunEntity oldRun = persistRun(RunStatus.COMPLETED, Instant.now().minus(4, ChronoUnit.DAYS));
        Path root = materializeWorkspace(oldRun, "code");

        CleanupWorkspaceResult result = cleanupService.cleanupWorkspaces(new CleanupWorkspacesCommand("admin"));

        assertEquals(1, result.deletedRunCount());
        assertFalse(Files.exists(root.resolve("main")));
        assertTrue(Files.exists(root.resolve(".hgsdlc").resolve("logs").resolve("agent.log")));
    }

    @Test
    void hgsdlcDir_preservedAfterAgentDataCleanup() throws Exception {
        RunEntity oldRun = persistRun(RunStatus.COMPLETED, Instant.now().minus(4, ChronoUnit.DAYS));
        Path root = materializeWorkspace(oldRun, "code");
        materializeAgentData(root);

        cleanupService.cleanupWorkspaces(new CleanupWorkspacesCommand("admin"));

        assertTrue(Files.exists(root.resolve(".hgsdlc").resolve("logs").resolve("agent.log")));
        assertFalse(Files.exists(root.resolve(".qwen")));
    }

    @Test
    void runningRun_agentDataNotTouched() throws Exception {
        RunEntity runningRun = persistRun(RunStatus.RUNNING, Instant.now().minus(11, ChronoUnit.DAYS));
        Path root = materializeWorkspace(runningRun, "live");
        materializeAgentData(root);

        CleanupWorkspaceResult result = cleanupService.cleanupWorkspaces(new CleanupWorkspacesCommand("admin"));

        assertEquals(0, result.deletedRunCount());
        assertTrue(Files.exists(root.resolve(".qwen")));
        assertTrue(Files.exists(root.resolve(".codex-home")));
        assertTrue(Files.exists(root.resolve("main").resolve("README.md")));
    }

    @Test
    void youngRun_agentDataNotTouched() throws Exception {
        RunEntity freshRun = persistRun(RunStatus.COMPLETED, Instant.now().minus(1, ChronoUnit.HOURS));
        Path root = materializeWorkspace(freshRun, "fresh");
        materializeAgentData(root);

        CleanupWorkspaceResult result = cleanupService.cleanupWorkspaces(new CleanupWorkspacesCommand("admin"));

        assertEquals(0, result.deletedRunCount());
        assertTrue(Files.exists(root.resolve(".qwen")));
        assertTrue(Files.exists(root.resolve(".codex-home")));
        assertTrue(Files.exists(root.resolve("main").resolve("README.md")));
    }

    @Test
    void benchmarkRun_agentDataNotTouched() throws Exception {
        RunEntity benchmarkRun = persistRun(RunStatus.COMPLETED, Instant.now().minus(30, ChronoUnit.DAYS), true);
        Path root = materializeWorkspace(benchmarkRun, "bench");
        materializeAgentData(root);

        CleanupWorkspaceResult result = cleanupService.cleanupWorkspaces(new CleanupWorkspacesCommand("admin"));

        assertEquals(0, result.deletedRunCount());
        assertTrue(Files.exists(root.resolve(".qwen")));
        assertTrue(Files.exists(root.resolve(".codex-home")));
        assertTrue(Files.exists(root.resolve("main").resolve("README.md")));
    }

    @Test
    void clearedRun_logSizeIncludesAgentDataBytes() throws Exception {
        RunEntity oldRun = persistRun(RunStatus.COMPLETED, Instant.now().minus(4, ChronoUnit.DAYS));
        Path root = materializeWorkspace(oldRun, "AAAA");
        materializeAgentData(root);
        long expected = agentDataBytes(root);

        CleanupWorkspaceResult result = cleanupService.cleanupWorkspaces(new CleanupWorkspacesCommand("admin"));

        assertEquals(1, result.deletedRunCount());
        assertEquals(expected, result.bytesFreed());
        List<RunWorkspaceCleanupLogEntity> logRows = cleanupLogRepository.findTop100ByOrderByCleanedAtDescIdDesc();
        assertEquals(1, logRows.size());
        assertEquals(expected, logRows.get(0).getSizeBytes());
    }

    @Test
    void lowSpaceRun_agentDataClearedAndBytesCounted() throws Exception {
        setSetting("runtime.disk_min_free_gb", "1");
        RunEntity run = persistRun(RunStatus.COMPLETED, Instant.now().minus(30, ChronoUnit.MINUTES));
        Path root = materializeWorkspace(run, "AAAA");
        materializeAgentData(root);
        long expected = agentDataBytes(root);
        FAKE_DISK_SPACE.enqueueUsable(0L, 0L, 0L, 0L);

        CleanupWorkspaceResult result = cleanupService.cleanupWorkspaces(new CleanupWorkspacesCommand("admin"));

        assertEquals(1, result.deletedRunCount());
        assertFalse(Files.exists(root.resolve(".qwen")));
        assertFalse(Files.exists(root.resolve(".codex-home")));
        assertEquals(expected, result.bytesFreed());
        List<RunWorkspaceCleanupLogEntity> logRows = cleanupLogRepository.findTop100ByOrderByCleanedAtDescIdDesc();
        assertEquals(1, logRows.size());
        assertEquals(WorkspaceCleanupReason.LOW_SPACE, logRows.get(0).getReason());
    }

    private RunEntity persistRun(RunStatus status, Instant createdAt) {
        return persistRun(status, createdAt, false);
    }

    private RunEntity persistRun(RunStatus status, Instant createdAt, boolean benchmarkProtected) {
        UUID runId = UUID.randomUUID();
        Instant finishedAt = status.isTerminal() ? createdAt.plusSeconds(60) : null;
        RunEntity run = RunEntity.builder()
                .id(runId)
                .projectId(project.getId())
                .targetBranch("main")
                .flowCanonicalName("cleanup-flow@1.0")
                .flowSnapshotJson("{\"nodes\":[]}")
                .launchSource(RunLaunchSource.RUN_CONSOLE)
                .aiSessionMode(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS)
                .publishMode(RunPublishMode.LOCAL)
                .workBranch("main")
                .publishStatus(RunPublishStatus.SKIPPED)
                .status(status)
                .currentNodeId("done")
                .featureRequest("Workspace cleanup test")
                .workspaceRoot(workspaceRoot.resolve(runId.toString()).toString())
                .createdBy("tester")
                .createdAt(createdAt)
                .startedAt(createdAt)
                .finishedAt(finishedAt)
                .benchmarkProtected(benchmarkProtected)
                .build();
        return runRepository.save(run);
    }

    private Path materializeWorkspace(RunEntity run, String repositoryContent) throws Exception {
        Path runRoot = Path.of(run.getWorkspaceRoot());
        Files.createDirectories(runRoot.resolve("main"));
        Files.writeString(runRoot.resolve("main").resolve("README.md"), repositoryContent, StandardCharsets.UTF_8);
        Path runScopeLogs = runRoot.resolve(".hgsdlc").resolve("logs");
        Files.createDirectories(runScopeLogs);
        Files.writeString(runScopeLogs.resolve("agent.log"), "platform-log", StandardCharsets.UTF_8);
        return runRoot;
    }

    private void persistAuditEvent(UUID runId, Instant eventTime) {
        auditEventRepository.save(AuditEventEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .eventType("RUN_STATUS_CHANGED")
                .eventTime(eventTime)
                .actorType(ActorType.SYSTEM)
                .actorId("runtime")
                .payloadJson("{}")
                .build());
    }

    private RunWorkspaceCleanupLogEntity logEntry(UUID runId, Instant cleanedAt) {
        return RunWorkspaceCleanupLogEntity.builder()
                .id(UUID.randomUUID())
                .cleanedAt(cleanedAt)
                .runId(runId)
                .runStatus(RunStatus.COMPLETED)
                .sizeBytes(1L)
                .reason(WorkspaceCleanupReason.AGE)
                .triggeredBy("test")
                .build();
    }

    private void setSetting(String key, String value) {
        jdbcTemplate.update(
                "INSERT INTO system_settings (setting_key, setting_value, updated_at, updated_by) VALUES (?, ?, ?, 'test')",
                key,
                value,
                Instant.now()
        );
    }
}
