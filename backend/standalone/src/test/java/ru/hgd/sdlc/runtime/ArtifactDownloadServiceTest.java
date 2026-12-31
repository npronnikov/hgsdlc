package ru.hgd.sdlc.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import ru.hgd.sdlc.application.execution.service.RunArtifactContentService;
import ru.hgd.sdlc.application.execution.service.GateArtifactSelection;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionArtifactVersionRepository;
import ru.hgd.sdlc.application.execution.service.RunReadQueryService;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultWorkspaceAdapter;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.ArtifactVersionEntity;
import ru.hgd.sdlc.domain.execution.ArtifactKind;
import ru.hgd.sdlc.domain.execution.ArtifactScope;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;
import ru.hgd.sdlc.application.execution.result.ArtifactDownload;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

class ArtifactDownloadServiceTest {
    @TempDir Path temp;
    private final UUID runId = UUID.randomUUID();
    private final UUID gateId = UUID.randomUUID();
    private final UUID artifactId = UUID.randomUUID();
    private final ExecutionRunRepository runs = mock(ExecutionRunRepository.class);
    private final ExecutionNodeExecutionRepository attempts = mock(ExecutionNodeExecutionRepository.class);
    private final ExecutionGateInstanceRepository gates = mock(ExecutionGateInstanceRepository.class);
    private final ExecutionArtifactVersionRepository artifacts = mock(ExecutionArtifactVersionRepository.class);
    private final JsonPayloads json = new JsonPayloads(new ObjectMapper());
    private final DefaultWorkspaceAdapter workspace = spy(new DefaultWorkspaceAdapter());
    private final GateArtifactSelection card = new GateArtifactSelection(runs, gates, attempts, artifacts, json);

    private GateInstanceEntity gate;
    private RunEntity run;
    private NodeExecutionEntity source;
    private ArtifactVersionEntity artifact;
    private RunArtifactContentService downloads;
    private Path file;

    @BeforeEach
    void gateOpened() throws Exception {
        var paths = new RunWorkspacePaths(() -> temp.toString(), null);
        var root = paths.resolveRunWorkspaceRoot(temp.toString(), runId);
        run = RunEntity.builder().id(runId).currentNodeId("review").status(RunStatus.WAITING_GATE)
                .projectId(UUID.randomUUID()).workspaceRoot(root.toString()).build();
        var review = NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(runId).nodeId("review")
                .attemptNo(3).currentLine(true).status(NodeExecutionStatus.WAITING_GATE).build();
        source = NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(runId).nodeId("build")
                .attemptNo(2).currentLine(true).status(NodeExecutionStatus.SUCCEEDED).build();
        file = paths.nodeExecutionRoot(run, source).resolve("тест 1.bin");
        Files.createDirectories(file.getParent());
        artifact = ArtifactVersionEntity.builder().id(artifactId).runId(runId).path(file.toString()).versionNo(2)
                .nodeExecutionId(source.getId()).nodeId(source.getNodeId()).artifactKey("report")
                .scope(ArtifactScope.RUN).kind(ArtifactKind.PRODUCED).createdAt(Instant.now().minusSeconds(1)).build();
        gate = GateInstanceEntity.builder().id(gateId).runId(runId).nodeId(review.getNodeId())
                .nodeExecutionId(review.getId()).gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.AWAITING_ASSIGNEE_DECISION).openedAt(Instant.now()).resourceVersion(7)
                .payloadJson(json.toJson(Map.of("input_artifact_key", "report",
                        "input_artifact_version_id", artifactId, "input_artifact_path", artifact.getPath())))
                .build();
        when(runs.findById(runId)).thenReturn(Optional.of(run));
        when(gates.findById(gateId)).thenReturn(Optional.of(gate));
        when(gates.findFirstByRunIdAndStatusInOrderByOpenedAtDesc(runId, RunReadQueryService.OPEN_GATE_STATUSES))
                .thenReturn(Optional.of(gate));
        when(attempts.findByIdAndRunId(review.getId(), runId)).thenReturn(Optional.of(review));
        when(attempts.findByIdAndRunId(source.getId(), runId)).thenReturn(Optional.of(source));
        when(artifacts.findById(artifactId)).thenReturn(Optional.of(artifact));
        when(artifacts.findByRunIdOrderByCreatedAtDesc(runId)).thenReturn(List.of(artifact));
        downloads = new RunArtifactContentService(runs, artifacts, workspace, card, paths);
        publish(new byte[] {0, 1, 2, 3});
    }

    private void publish(byte[] value) throws Exception {
        Files.write(file, value);
        artifact.setChecksum(ChecksumUtil.sha256(value));
        artifact.setSizeBytes((long) value.length);
    }

    private ArtifactDownload open() {
        return downloads.openDownload(runId, gateId, artifactId, 7);
    }

    private static Stream<byte[]> contents() {
        return Stream.of(new byte[0], "Отчёт\r\nПринято\r\n".getBytes(java.nio.charset.StandardCharsets.UTF_8),
                new byte[512_001], new byte[] {0, 13, 10, (byte) 0xff});
    }

    @ParameterizedTest
    @MethodSource("contents")
    void preservesOriginalBytesAndNeverReopensTheSource(byte[] bytes) throws Exception {
        publish(bytes);
        var files = card.visible(runId, gateId, 7);
        assertThat(files).containsExactly(new ArtifactDownload.VisibleArtifact(artifactId, artifact.getNodeExecutionId(), "report", "тест 1.bin", (long) bytes.length));
        try (var download = open()) {
            assertThat(download.filename()).isEqualTo("тест 1.bin");
            assertThat(download.size()).isEqualTo(bytes.length);
            Files.writeString(file, "changed");
            assertThat(download.stream().readAllBytes()).isEqualTo(bytes);
        }
    }

    @Test
    void previewRemainsTextOnlyWithItsOriginalLimit() throws Exception {
        publish(new byte[512_000]);
        assertThat(downloads.readArtifact(runId, artifactId).content()).hasSize(512_000);
        publish(new byte[512_001]);
        assertThatThrownBy(() -> downloads.readArtifact(runId, artifactId)).isInstanceOf(NotFoundException.class);
    }

    @Test
    void siblingArtifactAndForeignRunCannotBeSelectedById() {
        var sibling = UUID.randomUUID();
        var other = ArtifactVersionEntity.builder().id(sibling).runId(runId).path(artifact.getPath())
                .nodeId(source.getNodeId()).nodeExecutionId(source.getId()).artifactKey("unlisted")
                .scope(ArtifactScope.RUN).kind(ArtifactKind.PRODUCED).build();
        when(artifacts.findById(sibling)).thenReturn(Optional.of(other));
        assertThatThrownBy(() -> downloads.openDownload(runId, gateId, sibling, 7)).isInstanceOf(NotFoundException.class);
        artifact.setRunId(UUID.randomUUID());
        assertThatThrownBy(this::open).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> downloads.openDownload(UUID.randomUUID(), gateId, artifactId, 7))
                .isInstanceOf(NotFoundException.class);
    }

    @Test
    void closedReworkedStaleAndReopenedGatesConflictEvenWithinSameNode() {
        assertThatThrownBy(() -> downloads.openDownload(runId, gateId, artifactId, 6)).hasMessage("GATE_VERSION_CONFLICT");
        gate.setClosedAt(Instant.now());
        assertThatThrownBy(this::open).hasMessage("GATE_VERSION_CONFLICT");
        gate.setClosedAt(null);
        gate.setStatus(GateStatus.REWORK_REQUESTED);
        assertThatThrownBy(this::open).hasMessage("GATE_VERSION_CONFLICT");
        gate.setStatus(GateStatus.AWAITING_ASSIGNEE_DECISION);
        var replacement = GateInstanceEntity.builder().runId(runId).id(UUID.randomUUID()).nodeId(gate.getNodeId())
                .nodeExecutionId(UUID.randomUUID()).resourceVersion(7).build();
        when(gates.findFirstByRunIdAndStatusInOrderByOpenedAtDesc(runId, RunReadQueryService.OPEN_GATE_STATUSES))
                .thenReturn(Optional.of(replacement));
        assertThatThrownBy(this::open).hasMessage("GATE_VERSION_CONFLICT");
    }

    @Test
    void missingChecksumsAndRemovedWorkspacesAreUnavailable() throws Exception {
        String digest = artifact.getChecksum();
        artifact.setChecksum(null);
        assertThatThrownBy(this::open).hasMessage("CONTENT_UNAVAILABLE");
        artifact.setChecksum(digest);
        Files.delete(file);
        assertThatThrownBy(this::open).hasMessage("CONTENT_UNAVAILABLE");
        Files.delete(file.getParent());
        assertThatThrownBy(this::open).hasMessage("CONTENT_UNAVAILABLE");
    }

    @Test
    void rejectsChangedBytesAtTheSameIdAndUnanchoredProducer() throws Exception {
        Files.write(file, new byte[] {4, 3, 2, 1});
        assertThatThrownBy(this::open).hasMessage("ARTIFACT_VERSION_MISMATCH");
        artifact.setChecksum(ChecksumUtil.sha256(Files.readAllBytes(file)));
        artifact.setCreatedAt(gate.getOpenedAt().plusSeconds(1));
        assertThatThrownBy(this::open).hasMessage("ARTIFACT_VERSION_MISMATCH");
        artifact.setCreatedAt(gate.getOpenedAt().minusSeconds(1));
        source.setCurrentLine(false);
        assertThatThrownBy(this::open).isInstanceOf(NotFoundException.class);
    }

    @Test
    void doesNotTrustLinksDirectoriesOrReplacedWorkspaceRoots() throws Exception {
        Files.delete(file);
        Files.createDirectory(file);
        assertThatThrownBy(this::open).hasMessage("CONTENT_UNAVAILABLE");
        Files.delete(file);
        var outside = Files.write(temp.resolve("not-in-run.bin"), new byte[] {0, 1, 2, 3});
        Files.createSymbolicLink(file, outside);
        assertThatThrownBy(this::open).hasMessage("CONTENT_UNAVAILABLE");
        Files.delete(file);
        var parent = file.getParent();
        Files.delete(parent);
        Files.createSymbolicLink(parent, temp);
        assertThatThrownBy(this::open).hasMessage("CONTENT_UNAVAILABLE");
        run.setWorkspaceRoot(temp.resolve("runs").resolve(UUID.randomUUID().toString()).toString());
        assertThatThrownBy(this::open).hasMessage("CONTENT_UNAVAILABLE");
    }

    @Test
    void rechecksAndClosesSnapshotWhenGateChangesDuringRead() throws Exception {
        var stream = spy(new java.io.ByteArrayInputStream(new byte[4]));
        doAnswer(call -> {
            gate.setResourceVersion(8);
            return stream;
        }).when(workspace).openVerifiedSnapshot(temp, file, 4L, artifact.getChecksum());
        assertThatThrownBy(this::open).hasMessage("GATE_VERSION_CONFLICT");
        org.mockito.Mockito.verify(stream).close();
    }

    @Test
    void matchingSizeAndChecksumDoNotExcuseMetadataChangeDuringRead() throws Exception {
        doAnswer(call -> {
            var stream = call.callRealMethod();
            artifact.setVersionNo(artifact.getVersionNo() + 1);
            return stream;
        }).when(workspace).openVerifiedSnapshot(temp, file, 4L, artifact.getChecksum());
        assertThatThrownBy(this::open).hasMessage("ARTIFACT_VERSION_MISMATCH");
    }
}
