package ru.hgd.sdlc.runtime;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.support.ActiveArtifactVersionResolver;
import ru.hgd.sdlc.application.execution.port.out.ExecutionArtifactVersionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.support.ArtifactPathResolver;
import ru.hgd.sdlc.application.execution.support.ProjectWorkspacePathResolution;
import ru.hgd.sdlc.application.execution.support.ProjectWorkspacePathResolver;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.WorkspaceFs;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultWorkspaceAdapter;
import ru.hgd.sdlc.domain.execution.ArtifactVersionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.ArtifactScope;
import ru.hgd.sdlc.domain.execution.ArtifactKind;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import java.util.Optional;
import java.util.List;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(RuntimeIntegrationTestConfig.class)
class ActiveArtifactVersionTest extends RuntimeIntegrationTestBase {
    @Autowired ActiveArtifactVersionResolver activeVersions;
    @Autowired AuditTxService auditTxService;
    @Autowired ExecutionNodeExecutionRepository nodeExecutions;

    @BeforeEach
    void setUp() {
        resetRuntimeData();
    }

    @Test
    void activeVersionQueryIgnoresExcludedAttemptAndKeepsHistory() {
        UUID runId = UUID.randomUUID();
        runRepository.save(RunEntity.builder().id(runId).projectId(UUID.randomUUID()).targetBranch("main")
                .flowCanonicalName("flow@test").flowSnapshotJson("{}").checkpointMode("PER_ATTEMPT")
                .status(RunStatus.CREATED).currentNodeId("producer").featureRequest("test")
                .createdBy("tester").createdAt(Instant.now()).build());
        UUID activeId = UUID.randomUUID();
        UUID excludedId = UUID.randomUUID();
        nodeExecutions.save(execution(runId, activeId, 1, true));
        nodeExecutions.save(execution(runId, excludedId, 2, false));
        var active = auditTxService.recordArtifactVersion(runId, activeId, "producer", "report",
                "active.md", ArtifactScope.PROJECT, ArtifactKind.PRODUCED, "a", 1);
        var excluded = auditTxService.recordArtifactVersion(runId, excludedId, "producer", "report",
                "excluded.md", ArtifactScope.PROJECT, ArtifactKind.PRODUCED, "b", 1);

        assertEquals(active.getId(), activeVersions.latestActiveByKey(runId, "report").orElseThrow().getId());
        assertEquals(active.getId(), activeVersions.latestActiveByNodeAndKey(runId, "producer", "report").orElseThrow().getId());
        assertEquals(active.getId(), activeVersions.activeProducedByNode(runId, "producer").getFirst().getId());
        assertEquals(excluded.getId(), activeVersions.producedByExecution(excludedId).getFirst().getId());
    }

    @Test
    void newerActiveProducerWithoutKeyDoesNotExposeOlderAttemptVersion() {
        UUID runId = UUID.randomUUID();
        runRepository.save(RunEntity.builder().id(runId).projectId(UUID.randomUUID()).targetBranch("main")
                .flowCanonicalName("flow@test").flowSnapshotJson("{}").checkpointMode("PER_ATTEMPT")
                .status(RunStatus.CREATED).currentNodeId("producer").featureRequest("test")
                .createdBy("tester").createdAt(Instant.now()).build());
        UUID oldId = UUID.randomUUID();
        UUID newerId = UUID.randomUUID();
        nodeExecutions.save(execution(runId, oldId, 1, true));
        nodeExecutions.save(execution(runId, newerId, 2, true));
        auditTxService.recordArtifactVersion(runId, oldId, "producer", "report", "old.md",
                ArtifactScope.PROJECT, ArtifactKind.PRODUCED, "old", 1);
        auditTxService.recordArtifactVersion(runId, newerId, "producer", "other", "new.md",
                ArtifactScope.PROJECT, ArtifactKind.PRODUCED, "new", 1);

        assertTrue(activeVersions.latestActiveByNodeAndKey(runId, "producer", "report").isEmpty());
        assertTrue(activeVersions.latestActiveByKey(runId, "report").isEmpty());
        assertEquals("new.md", activeVersions.activeProducedByNode(runId, "producer").getFirst().getPath());
    }

    private NodeExecutionEntity execution(UUID runId, UUID id, int attempt, boolean currentLine) {
        return NodeExecutionEntity.builder().id(id).runId(runId).nodeId("producer").nodeKind("command")
                .attemptNo(attempt).currentLine(currentLine).status(NodeExecutionStatus.SUCCEEDED)
                .startedAt(Instant.now()).finishedAt(Instant.now()).build();
    }

    @Test
    void projectLiteralWithSourceRequiresActiveRecordedVersionEvenWhenFileExists() throws Exception {
        Path file = tempDir.resolve("report.md");
        Files.writeString(file, "left by excluded attempt");
        RunEntity run = RunEntity.builder().id(UUID.randomUUID()).checkpointMode("PER_ATTEMPT").build();
        ProjectWorkspacePathResolver projectPaths = mock(ProjectWorkspacePathResolver.class);
        when(projectPaths.resolveProjectPath(run, "report.md")).thenReturn(new ProjectWorkspacePathResolution(
                "report.md", "main/report.md", "main", tempDir, "report.md", file, false, false));
        ArtifactPathResolver resolver = new ArtifactPathResolver(mock(RunWorkspacePaths.class), mock(WorkspaceFs.class),
                mock(ExecutionNodeExecutionRepository.class), mock(WorkspacePort.class),
                mock(ExecutionArtifactVersionRepository.class), projectPaths);

        assertNull(resolver.resolveArtifactRefPath(run, "producer", "project", "report.md"));
        assertEquals(file, resolver.resolveArtifactRefPath(run, null, "project", "report.md"));
    }

    @Test
    void projectLiteralUsesActiveVersionPathAndCurrentWorkspaceFile() throws Exception {
        Path file = tempDir.resolve("report.md");
        Files.writeString(file, "current bytes B");
        RunEntity run = RunEntity.builder().id(UUID.randomUUID()).checkpointMode("PER_ATTEMPT").build();
        ProjectWorkspacePathResolver projectPaths = mock(ProjectWorkspacePathResolver.class);
        when(projectPaths.resolveProjectPath(run, "report.md")).thenReturn(new ProjectWorkspacePathResolution(
                "report.md", "main/report.md", "main", tempDir, "report.md", file, false, false));
        ActiveArtifactVersionResolver active = mock(ActiveArtifactVersionResolver.class);
        ArtifactVersionEntity selected = ArtifactVersionEntity.builder().path(file.toString())
                .kind(ArtifactKind.PRODUCED).checksum("old-checksum").build();
        when(active.activeProducedByNode(run.getId(), "producer")).thenReturn(List.of(selected));
        ArtifactPathResolver resolver = new ArtifactPathResolver(mock(RunWorkspacePaths.class), mock(WorkspaceFs.class),
                mock(ExecutionNodeExecutionRepository.class), new DefaultWorkspaceAdapter(),
                mock(ExecutionArtifactVersionRepository.class), projectPaths, active);

        assertEquals(file, resolver.resolveArtifactRefPath(run, "producer", "project", "report.md"));
        assertEquals("current bytes B", Files.readString(file));
    }

    @Test
    void runLiteralWithSourceRequiresRecordedVersionFromCurrentAttempt() throws Exception {
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder().id(runId).checkpointMode("PER_ATTEMPT").build();
        NodeExecutionEntity producer = execution(runId, UUID.randomUUID(), 2, true);
        Path runScope = tempDir.resolve(".hgsdlc");
        Path file = runScope.resolve("nodes/producer/attempt-2/report.md");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "leftover");
        RunWorkspacePaths paths = mock(RunWorkspacePaths.class);
        when(paths.resolveRunWorkspaceRoot(run)).thenReturn(tempDir);
        when(paths.resolveRunScopeRoot(tempDir)).thenReturn(runScope);
        ExecutionNodeExecutionRepository executions = mock(ExecutionNodeExecutionRepository.class);
        when(executions.findFirstByRunIdAndNodeIdAndCurrentLineTrueAndStatusOrderByAttemptNoDesc(
                runId, "producer", NodeExecutionStatus.SUCCEEDED)).thenReturn(Optional.of(producer));
        ActiveArtifactVersionResolver active = mock(ActiveArtifactVersionResolver.class);
        ArtifactPathResolver resolver = new ArtifactPathResolver(paths, mock(WorkspaceFs.class), executions,
                mock(WorkspacePort.class), mock(ExecutionArtifactVersionRepository.class),
                mock(ProjectWorkspacePathResolver.class), active);

        assertNull(resolver.resolveArtifactRefPath(run, "producer", "run", "report.md"));
    }
}
