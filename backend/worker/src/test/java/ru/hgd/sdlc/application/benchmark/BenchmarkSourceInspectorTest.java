package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.hgd.sdlc.application.execution.port.in.BenchmarkSourceRuns;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class BenchmarkSourceInspectorTest {
    @TempDir
    Path temp;
    private Path root;
    private Path runtime;
    private BenchmarkSourceRuns.Source source;
    private BenchmarkSourceInspector inspector;

    @BeforeEach
    void prepareWorkspace() throws Exception {
        root = Files.createDirectory(temp.toRealPath().resolve("run"));
        runtime = Files.createDirectory(root.resolve(".hgsdlc"));
        Files.writeString(runtime.resolve("result.md"), "result");
        var workspace = mock(BenchmarkSourceWorkspace.class);
        source = mock(BenchmarkSourceRuns.Source.class);
        when(source.id()).thenReturn(UUID.randomUUID());
        when(source.status()).thenReturn(RunStatus.COMPLETED);
        when(source.flowSnapshotJson()).thenReturn("{}");
        when(workspace.workspace(source, null)).thenReturn(root);
        inspector = new BenchmarkSourceInspector(mock(BenchmarkSourceRuns.class), mock(BenchmarkSourceAccess.class), workspace);
    }

    @Test
    void reviewLogsDoNotChangeSourceOrJudgeHashesButNestedArtifactsDo() throws Exception {
        Files.writeString(Files.createDirectories(runtime.resolve(".runtime/publish")).resolve("existing.log"), "old");
        var before = inspector.inspect(source, List.of(), null);
        assertThat(before.status()).as("before: %s", before.reason()).isEqualTo("HEALTHY");
        String hash = BenchmarkEvidenceFiles.runtimeHash(runtime);

        assertThat(before.manifest().get("runtime_artifacts_sha256")).isEqualTo(
                Map.of("result.md", BenchmarkEvidenceFiles.hash(runtime.resolve("result.md"))));
        var review = Files.createDirectories(runtime.resolve(".runtime/gate-review"));
        Files.writeString(review.resolve("git-1.stdout.log"), "diff");
        Files.writeString(review.resolve("git-1.stderr.log"), "");
        var after = inspector.inspect(source, List.of(), null);
        assertThat(after.manifest()).isEqualTo(before.manifest());
        assertThat(BenchmarkEvidenceFiles.runtimeHash(runtime)).isEqualTo(hash);

        var nested = Files.createDirectories(runtime.resolve("nodes/step/.runtime"));
        Files.writeString(nested.resolve("report.md"), "changed");
        assertThat(inspector.inspect(source, List.of(), null).manifest()).isNotEqualTo(before.manifest());
        assertThat(BenchmarkEvidenceFiles.runtimeHash(runtime)).isNotEqualTo(hash);
    }

    @Test
    void oldBasketIgnoresOnlyDirectRuntimeLogEntries() throws Exception {
        var current = inspector.inspect(source, List.of(), null);
        var mapper = new ObjectMapper();
        ObjectNode saved = mapper.valueToTree(current.manifest());
        var hashes = (ObjectNode) saved.path("runtime_artifacts_sha256");
        hashes.put(".runtime/gate-review/git-1.stdout.log", "old-log");
        assertThat(BenchmarkSourceAccess.manifestChangeReason(mapper, saved.toString(), current)).isNull();
        hashes.put("nodes/step/.runtime/check.md", "old-artifact");
        assertThat(BenchmarkSourceAccess.manifestChangeReason(mapper, saved.toString(), current)).isNotNull();
    }

    @Test
    void runtimeSymlinkDoesNotBypassEvidenceValidation() throws Exception {
        Files.createSymbolicLink(runtime.resolve(".runtime"), Files.createDirectory(temp.resolve("other-run")));
        assertThat(inspector.inspect(source, List.of(), null).status()).isEqualTo("UNAVAILABLE");
        assertThatThrownBy(() -> BenchmarkEvidenceFiles.runtimeHash(runtime))
                .isInstanceOf(IOException.class).hasMessageContaining("symlink");
    }

    @Test
    void agentHistoryAndContextLinksStayOutsideBenchmarkEvidence() throws Exception {
        var before = inspector.inspect(source, List.of(), null);
        assertThat(before.status()).as("before: %s", before.reason()).isEqualTo("HEALTHY");
        String hash = BenchmarkEvidenceFiles.runtimeHash(runtime);

        for (String path : RunWorkspacePaths.AGENT_STORAGE.values()) {
            Files.writeString(Files.createDirectories(root.resolve(path)).resolve("session.jsonl"), "history");
        }
        Path profile = root.resolve(RunWorkspacePaths.AGENT_STORAGE.get("claude"));
        Files.createSymbolicLink(profile.resolve("commands"), Files.createDirectory(temp.resolve("commands")));

        var after = inspector.inspect(source, List.of(), null);
        assertThat(after.status()).as("after: %s", after.reason()).isEqualTo("HEALTHY");
        assertThat(after.manifest()).isEqualTo(before.manifest());
        assertThat(BenchmarkEvidenceFiles.runtimeHash(runtime)).isEqualTo(hash);
    }
}
