package ru.hgd.sdlc.application.benchmark;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.hgd.sdlc.application.execution.port.in.BenchmarkSourceRuns;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class BenchmarkSourceInspectorTest {
    @Test
    void agentHistoryAndContextLinksStayOutsideBenchmarkEvidence(@TempDir Path temp) throws Exception {
        Path root = Files.createDirectory(temp.resolve("run"));
        Path runtime = Files.createDirectory(root.resolve(".hgsdlc"));
        Files.writeString(runtime.resolve("result.md"), "result");
        var workspace = mock(BenchmarkSourceWorkspace.class);
        var source = mock(BenchmarkSourceRuns.Source.class);
        when(source.id()).thenReturn(UUID.randomUUID());
        when(source.status()).thenReturn(RunStatus.COMPLETED);
        when(source.flowSnapshotJson()).thenReturn("{}");
        when(workspace.workspace(source, null)).thenReturn(root);
        var inspector = new BenchmarkSourceInspector(mock(BenchmarkSourceRuns.class), mock(BenchmarkSourceAccess.class), workspace);
        var before = inspector.inspect(source, List.of(), null);
        assertThat(before.status()).as("before: %s", before.reason()).isEqualTo("HEALTHY");
        String hash = BenchmarkEvidenceFiles.hashTree(runtime, true);

        for (String path : RunWorkspacePaths.AGENT_STORAGE.values()) {
            Files.writeString(Files.createDirectories(root.resolve(path)).resolve("session.jsonl"), "history");
        }
        Path profile = root.resolve(RunWorkspacePaths.AGENT_STORAGE.get("claude"));
        Files.createSymbolicLink(profile.resolve("commands"), Files.createDirectory(temp.resolve("commands")));

        var after = inspector.inspect(source, List.of(), null);
        assertThat(after.status()).as("after: %s", after.reason()).isEqualTo("HEALTHY");
        assertThat(after.manifest()).isEqualTo(before.manifest());
        assertThat(BenchmarkEvidenceFiles.hashTree(runtime, true)).isEqualTo(hash);
    }
}
