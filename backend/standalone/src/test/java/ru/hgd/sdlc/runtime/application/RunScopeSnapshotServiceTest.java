package ru.hgd.sdlc.runtime.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultWorkspaceAdapter;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.execution.port.out.ExecutionArtifactVersionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.result.RunScopeChangeEntry;
import ru.hgd.sdlc.application.execution.support.ActiveArtifactVersionResolver;
import ru.hgd.sdlc.application.execution.support.ArtifactPathResolver;
import ru.hgd.sdlc.application.execution.support.CurrentRunLineService;
import ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService;
import ru.hgd.sdlc.application.execution.support.ProjectWorkspacePathResolver;
import ru.hgd.sdlc.application.execution.support.RunScopeSnapshotService;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.WorkspaceFs;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceRootProvider;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.ArtifactVersionEntity;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

class RunScopeSnapshotServiceTest {

    @TempDir
    Path tempDir;

    @Test
    void listRunScopeChangesReturnsProducedArtifactsAndSkipsLogs() throws Exception {
        WorkspacePort workspacePort = new DefaultWorkspaceAdapter();
        WorkspaceFs workspaceFs = new WorkspaceFs(workspacePort);
        RunWorkspacePaths paths = new RunWorkspacePaths(Mockito.mock(WorkspaceRootProvider.class), workspaceFs);
        RunScopeSnapshotService service = snapshotService(
                paths,
                workspacePort,
                workspaceFs,
                Mockito.mock(ExecutionNodeExecutionRepository.class),
                Mockito.mock(ExecutionGateInstanceRepository.class)
        );
        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .workspaceRoot(tempDir.resolve("run").toString())
                .build();
        Path runRoot = paths.resolveRunWorkspaceRoot(run);
        write(runRoot.resolve(".hgsdlc/nodes/n1/attempt-1/report.md"), "report");
        write(runRoot.resolve(".hgsdlc/nodes/n1/attempt-1/step-summary.json"), "{}");
        write(runRoot.resolve(".hgsdlc/nodes/n1/attempt-1/agent.stdout.log"), "logs");
        write(runRoot.resolve(".hgsdlc/logs/runtime.log"), "runtime logs");

        List<RunScopeChangeEntry> changes = service.listRunScopeChanges(run);

        Assertions.assertTrue(changes.stream()
                .anyMatch(change -> change.path().equals("nodes/n1/attempt-1/report.md")));
        Assertions.assertFalse(changes.stream()
                .anyMatch(change -> change.path().endsWith("step-summary.json")));
        Assertions.assertFalse(changes.stream()
                .anyMatch(change -> change.path().endsWith("agent.stdout.log")));
        Assertions.assertFalse(changes.stream()
                .anyMatch(change -> change.path().startsWith("logs/")));
    }

    @Test
    void perAttemptRunScopeChangesExcludeFilesFromOldLine() throws Exception {
        WorkspacePort workspacePort = new DefaultWorkspaceAdapter();
        WorkspaceFs workspaceFs = new WorkspaceFs(workspacePort);
        RunWorkspacePaths paths = new RunWorkspacePaths(Mockito.mock(WorkspaceRootProvider.class), workspaceFs);
        ExecutionNodeExecutionRepository executions = Mockito.mock(ExecutionNodeExecutionRepository.class);
        RunScopeSnapshotService service = snapshotService(paths, workspacePort, workspaceFs,
                executions, Mockito.mock(ExecutionGateInstanceRepository.class));
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder().id(runId).checkpointMode("PER_ATTEMPT")
                .workspaceRoot(tempDir.resolve("active-line").toString()).build();
        NodeExecutionEntity old = execution(runId, "writer", "ai", 1, NodeExecutionStatus.SUCCEEDED,
                Instant.parse("2026-07-11T10:00:00Z"));
        old.setCurrentLine(false);
        NodeExecutionEntity current = execution(runId, "writer", "ai", 2, NodeExecutionStatus.SUCCEEDED,
                Instant.parse("2026-07-11T10:05:00Z"));
        current.setCurrentLine(true);
        Mockito.when(executions.findByRunIdOrderByStartedAtAsc(runId)).thenReturn(List.of(old, current));
        Path runRoot = paths.resolveRunWorkspaceRoot(run);
        write(runRoot.resolve(".hgsdlc/nodes/writer/attempt-1/old.md"), "old");
        write(runRoot.resolve(".hgsdlc/nodes/writer/attempt-2/current.md"), "current");

        Assertions.assertEquals(List.of("nodes/writer/attempt-2/current.md"),
                service.listRunScopeChanges(run).stream().map(RunScopeChangeEntry::path).toList());
    }

    @Test
    void excludedAttemptFileIsFilteredBeforeSizeAndChecksumRead() throws Exception {
        Path runRoot = tempDir.resolve("run");
        Path scopeRoot = runRoot.resolve(".hgsdlc");
        Path excluded = scopeRoot.resolve("nodes/writer/attempt-1/large.bin");
        Path current = scopeRoot.resolve("nodes/writer/attempt-2/report.md");
        RunEntity run = RunEntity.builder().id(UUID.randomUUID()).checkpointMode("PER_ATTEMPT")
                .workspaceRoot(runRoot.toString()).build();
        RunWorkspacePaths paths = Mockito.mock(RunWorkspacePaths.class);
        Mockito.when(paths.resolveRunWorkspaceRoot(run)).thenReturn(runRoot);
        Mockito.when(paths.resolveRunScopeRoot(runRoot)).thenReturn(scopeRoot);
        WorkspacePort workspace = Mockito.mock(WorkspacePort.class);
        Mockito.when(workspace.exists(scopeRoot)).thenReturn(true);
        Mockito.when(workspace.listRegularFilesRecursively(scopeRoot)).thenReturn(List.of(excluded, current));
        WorkspaceFs fs = Mockito.mock(WorkspaceFs.class);
        ExecutionNodeExecutionRepository executions = Mockito.mock(ExecutionNodeExecutionRepository.class);
        NodeExecutionEntity old = execution(run.getId(), "writer", "ai", 1, NodeExecutionStatus.SUCCEEDED,
                Instant.parse("2026-07-11T10:00:00Z"));
        old.setCurrentLine(false);
        NodeExecutionEntity active = execution(run.getId(), "writer", "ai", 2, NodeExecutionStatus.SUCCEEDED,
                Instant.parse("2026-07-11T10:05:00Z"));
        active.setCurrentLine(true);
        Mockito.when(executions.findByRunIdOrderByStartedAtAsc(run.getId())).thenReturn(List.of(old, active));
        RunScopeSnapshotService service = snapshotService(paths, workspace, fs, executions,
                Mockito.mock(ExecutionGateInstanceRepository.class));

        Assertions.assertEquals(List.of("nodes/writer/attempt-2/report.md"),
                service.listRunScopeChanges(run).stream().map(RunScopeChangeEntry::path).toList());
        Mockito.verify(fs, Mockito.never()).fileSize(excluded);
        Mockito.verify(fs, Mockito.never()).runScopeChecksumOrNull(excluded);
        Mockito.verify(fs).runScopeChecksumOrNull(current);
    }

    @Test
    void listRunScopeChangesForGateReturnsLatestSuccessfulAttemptsSincePreviousGate() throws Exception {
        WorkspacePort workspacePort = new DefaultWorkspaceAdapter();
        WorkspaceFs workspaceFs = new WorkspaceFs(workspacePort);
        RunWorkspacePaths paths = new RunWorkspacePaths(Mockito.mock(WorkspaceRootProvider.class), workspaceFs);
        ExecutionNodeExecutionRepository nodeRepository = Mockito.mock(ExecutionNodeExecutionRepository.class);
        ExecutionGateInstanceRepository gateRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
        RunScopeSnapshotService service = snapshotService(
                paths,
                workspacePort,
                workspaceFs,
                nodeRepository,
                gateRepository
        );
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .workspaceRoot(tempDir.resolve("run-scoped").toString())
                .build();
        Instant previousGateClosedAt = Instant.parse("2026-07-11T10:00:00Z");
        Instant currentGateStartedAt = Instant.parse("2026-07-11T10:30:00Z");
        NodeExecutionEntity currentGateExecution = execution(
                runId,
                "review",
                "human_approval",
                1,
                NodeExecutionStatus.WAITING_GATE,
                currentGateStartedAt
        );
        Mockito.when(gateRepository.findByRunIdOrderByOpenedAtDesc(runId)).thenReturn(List.of(
                GateInstanceEntity.builder()
                        .id(UUID.randomUUID())
                        .runId(runId)
                        .nodeId("previous-review")
                        .gateKind(GateKind.HUMAN_APPROVAL)
                        .status(GateStatus.APPROVED)
                        .openedAt(Instant.parse("2026-07-11T09:55:00Z"))
                        .closedAt(previousGateClosedAt)
                        .build()
        ));
        Mockito.when(nodeRepository.findByRunIdOrderByStartedAtAsc(runId)).thenReturn(List.of(
                execution(runId, "before", "ai", 1, NodeExecutionStatus.SUCCEEDED, Instant.parse("2026-07-11T09:59:00Z")),
                execution(runId, "writer", "ai", 1, NodeExecutionStatus.SUCCEEDED, Instant.parse("2026-07-11T10:05:00Z")),
                execution(runId, "writer", "ai", 2, NodeExecutionStatus.SUCCEEDED, Instant.parse("2026-07-11T10:10:00Z")),
                execution(runId, "failed", "ai", 1, NodeExecutionStatus.FAILED, Instant.parse("2026-07-11T10:12:00Z")),
                execution(runId, "collector", "command", 1, NodeExecutionStatus.SUCCEEDED, Instant.parse("2026-07-11T10:20:00Z")),
                execution(runId, "after", "ai", 1, NodeExecutionStatus.SUCCEEDED, Instant.parse("2026-07-11T10:31:00Z")),
                currentGateExecution
        ));

        Path runRoot = paths.resolveRunWorkspaceRoot(run);
        write(runRoot.resolve(".hgsdlc/nodes/before/attempt-1/old.md"), "old");
        write(runRoot.resolve(".hgsdlc/nodes/writer/attempt-1/draft.md"), "draft 1");
        write(runRoot.resolve(".hgsdlc/nodes/writer/attempt-2/draft.md"), "draft 2");
        write(runRoot.resolve(".hgsdlc/nodes/failed/attempt-1/failed.md"), "failed");
        write(runRoot.resolve(".hgsdlc/nodes/collector/attempt-1/report.md"), "report");
        write(runRoot.resolve(".hgsdlc/nodes/review/attempt-1/input.md"), "current gate");
        write(runRoot.resolve(".hgsdlc/nodes/after/attempt-1/future.md"), "future");

        List<RunScopeChangeEntry> changes = service.listRunScopeChanges(run, currentGateExecution);

        Assertions.assertEquals(
                List.of(
                        "nodes/collector/attempt-1/report.md",
                        "nodes/writer/attempt-2/draft.md"
                ),
                changes.stream().map(RunScopeChangeEntry::path).toList()
        );
    }

    @Test
    void listRunScopeChangesSkipsMalformedAttemptNumbers() throws Exception {
        WorkspacePort workspacePort = new DefaultWorkspaceAdapter();
        WorkspaceFs workspaceFs = new WorkspaceFs(workspacePort);
        RunWorkspacePaths paths = new RunWorkspacePaths(Mockito.mock(WorkspaceRootProvider.class), workspaceFs);
        ExecutionNodeExecutionRepository nodeRepository = Mockito.mock(ExecutionNodeExecutionRepository.class);
        ExecutionGateInstanceRepository gateRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
        RunScopeSnapshotService service = snapshotService(
                paths,
                workspacePort,
                workspaceFs,
                nodeRepository,
                gateRepository
        );
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .workspaceRoot(tempDir.resolve("malformed-attempt").toString())
                .build();
        NodeExecutionEntity currentGateExecution = execution(
                runId,
                "review",
                "human_approval",
                1,
                NodeExecutionStatus.WAITING_GATE,
                Instant.parse("2026-07-11T10:30:00Z")
        );
        Mockito.when(gateRepository.findByRunIdOrderByOpenedAtDesc(runId)).thenReturn(List.of());
        Mockito.when(nodeRepository.findByRunIdOrderByStartedAtAsc(runId)).thenReturn(List.of(
                execution(runId, "writer", "ai", 1, NodeExecutionStatus.SUCCEEDED, Instant.parse("2026-07-11T10:05:00Z")),
                currentGateExecution
        ));

        Path runRoot = paths.resolveRunWorkspaceRoot(run);
        write(runRoot.resolve(".hgsdlc/nodes/writer/attempt-1/report.md"), "report");
        write(runRoot.resolve(".hgsdlc/nodes/writer/attempt-999999999999999999999/report.md"), "overflow");

        List<RunScopeChangeEntry> changes = service.listRunScopeChanges(run, currentGateExecution);

        Assertions.assertEquals(
                List.of("nodes/writer/attempt-1/report.md"),
                changes.stream().map(RunScopeChangeEntry::path).toList()
        );
    }

    @Test
    void gateIncludesOnlyExactActiveSourcesReferencedByReviewedStepsOrGate() throws Exception {
        WorkspacePort workspace = new DefaultWorkspaceAdapter();
        WorkspaceFs fs = new WorkspaceFs(workspace);
        RunWorkspacePaths paths = new RunWorkspacePaths(Mockito.mock(WorkspaceRootProvider.class), fs);
        ExecutionNodeExecutionRepository executions = Mockito.mock(ExecutionNodeExecutionRepository.class);
        ExecutionGateInstanceRepository gates = Mockito.mock(ExecutionGateInstanceRepository.class);
        ExecutionArtifactVersionRepository versions = Mockito.mock(ExecutionArtifactVersionRepository.class);
        ActiveArtifactVersionResolver active = new ActiveArtifactVersionResolver(versions,
                Mockito.mock(ExecutionRunRepository.class), Mockito.mock(CurrentRunLineService.class));
        ArtifactPathResolver refs = new ArtifactPathResolver(paths, fs, executions, workspace, versions,
                Mockito.mock(ProjectWorkspacePathResolver.class), active);
        RunScopeSnapshotService service = new RunScopeSnapshotService(paths, workspace, fs, executions, gates,
                new GateDecisionPolicyService(new ObjectMapper(), executions), refs);
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder().id(runId).checkpointMode("PER_ATTEMPT")
                .workspaceRoot(tempDir.resolve("referenced-sources").toString())
                .flowSnapshotJson("""
                        {"nodes":[
                          {"id":"old-consumer","execution_context":[
                            {"type":"artifact_ref","node_id":"source","path":"unrelated.md"}]},
                          {"id":"implement","execution_context":[
                            {"type":"artifact_ref","node_id":"source","scope":"run","path":"report*.md"},
                            {"type":"artifact_ref","node_id":"source","scope":"project","path":"unrelated.md"},
                            {"type":"artifact_ref","node_id":"source","scope":"run","path":"unrecorded.md"},
                            {"type":"artifact_ref","node_id":"invalid","scope":"run","path":"report.md"},
                            {"type":"artifact_ref","node_id":"future","scope":"run","path":"report.md"}]},
                          {"id":"review","execution_context":[
                            {"type":"artifact_ref","node_id":"source","scope":"run","path":"gate.md"}]}
                        ]}
                        """).build();
        NodeExecutionEntity old = execution(runId, "source", "command", 1, NodeExecutionStatus.SUCCEEDED,
                Instant.parse("2026-07-11T09:40:00Z"));
        NodeExecutionEntity source = execution(runId, "source", "command", 2, NodeExecutionStatus.SUCCEEDED,
                Instant.parse("2026-07-11T09:45:00Z"));
        NodeExecutionEntity invalid = execution(runId, "invalid", "command", 1, NodeExecutionStatus.SUCCEEDED,
                Instant.parse("2026-07-11T09:46:00Z"));
        NodeExecutionEntity oldConsumer = execution(runId, "old-consumer", "command", 1, NodeExecutionStatus.SUCCEEDED,
                Instant.parse("2026-07-11T09:50:00Z"));
        NodeExecutionEntity implement = execution(runId, "implement", "command", 1, NodeExecutionStatus.SUCCEEDED,
                Instant.parse("2026-07-11T10:05:00Z"));
        NodeExecutionEntity gate = execution(runId, "review", "human_approval", 1, NodeExecutionStatus.WAITING_GATE,
                Instant.parse("2026-07-11T10:30:00Z"));
        NodeExecutionEntity futureAttempt = execution(runId, "source", "command", 3, NodeExecutionStatus.SUCCEEDED,
                Instant.parse("2026-07-11T10:31:00Z"));
        NodeExecutionEntity future = execution(runId, "future", "command", 1, NodeExecutionStatus.SUCCEEDED,
                Instant.parse("2026-07-11T10:32:00Z"));
        List<NodeExecutionEntity> history = List.of(old, source, invalid, oldConsumer, implement, gate, futureAttempt, future);
        history.forEach(execution -> execution.setCurrentLine(true));
        old.setCurrentLine(false);
        invalid.setCurrentLine(false);
        Mockito.when(executions.findByRunIdOrderByStartedAtAsc(runId)).thenReturn(history);
        Mockito.when(gates.findByRunIdOrderByOpenedAtDesc(runId)).thenReturn(List.of(GateInstanceEntity.builder()
                .gateKind(GateKind.HUMAN_APPROVAL).closedAt(Instant.parse("2026-07-11T10:00:00Z")).build()));
        Path scope = paths.resolveRunScopeRoot(paths.resolveRunWorkspaceRoot(run));
        for (NodeExecutionEntity execution : List.of(old, source, invalid, futureAttempt, future)) {
            Path report = scope.resolve("nodes/" + execution.getNodeId() + "/attempt-" + execution.getAttemptNo() + "/report.md");
            write(report, "source " + execution.getAttemptNo());
            Mockito.when(versions.findByNodeExecutionId(execution.getId())).thenReturn(List.of(
                    ArtifactVersionEntity.builder().nodeExecutionId(execution.getId()).path(report.toString()).build()));
        }
        Path sourceDir = scope.resolve("nodes/source/attempt-2");
        write(sourceDir.resolve("gate.md"), "direct gate source");
        write(sourceDir.resolve("unrelated.md"), "not used in this review");
        write(sourceDir.resolve("unrecorded.md"), "not a readable artifact version");
        write(scope.resolve("nodes/implement/attempt-1/result.md"), "implementation");
        Mockito.when(versions.findByNodeExecutionId(source.getId())).thenReturn(List.of(
                ArtifactVersionEntity.builder().path(sourceDir.resolve("report.md").toString()).build(),
                ArtifactVersionEntity.builder().path(sourceDir.resolve("gate.md").toString()).build(),
                ArtifactVersionEntity.builder().path(sourceDir.resolve("unrelated.md").toString()).build()));

        Assertions.assertEquals(List.of("nodes/implement/attempt-1/result.md",
                        "nodes/source/attempt-2/gate.md", "nodes/source/attempt-2/report.md"),
                service.listRunScopeChanges(run, gate).stream().map(RunScopeChangeEntry::path).toList());
    }

    private RunScopeSnapshotService snapshotService(RunWorkspacePaths paths, WorkspacePort workspace,
            WorkspaceFs fs, ExecutionNodeExecutionRepository executions, ExecutionGateInstanceRepository gates) {
        GateDecisionPolicyService decisions = Mockito.mock(GateDecisionPolicyService.class);
        Mockito.when(decisions.parseFlowSnapshot(Mockito.any())).thenReturn(FlowModel.builder().nodes(List.of()).build());
        return new RunScopeSnapshotService(paths, workspace, fs, executions, gates, decisions,
                Mockito.mock(ArtifactPathResolver.class));
    }

    private NodeExecutionEntity execution(
            UUID runId,
            String nodeId,
            String nodeKind,
            int attemptNo,
            NodeExecutionStatus status,
            Instant startedAt
    ) {
        return NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .nodeId(nodeId)
                .nodeKind(nodeKind)
                .attemptNo(attemptNo)
                .status(status)
                .startedAt(startedAt)
                .build();
    }

    private void write(Path path, String content) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content, StandardCharsets.UTF_8);
    }
}
