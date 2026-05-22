package ru.hgd.sdlc.runtime.application;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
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
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.application.webhook.port.out.WebhookRepository;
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
    private WebhookRepository webhookRepository;
    private BenchSuiteRepository benchSuiteRepository;
    private RunWorkspacePaths runWorkspacePaths;
    private WorkspacePort workspacePort;
    private ClockPort clockPort;
    private RunCleanupService service;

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
        webhookRepository = Mockito.mock(WebhookRepository.class);
        benchSuiteRepository = Mockito.mock(BenchSuiteRepository.class);
        runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
        workspacePort = Mockito.mock(WorkspacePort.class);
        clockPort = Mockito.mock(ClockPort.class);
        Mockito.when(clockPort.now()).thenReturn(Instant.parse("2026-05-31T10:15:30Z"));

        service = new RunCleanupService(
                runRepository,
                gateInstanceRepository,
                gateChatStore,
                nodeExecutionRepository,
                artifactVersionRepository,
                auditEventRepository,
                runScheduleRepository,
                runRepositoryRepository,
                projectRepository,
                webhookRepository,
                benchSuiteRepository,
                runWorkspacePaths,
                workspacePort,
                clockPort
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
        Mockito.verify(webhookRepository).deleteRunDataByRunIds(List.of(oldRunId));
        Mockito.verify(auditEventRepository).deleteByRunIdIn(List.of(oldRunId));
        Mockito.verify(artifactVersionRepository).deleteByRunIdIn(List.of(oldRunId));
        Mockito.verify(gateInstanceRepository).deleteByRunIdIn(List.of(oldRunId));
        Mockito.verify(nodeExecutionRepository).deleteByRunIdIn(List.of(oldRunId));
        Mockito.verify(runRepositoryRepository).deleteByRunIdIn(List.of(oldRunId));
        Mockito.verify(runRepository).deleteByIdIn(List.of(oldRunId));
        Mockito.verify(workspacePort).deleteIfExists(workspacePath.resolve("child.txt"));
        Mockito.verify(workspacePort).deleteIfExists(workspacePath);

        ArgumentCaptor<List<RunScheduleEntity>> schedulesCaptor = ArgumentCaptor.forClass(List.class);
        Mockito.verify(runScheduleRepository).saveAll(schedulesCaptor.capture());
        Assertions.assertNull(schedulesCaptor.getValue().get(0).getLastRunId());
        Assertions.assertNull(schedulesCaptor.getValue().get(0).getLastRunStatus());

        ArgumentCaptor<List<Project>> projectsCaptor = ArgumentCaptor.forClass(List.class);
        Mockito.verify(projectRepository).saveAll(projectsCaptor.capture());
        Assertions.assertNull(projectsCaptor.getValue().get(0).getLastRunId());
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
        Mockito.verify(webhookRepository).deleteRunDataByRunIds(List.of(plainRunId));
    }
}
