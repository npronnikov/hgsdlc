package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.port.out.ExecutionArtifactVersionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.result.GateArtifactContentResult;
import ru.hgd.sdlc.application.execution.result.GateArtifactDiffResult;
import ru.hgd.sdlc.application.execution.result.GateArtifactRawResult;
import ru.hgd.sdlc.application.execution.result.HumanInputEditableArtifact;
import ru.hgd.sdlc.application.execution.support.ArtifactPathResolver;
import ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService;
import ru.hgd.sdlc.application.execution.support.HumanInputArtifactResolver;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

class GateArtifactViewServiceTest {

    private static HumanInputEditableArtifact artifact() {
        return new HumanInputEditableArtifact(
                "design", "docs/design.md", "run", true,
                "agent-node", "/source/design.md", "not-a-uuid");
    }

    private record Fixture(
            GateArtifactViewService service,
            UUID gateId,
            RunEntity run,
            NodeExecutionEntity exec,
            WorkspacePort workspace,
            Path currentPath,
            Path sourcePath
    ) {}

    private static Fixture buildFixture() {
        UUID gateId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        UUID execId = UUID.randomUUID();

        ExecutionGateInstanceRepository gates = Mockito.mock(ExecutionGateInstanceRepository.class);
        ExecutionRunRepository runs = Mockito.mock(ExecutionRunRepository.class);
        ExecutionNodeExecutionRepository execs = Mockito.mock(ExecutionNodeExecutionRepository.class);
        ExecutionArtifactVersionRepository versions = Mockito.mock(ExecutionArtifactVersionRepository.class);
        HumanInputArtifactResolver resolver = Mockito.mock(HumanInputArtifactResolver.class);
        ArtifactPathResolver pathResolver = Mockito.mock(ArtifactPathResolver.class);
        GateDecisionPolicyService policy = Mockito.mock(GateDecisionPolicyService.class);
        WorkspacePort workspace = Mockito.mock(WorkspacePort.class);

        GateArtifactViewService service = new GateArtifactViewService(
                gates, runs, execs, versions, resolver, pathResolver, policy, workspace,
                new ObjectMapper());

        RunEntity run = RunEntity.builder().id(runId).workspaceRoot("/tmp/ws/" + runId).build();
        NodeExecutionEntity exec = NodeExecutionEntity.builder().id(execId).build();
        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(gateId).runId(runId).nodeId("human-input").nodeExecutionId(execId)
                .gateKind(GateKind.HUMAN_INPUT).status(GateStatus.AWAITING_INPUT)
                .openedAt(Instant.now()).build();
        NodeModel node = new NodeModel();
        node.setId("human-input");

        when(gates.findById(gateId)).thenReturn(Optional.of(gate));
        when(runs.findById(runId)).thenReturn(Optional.of(run));
        when(execs.findById(execId)).thenReturn(Optional.of(exec));
        when(policy.parseFlowSnapshot(run)).thenReturn(new FlowModel());
        when(policy.requireNode(any(), eq("human-input"))).thenReturn(node);
        when(resolver.resolve(run, node, exec)).thenReturn(List.of(artifact()));

        Path currentPath = Path.of("/current/design.md");
        Path sourcePath = Path.of("/source/design.md");
        when(pathResolver.resolveProducedArtifactPath(run, exec, "run", "docs/design.md")).thenReturn(currentPath);

        return new Fixture(service, gateId, run, exec, workspace, currentPath, sourcePath);
    }

    private static void stubTextFile(WorkspacePort workspace, Path path, String content) throws Exception {
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        when(workspace.exists(path)).thenReturn(true);
        when(workspace.isDirectory(path)).thenReturn(false);
        when(workspace.size(path)).thenReturn((long) bytes.length);
        when(workspace.readString(path, StandardCharsets.UTF_8)).thenReturn(content);
        when(workspace.readAllBytes(path)).thenReturn(bytes);
        when(workspace.readChunk(eq(path), eq(0L), any(Integer.class)))
                .thenReturn(new WorkspacePort.ReadChunkResult(0L, bytes.length, bytes, bytes.length));
    }

    @Test
    void artifactDiffReturnsSourceAsOriginalAndCurrentAsModified() throws Exception {
        Fixture fx = buildFixture();
        stubTextFile(fx.workspace(), fx.currentPath(), "EDITED design");
        stubTextFile(fx.workspace(), fx.sourcePath(), "ORIGINAL design");

        GateArtifactDiffResult diff = fx.service().artifactDiff(fx.gateId(), "design");
        Assertions.assertEquals("design", diff.artifactKey());
        Assertions.assertEquals("ORIGINAL design", diff.originalContent());
        Assertions.assertEquals("EDITED design", diff.modifiedContent());
        Assertions.assertFalse(diff.binary());
        Assertions.assertFalse(diff.tooLarge());
    }

    @Test
    void artifactContentReturnsCurrentContentHashAndLanguage() throws Exception {
        Fixture fx = buildFixture();
        stubTextFile(fx.workspace(), fx.currentPath(), "EDITED design");
        stubTextFile(fx.workspace(), fx.sourcePath(), "ORIGINAL design");

        GateArtifactContentResult content = fx.service().artifactContent(fx.gateId(), "design");
        Assertions.assertEquals("EDITED design", content.content());
        Assertions.assertNotNull(content.contentHash());
        Assertions.assertEquals(
                ru.hgd.sdlc.application.execution.support.ContentHashing.sha256Hex("EDITED design"),
                content.contentHash());
        Assertions.assertEquals("markdown", content.language());
        Assertions.assertFalse(content.binary());
        Assertions.assertFalse(content.tooLarge());
    }

    @Test
    void artifactRawReadsCurrentFileBytesDirectly() throws Exception {
        Fixture fx = buildFixture();
        byte[] rawBytes = "raw current bytes".getBytes(StandardCharsets.UTF_8);
        when(fx.workspace().exists(fx.currentPath())).thenReturn(true);
        when(fx.workspace().isDirectory(fx.currentPath())).thenReturn(false);
        when(fx.workspace().readAllBytes(fx.currentPath())).thenReturn(rawBytes);

        GateArtifactRawResult raw = fx.service().artifactRaw(fx.gateId(), "design");
        Assertions.assertArrayEquals(rawBytes, raw.bytes());
        Assertions.assertEquals("application/octet-stream", raw.contentType());
    }

    @Test
    void artifactContentFlagsBinaryFilesWithoutReturningContent() throws Exception {
        Fixture fx = buildFixture();
        byte[] binaryBytes = new byte[]{0x50, 0x4B, 0x03, 0x04, 0x00};
        when(fx.workspace().exists(fx.currentPath())).thenReturn(true);
        when(fx.workspace().isDirectory(fx.currentPath())).thenReturn(false);
        when(fx.workspace().size(fx.currentPath())).thenReturn((long) binaryBytes.length);
        when(fx.workspace().readChunk(eq(fx.currentPath()), eq(0L), any(Integer.class)))
                .thenReturn(new WorkspacePort.ReadChunkResult(0L, binaryBytes.length, binaryBytes, binaryBytes.length));

        GateArtifactContentResult content = fx.service().artifactContent(fx.gateId(), "design");
        Assertions.assertTrue(content.binary());
        Assertions.assertFalse(content.tooLarge());
        Assertions.assertNull(content.content());
        Assertions.assertNull(content.contentHash());
        Assertions.assertEquals("markdown", content.language());
    }

    @Test
    void artifactContentFlagsTooLargeFilesWithoutReturningContent() throws Exception {
        Fixture fx = buildFixture();
        long tooLargeSize = GateArtifactViewService.MAX_CONTENT_BYTES + 1;
        byte[] nonBinaryProbe = new byte[8192];
        java.util.Arrays.fill(nonBinaryProbe, (byte) 'a');
        when(fx.workspace().exists(fx.currentPath())).thenReturn(true);
        when(fx.workspace().isDirectory(fx.currentPath())).thenReturn(false);
        when(fx.workspace().size(fx.currentPath())).thenReturn(tooLargeSize);
        when(fx.workspace().readChunk(eq(fx.currentPath()), eq(0L), any(Integer.class)))
                .thenReturn(new WorkspacePort.ReadChunkResult(0L, tooLargeSize, nonBinaryProbe, nonBinaryProbe.length));

        GateArtifactContentResult content = fx.service().artifactContent(fx.gateId(), "design");
        Assertions.assertFalse(content.binary());
        Assertions.assertTrue(content.tooLarge());
        Assertions.assertNull(content.content());
        Assertions.assertNull(content.contentHash());
    }
}
