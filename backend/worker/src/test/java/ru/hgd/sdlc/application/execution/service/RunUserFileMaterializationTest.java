package ru.hgd.sdlc.application.execution.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultWorkspaceAdapter;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunCreationRepository.LaunchInput;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.WorkspaceFs;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

class RunUserFileMaterializationTest {
    @TempDir
    Path tempDir;

    @Test
    void writesOwnedInputsAtomicallyAndReadsTheirPublishedManifestForPrompts() throws Exception {
        var workspace = spy(new DefaultWorkspaceAdapter());
        var fs = new WorkspaceFs(workspace);
        var paths = new RunWorkspacePaths(tempDir::toString, fs);
        var files = new RunUserFileService(fs, workspace, paths);
        var prepared = new RunUserFilePreparation().prepareRunInputs(List.of(
                new LaunchInput(0, "notes.txt", "details\r\n".getBytes(StandardCharsets.UTF_8))));

        Path ownedRoot = tempDir.resolve("owned");
        Path legacyRoot = tempDir.resolve("legacy");
        var stored = files.materializeRunInputs(ownedRoot, prepared).getFirst();
        files.materializeUserFiles(legacyRoot, prepared);

        String entry = ".hgsdlc/user_ctx/notes.txt";
        byte[] normalized = "details\n".getBytes(StandardCharsets.UTF_8);
        verify(workspace).writeAtomically(ownedRoot.resolve(entry), normalized);
        verify(workspace).write(legacyRoot.resolve(entry), normalized);
        assertThat(stored.entries()).containsExactly(entry);
        assertThat(Files.readAllBytes(ownedRoot.resolve(entry))).isEqualTo(normalized);
        assertThat(Files.readAllBytes(legacyRoot.resolve(entry))).isEqualTo(normalized);
        var run = RunEntity.builder()
                .id(UUID.randomUUID())
                .workspaceRoot(ownedRoot.toString())
                .contextFileManifestJson("[\"" + stored.entries().getFirst() + "\"]")
                .build();
        assertThat(files.resolvePromptEntries(run)).containsExactly(
                new RunUserFileService.UserFilePromptEntry("notes.txt", entry, "details\n", normalized.length, false));
    }
}
