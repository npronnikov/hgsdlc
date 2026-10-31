package ru.hgd.sdlc.runtime.application;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.benchmark.port.out.BenchSuiteRepository;
import ru.hgd.sdlc.application.execution.command.PurgeRunsBeforeCommand;
import ru.hgd.sdlc.application.execution.port.out.ExecutionArtifactVersionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.port.out.GateChatStore;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.result.PurgeRunsBeforeResult;
import ru.hgd.sdlc.application.execution.service.RunCleanupService;
import ru.hgd.sdlc.application.execution.service.RunCleanupTxService;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGatePurgeRepository;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunScheduleEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.Project;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

class RunCleanupServiceTest {

    private ExecutionRunRepository runRepository;
    private ExecutionGateInstanceRepository gateInstanceRepository;
    private GateChatStore gateChatStore;
    private ExecutionNodeExecutionRepository nodeExecutionRepository;
    private ExecutionArtifactVersionRepository artifactVersionRepository;
    private ExecutionAuditEventRepository auditEventRepository;
    private ExecutionRunScheduleRepository runScheduleRepository;
    private RunRepositoryRepository runRepositoryRepository;
    private ProjectRepository projectRepository;
    private BenchSuiteRepository benchSuiteRepository;
    private RunWorkspacePaths runWorkspacePaths;
    private WorkspacePort workspacePort;
    private ClockPort clockPort;
    private RunCleanupService service;
    private ExternalGatePurgeRepository externalGatePurgeRepository;
    private ru.hgd.sdlc.application.externalgate.port.out.RunExternalGateBindingRepository externalGateBindingRepository;

    @BeforeEach
    void setUp() {
        runRepository = Mockito.mock(ExecutionRunRepository.class);
        gateInstanceRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
        gateChatStore = Mockito.mock(GateChatStore.class);
        nodeExecutionRepository = Mockito.mock(ExecutionNodeExecutionRepository.class);
        artifactVersionRepository = Mockito.mock(ExecutionArtifactVersionRepository.class);
        auditEventRepository = Mockito.mock(ExecutionAuditEventRepository.class);
        runScheduleRepository = Mockito.mock(ExecutionRunScheduleRepository.class);
        runRepositoryRepository = Mockito.mock(RunRepositoryRepository.class);
        projectRepository = Mockito.mock(ProjectRepository.class);
        benchSuiteRepository = Mockito.mock(BenchSuiteRepository.class);
        runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
        workspacePort = Mockito.mock(WorkspacePort.class);
        clockPort = Mockito.mock(ClockPort.class);
        externalGatePurgeRepository = Mockito.mock(ExternalGatePurgeRepository.class);
        externalGateBindingRepository = Mockito.mock(
                ru.hgd.sdlc.application.externalgate.port.out.RunExternalGateBindingRepository.class);
        Mockito.when(clockPort.now()).thenReturn(Instant.parse("2026-05-31T10:15:30Z"));
        Mockito.when(runRepository.findByIdForUpdate(Mockito.any())).thenAnswer(invocation ->
                java.util.Optional.of(RunEntity.builder().id(invocation.getArgument(0))
                        .status(RunStatus.COMPLETED).build()));

        service = new RunCleanupService(
                runRepository,
                gateInstanceRepository,
                benchSuiteRepository,
                // real TxService over the same mocks: the service delegates all DB writes to it
                new RunCleanupTxService(
                        gateChatStore,
                        auditEventRepository,
                        artifactVersionRepository,
                        gateInstanceRepository,
                        nodeExecutionRepository,
                        runRepositoryRepository,
                        runRepository,
                        runScheduleRepository,
                        projectRepository,
                        externalGatePurgeRepository,
                        externalGateBindingRepository
                ),
                runWorkspacePaths,
                workspacePort,
                clockPort,
                externalGateBindingRepository
        );
    }

    @Test
    void purgeRunsBeforeDeletesChildrenReferencesAndWorkspace() throws Exception {
        UUID oldRunId = UUID.randomUUID();
        UUID gateId = UUID.randomUUID();
        Instant cutoff = Instant.parse("2026-05-01T00:00:00Z");
        RunEntity oldRun = RunEntity.builder()
                .id(oldRunId)
                .projectId(UUID.randomUUID())
                .targetBranch("main")
                .flowCanonicalName("flow@test")
                .flowSnapshotJson("{}")
                .status(RunStatus.COMPLETED)
                .currentNodeId("done")
                .featureRequest("cleanup")
                .createdBy("tester")
                .createdAt(Instant.parse("2026-04-01T00:00:00Z"))
                .workspaceRoot("/tmp/workspaces/" + oldRunId)
                .build();
        RunScheduleEntity schedule = RunScheduleEntity.builder()
                .id(UUID.randomUUID())
                .projectId(oldRun.getProjectId())
                .flowCanonicalName("flow@test")
                .targetBranch("main")
                .featureRequest("scheduled")
                .createdBy("tester")
                .createdAt(Instant.parse("2026-04-01T00:00:00Z"))
                .updatedAt(Instant.parse("2026-04-01T00:00:00Z"))
                .lastRunId(oldRunId)
                .lastRunStatus("completed")
                .build();
        Project project = Project.builder()
                .id(oldRun.getProjectId())
                .name("Cleanup Project")
                .lastRunId(oldRunId)
                .createdAt(Instant.parse("2026-04-01T00:00:00Z"))
                .updatedAt(Instant.parse("2026-04-01T00:00:00Z"))
                .build();
        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(gateId)
                .runId(oldRunId)
                .nodeId("approve")
                .openedAt(Instant.parse("2026-04-01T01:00:00Z"))
                .build();
        Path workspacePath = Path.of("/tmp/workspaces/" + oldRunId);

        Mockito.when(runRepository.findByCreatedAtBeforeOrderByCreatedAtAsc(cutoff)).thenReturn(List.of(oldRun));
        Mockito.when(gateInstanceRepository.findByRunIdInOrderByOpenedAtDesc(List.of(oldRunId))).thenReturn(List.of(gate));
        Mockito.when(runScheduleRepository.findByLastRunIdIn(List.of(oldRunId))).thenReturn(List.of(schedule));
        Mockito.when(projectRepository.findByLastRunIdIn(List.of(oldRunId))).thenReturn(List.of(project));
        Mockito.when(runWorkspacePaths.resolveRunWorkspaceRoot(oldRun)).thenReturn(workspacePath);
        Mockito.when(workspacePort.exists(workspacePath)).thenReturn(true);
        Mockito.when(workspacePort.isDirectory(workspacePath)).thenReturn(true);
        Mockito.when(workspacePort.listDescendantsReverse(workspacePath)).thenReturn(List.of(workspacePath.resolve("child.txt")));

        PurgeRunsBeforeResult result = service.purgeRunsBefore(new PurgeRunsBeforeCommand(cutoff, false, "tester"));

        Assertions.assertEquals(1, result.candidateRunCount());
        Assertions.assertEquals(1, result.workspaceDirectoryCount());
        Mockito.verify(gateChatStore).deleteByGateIds(List.of(gateId));
        // run-hook rows need no explicit delete: FK ON DELETE CASCADE removes them with the run
        Mockito.verify(auditEventRepository).deleteByRunIdIn(List.of(oldRunId));
        Mockito.verify(artifactVersionRepository).deleteByRunIdIn(List.of(oldRunId));
        Mockito.verify(gateInstanceRepository).deleteByRunIdIn(List.of(oldRunId));
        Mockito.verify(externalGatePurgeRepository).purgeByRunIds(List.of(oldRunId));
        Mockito.verify(externalGatePurgeRepository).finalizeDeletedAdapters();
        var order = Mockito.inOrder(externalGatePurgeRepository, nodeExecutionRepository, runRepository);
        order.verify(externalGatePurgeRepository).purgeByRunIds(List.of(oldRunId));
        order.verify(nodeExecutionRepository).deleteByRunIdIn(List.of(oldRunId));
        order.verify(runRepository).deleteByIdIn(List.of(oldRunId));
        Mockito.verify(nodeExecutionRepository).deleteByRunIdIn(List.of(oldRunId));
        Mockito.verify(runRepositoryRepository).deleteByRunIdIn(List.of(oldRunId));
        Mockito.verify(runRepository).deleteByIdIn(List.of(oldRunId));
        Mockito.verify(workspacePort).deleteIfExists(workspacePath.resolve("child.txt"));
        Mockito.verify(workspacePort).deleteIfExists(workspacePath);

        // The TxService loads schedules/projects fresh INSIDE its transaction (review fix #2:
        // stale snapshots merged from the orchestrator could clobber a concurrently written
        // last_run_id) and mutates the managed entities in place — pinned via the instances
        // the mocked findByLastRunIdIn returns.
        Assertions.assertNull(schedule.getLastRunId());
        Assertions.assertNull(schedule.getLastRunStatus());
        Assertions.assertNull(project.getLastRunId());
    }

    @Test
    void purgeRunsBeforeDryRunSkipsDeletion() throws Exception {
        Instant cutoff = Instant.parse("2026-05-01T00:00:00Z");
        RunEntity oldRun = RunEntity.builder()
                .id(UUID.randomUUID())
                .projectId(UUID.randomUUID())
                .targetBranch("main")
                .flowCanonicalName("flow@test")
                .flowSnapshotJson("{}")
                .status(RunStatus.COMPLETED)
                .currentNodeId("done")
                .featureRequest("cleanup")
                .createdBy("tester")
                .createdAt(Instant.parse("2026-04-01T00:00:00Z"))
                .build();
        Path workspacePath = Path.of("/tmp/missing");

        Mockito.when(runRepository.findByCreatedAtBeforeOrderByCreatedAtAsc(cutoff)).thenReturn(List.of(oldRun));
        Mockito.when(gateInstanceRepository.findByRunIdInOrderByOpenedAtDesc(List.of(oldRun.getId()))).thenReturn(List.of());
        Mockito.when(runScheduleRepository.findByLastRunIdIn(List.of(oldRun.getId()))).thenReturn(List.of());
        Mockito.when(projectRepository.findByLastRunIdIn(List.of(oldRun.getId()))).thenReturn(List.of());
        Mockito.when(runWorkspacePaths.resolveRunWorkspaceRoot(oldRun)).thenReturn(workspacePath);
        Mockito.when(workspacePort.exists(workspacePath)).thenReturn(false);

        PurgeRunsBeforeResult result = service.purgeRunsBefore(new PurgeRunsBeforeCommand(cutoff, true, "tester"));

        Assertions.assertEquals(1, result.candidateRunCount());
        Assertions.assertEquals(0, result.workspaceDirectoryCount());
        Mockito.verify(runRepository, Mockito.never()).deleteByIdIn(Mockito.any());
        Mockito.verify(workspacePort, Mockito.never()).deleteIfExists(Mockito.any());
    }

    @Test
    void purgeRunsBeforeKeepsRunsReferencedByBenchmarkCells() throws Exception {
        Instant cutoff = Instant.parse("2026-05-01T00:00:00Z");
        UUID benchRunId = UUID.randomUUID();
        UUID plainRunId = UUID.randomUUID();
        RunEntity benchRun = RunEntity.builder()
                .id(benchRunId)
                .projectId(UUID.randomUUID())
                .targetBranch("main")
                .flowCanonicalName("flow@test")
                .flowSnapshotJson("{}")
                .status(RunStatus.COMPLETED)
                .currentNodeId("done")
                .featureRequest("cleanup")
                .createdBy("tester")
                .createdAt(Instant.parse("2026-04-01T00:00:00Z"))
                .build();
        RunEntity plainRun = RunEntity.builder()
                .id(plainRunId)
                .projectId(benchRun.getProjectId())
                .targetBranch("main")
                .flowCanonicalName("flow@test")
                .flowSnapshotJson("{}")
                .status(RunStatus.COMPLETED)
                .currentNodeId("done")
                .featureRequest("cleanup")
                .createdBy("tester")
                .createdAt(Instant.parse("2026-04-01T00:00:00Z"))
                .build();

        Mockito.when(runRepository.findByCreatedAtBeforeOrderByCreatedAtAsc(cutoff))
                .thenReturn(List.of(benchRun, plainRun));
        Mockito.when(benchSuiteRepository.findReferencedRunIds()).thenReturn(java.util.Set.of(benchRunId));
        Mockito.when(gateInstanceRepository.findByRunIdInOrderByOpenedAtDesc(List.of(plainRunId))).thenReturn(List.of());
        Mockito.when(runScheduleRepository.findByLastRunIdIn(List.of(plainRunId))).thenReturn(List.of());
        Mockito.when(projectRepository.findByLastRunIdIn(List.of(plainRunId))).thenReturn(List.of());

        PurgeRunsBeforeResult result = service.purgeRunsBefore(new PurgeRunsBeforeCommand(cutoff, false, "tester"));

        Assertions.assertEquals(1, result.candidateRunCount());
        Mockito.verify(runRepository).deleteByIdIn(List.of(plainRunId));
        Mockito.verify(runRepository, Mockito.never()).deleteByIdIn(List.of(benchRunId));
    }

    /**
     * Audit defect H3: an IOException from the recursive workspace deletion used to throw
     * ValidationException INSIDE the DB transaction — rolling the rows back over directories
     * that were already irreversibly deleted. Now the FS pass is best-effort AFTER the commit:
     * rows are gone, and the stuck directory stays as an ORPHAN that no later purge rediscovers
     * (candidates are derived from run rows that no longer exist) — an accepted disk-leak
     * trade-off, not a retry, but strictly better than the reverse data-corrupting order.
     */
    @Test
    void purgeRunsBeforeKeepsDeletedRowsWhenWorkspaceDeletionFails() throws Exception {
        Instant cutoff = Instant.parse("2026-05-01T00:00:00Z");
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .projectId(UUID.randomUUID())
                .targetBranch("main")
                .flowCanonicalName("flow@test")
                .flowSnapshotJson("{}")
                .status(RunStatus.COMPLETED)
                .currentNodeId("done")
                .featureRequest("cleanup")
                .createdBy("tester")
                .createdAt(Instant.parse("2026-04-01T00:00:00Z"))
                .build();
        Path workspacePath = Path.of("/tmp/workspaces/" + runId);

        Mockito.when(runRepository.findByCreatedAtBeforeOrderByCreatedAtAsc(cutoff)).thenReturn(List.of(run));
        Mockito.when(gateInstanceRepository.findByRunIdInOrderByOpenedAtDesc(List.of(runId))).thenReturn(List.of());
        Mockito.when(runScheduleRepository.findByLastRunIdIn(List.of(runId))).thenReturn(List.of());
        Mockito.when(projectRepository.findByLastRunIdIn(List.of(runId))).thenReturn(List.of());
        Mockito.when(runWorkspacePaths.resolveRunWorkspaceRoot(run)).thenReturn(workspacePath);
        Mockito.when(workspacePort.exists(workspacePath)).thenReturn(true);
        Mockito.when(workspacePort.isDirectory(workspacePath)).thenReturn(true);
        Mockito.when(workspacePort.listDescendantsReverse(workspacePath))
                .thenThrow(new java.io.IOException("directory not empty: agent still writing"));

        PurgeRunsBeforeResult result = service.purgeRunsBefore(new PurgeRunsBeforeCommand(cutoff, false, "tester"));

        Assertions.assertEquals(1, result.candidateRunCount());
        // The DB purge committed and the failure did not propagate to the caller.
        Mockito.verify(runRepository).deleteByIdIn(List.of(runId));
    }

    /**
     * DefaultWorkspaceAdapter.listDescendantsReverse consumes Files.walk(...) inside the
     * method, so a mid-traversal read error surfaces as UncheckedIOException — a
     * RuntimeException. The old catch (IOException only) let it escape after the purge
     * commit and abort the whole REST call; must be swallowed like an IOException.
     */
    @Test
    void purgeRunsBeforeKeepsDeletedRowsWhenWorkspaceListingThrowsUncheckedIo() throws Exception {
        Instant cutoff = Instant.parse("2026-05-01T00:00:00Z");
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .projectId(UUID.randomUUID())
                .targetBranch("main")
                .flowCanonicalName("flow@test")
                .flowSnapshotJson("{}")
                .status(RunStatus.COMPLETED)
                .currentNodeId("done")
                .featureRequest("cleanup")
                .createdBy("tester")
                .createdAt(Instant.parse("2026-04-01T00:00:00Z"))
                .build();
        Path workspacePath = Path.of("/tmp/workspaces/" + runId);

        Mockito.when(runRepository.findByCreatedAtBeforeOrderByCreatedAtAsc(cutoff)).thenReturn(List.of(run));
        Mockito.when(gateInstanceRepository.findByRunIdInOrderByOpenedAtDesc(List.of(runId))).thenReturn(List.of());
        Mockito.when(runScheduleRepository.findByLastRunIdIn(List.of(runId))).thenReturn(List.of());
        Mockito.when(projectRepository.findByLastRunIdIn(List.of(runId))).thenReturn(List.of());
        Mockito.when(runWorkspacePaths.resolveRunWorkspaceRoot(run)).thenReturn(workspacePath);
        Mockito.when(workspacePort.exists(workspacePath)).thenReturn(true);
        Mockito.when(workspacePort.isDirectory(workspacePath)).thenReturn(true);
        Mockito.when(workspacePort.listDescendantsReverse(workspacePath))
                .thenThrow(new java.io.UncheckedIOException(
                        new java.io.IOException("directory read failed mid-walk")));

        PurgeRunsBeforeResult result = service.purgeRunsBefore(new PurgeRunsBeforeCommand(cutoff, false, "tester"));

        Assertions.assertEquals(1, result.candidateRunCount());
        // The DB purge committed and the RuntimeException did not propagate to the caller.
        Mockito.verify(runRepository).deleteByIdIn(List.of(runId));
    }

    /** Активные/восстановимые раны не являются кандидатами: RUNNING с живым агентом, CRASHED — recoverable. */
    @Test
    void purgeRunsBeforeSkipsNonTerminalAndCrashedRuns() throws Exception {
        Instant cutoff = Instant.parse("2026-05-01T00:00:00Z");
        RunEntity running = RunEntity.builder()
                .id(UUID.randomUUID()).status(RunStatus.RUNNING).createdAt(Instant.parse("2026-04-01T00:00:00Z"))
                .projectId(UUID.randomUUID()).targetBranch("main").flowCanonicalName("f")
                .flowSnapshotJson("{}").currentNodeId("n").featureRequest("r").createdBy("t")
                .build();
        RunEntity crashed = RunEntity.builder()
                .id(UUID.randomUUID()).status(RunStatus.CRASHED).createdAt(Instant.parse("2026-04-01T00:00:00Z"))
                .projectId(UUID.randomUUID()).targetBranch("main").flowCanonicalName("f")
                .flowSnapshotJson("{}").currentNodeId("n").featureRequest("r").createdBy("t")
                .build();

        Mockito.when(runRepository.findByCreatedAtBeforeOrderByCreatedAtAsc(cutoff))
                .thenReturn(List.of(running, crashed));

        PurgeRunsBeforeResult result = service.purgeRunsBefore(new PurgeRunsBeforeCommand(cutoff, false, "tester"));

        Assertions.assertEquals(0, result.candidateRunCount());
        Mockito.verify(runRepository, Mockito.never()).deleteByIdIn(Mockito.any());
        Mockito.verify(workspacePort, Mockito.never()).deleteIfExists(Mockito.any());
    }

    @Test
    void purgeAllowsCrashedRunWhoseAdapterWasDeleted() {
        Instant cutoff = Instant.parse("2026-05-01T00:00:00Z");
        UUID runId = UUID.randomUUID();
        RunEntity crashed = RunEntity.builder().id(runId).status(RunStatus.CRASHED)
                .createdAt(Instant.parse("2026-04-01T00:00:00Z"))
                .projectId(UUID.randomUUID()).targetBranch("main").flowCanonicalName("f")
                .flowSnapshotJson("{}").currentNodeId("n").featureRequest("r").createdBy("t")
                .build();
        Mockito.when(runRepository.findByCreatedAtBeforeOrderByCreatedAtAsc(cutoff)).thenReturn(List.of(crashed));
        Mockito.when(externalGateBindingRepository.existsByRunIdAndDeletedAdapter(runId)).thenReturn(true);
        Mockito.when(runRepository.findByIdForUpdate(runId)).thenReturn(java.util.Optional.of(crashed));
        Mockito.when(runWorkspacePaths.resolveRunWorkspaceRoot(crashed)).thenReturn(null);

        PurgeRunsBeforeResult result = service.purgeRunsBefore(new PurgeRunsBeforeCommand(cutoff, false, "tester"));

        Assertions.assertEquals(1, result.candidateRunCount());
        Mockito.verify(runRepository).deleteByIdIn(List.of(runId));
    }

    @Test
    void purgeRechecksRetryReservationInsideDeleteTransaction() throws Exception {
        Instant cutoff = Instant.parse("2026-05-01T00:00:00Z");
        UUID runId = UUID.randomUUID();
        RunEntity candidate = RunEntity.builder().id(runId).status(RunStatus.FAILED)
                .createdAt(Instant.parse("2026-04-01T00:00:00Z"))
                .projectId(UUID.randomUUID()).targetBranch("main").flowCanonicalName("f")
                .flowSnapshotJson("{}").currentNodeId("n").featureRequest("r").createdBy("t")
                .build();
        RunEntity locked = RunEntity.builder().id(runId).status(RunStatus.FAILED)
                .externalGateRetryReservedAt(Instant.now()).build();
        Mockito.when(runRepository.findByCreatedAtBeforeOrderByCreatedAtAsc(cutoff)).thenReturn(List.of(candidate));
        Mockito.when(runRepository.findByIdForUpdate(runId)).thenReturn(java.util.Optional.of(locked));
        Mockito.when(runWorkspacePaths.resolveRunWorkspaceRoot(candidate)).thenReturn(null);

        Assertions.assertThrows(ru.hgd.sdlc.domain.shared.ConflictException.class,
                () -> service.purgeRunsBefore(new PurgeRunsBeforeCommand(cutoff, false, "tester")));
        Mockito.verify(runRepository, Mockito.never()).deleteByIdIn(Mockito.any());
        Mockito.verify(workspacePort, Mockito.never()).deleteIfExists(Mockito.any());
    }
}
