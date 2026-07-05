package ru.hgd.sdlc.application.execution.service;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.result.GitChangeEntry;
import ru.hgd.sdlc.application.execution.result.RunCodeChangesResult;
import ru.hgd.sdlc.application.execution.result.RunFileContentResult;
import ru.hgd.sdlc.application.execution.result.RunFileDiffResult;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

class RunCodeViewServiceTest {

    private final ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
    private final RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
    private final WorkspacePort workspacePort = Mockito.mock(WorkspacePort.class);
    private final RunGitReviewCore core = Mockito.mock(RunGitReviewCore.class);

    private final RunCodeViewService service = new RunCodeViewService(
            runRepository, runWorkspacePaths, workspacePort, core, new com.fasterxml.jackson.databind.ObjectMapper());

    private final Path projectRoot = Path.of("/ws").toAbsolutePath();

    private RunEntity readyRun(String baseSha) {
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder().id(runId).baseHeadSha(baseSha).build();
        when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        when(runWorkspacePaths.resolveProjectRoot(run)).thenReturn(projectRoot);
        when(runWorkspacePaths.resolveRunWorkspaceRoot(run)).thenReturn(projectRoot);
        when(runWorkspacePaths.resolveRunScopeRoot(projectRoot)).thenReturn(projectRoot.resolve(".hgsdlc"));
        when(workspacePort.exists(projectRoot)).thenReturn(true);
        when(workspacePort.exists(projectRoot.resolve(".git"))).thenReturn(true);
        return run;
    }

    @Test
    void changesTruncatedWhenOverCap() {
        RunEntity run = readyRun("base-sha");
        List<GitChangeEntry> many = new ArrayList<>();
        for (int i = 0; i < RunCodeViewService.MAX_CHANGES + 25; i++) {
            many.add(new GitChangeEntry("file-" + i + ".txt", "modified", 1, 0, false, false));
        }
        when(core.listChanges(eq(run), any())).thenReturn(many);

        RunCodeChangesResult result = service.listChanges(run.getId());

        assertTrue(result.truncated());
        assertEquals(RunCodeViewService.MAX_CHANGES, result.changes().size());
        assertEquals(RunCodeViewService.MAX_CHANGES, result.filesChanged());
        assertEquals("run_base", result.diffBase());
    }

    @Test
    void diffMarksTooLargeFileWithoutCallingGit() throws Exception {
        RunEntity run = readyRun("base-sha");
        when(core.sanitizePath("big.txt")).thenReturn("big.txt");
        Path resolved = projectRoot.resolve("big.txt");
        when(workspacePort.exists(resolved)).thenReturn(true);
        when(workspacePort.isDirectory(resolved)).thenReturn(false);
        when(workspacePort.size(resolved)).thenReturn(RunCodeViewService.MAX_CONTENT_BYTES + 1);

        RunFileDiffResult result = service.buildFileDiff(run.getId(), "big.txt");

        assertTrue(result.tooLarge());
        assertFalse(result.binary());
        assertEquals("", result.patch());
        Mockito.verify(core, Mockito.never()).buildFileDiff(any(), any(), any());
    }

    @Test
    void diffMarksTooLargeWhenFileDeletedButBaseBlobLarge() {
        // File removed in the working tree; the working-tree guard is skipped, so the base-revision
        // blob must still be size-checked instead of leaking raw original_content.
        RunEntity run = readyRun("base-sha");
        when(core.sanitizePath("deleted-big.txt")).thenReturn("deleted-big.txt");
        Path resolved = projectRoot.resolve("deleted-big.txt");
        when(workspacePort.exists(resolved)).thenReturn(false);
        when(core.describeRevisionBlob(run, "base-sha", "deleted-big.txt"))
                .thenReturn(new RunGitReviewCore.RevisionBlob(true, RunCodeViewService.MAX_CONTENT_BYTES + 1, false));

        RunFileDiffResult result = service.buildFileDiff(run.getId(), "deleted-big.txt");

        assertTrue(result.tooLarge());
        assertFalse(result.binary());
        assertEquals("", result.originalContent());
        Mockito.verify(core, Mockito.never()).buildFileDiff(any(), any(), any());
    }

    @Test
    void diffMarksBinaryWhenBaseBlobBinaryEvenIfWorkingTreeText() throws Exception {
        // Working-tree copy is small text, but the base revision was binary: still mark is_binary
        // and never emit raw original_content.
        RunEntity run = readyRun("base-sha");
        when(core.sanitizePath("swapped.bin")).thenReturn("swapped.bin");
        Path resolved = projectRoot.resolve("swapped.bin");
        when(workspacePort.exists(resolved)).thenReturn(true);
        when(workspacePort.isDirectory(resolved)).thenReturn(false);
        when(workspacePort.size(resolved)).thenReturn(32L);
        byte[] text = new byte[]{'o', 'k'};
        when(workspacePort.readChunk(eq(resolved), eq(0L), Mockito.anyInt()))
                .thenReturn(new WorkspacePort.ReadChunkResult(0, 32, text, text.length));
        when(core.describeRevisionBlob(run, "base-sha", "swapped.bin"))
                .thenReturn(new RunGitReviewCore.RevisionBlob(true, 64L, true));

        RunFileDiffResult result = service.buildFileDiff(run.getId(), "swapped.bin");

        assertTrue(result.binary());
        assertFalse(result.tooLarge());
        Mockito.verify(core, Mockito.never()).buildFileDiff(any(), any(), any());
    }

    @Test
    void fileContentMarksBinary() throws Exception {
        RunEntity run = readyRun("base-sha");
        when(core.sanitizePath("logo.png")).thenReturn("logo.png");
        Path resolved = projectRoot.resolve("logo.png");
        when(workspacePort.exists(resolved)).thenReturn(true);
        when(workspacePort.isDirectory(resolved)).thenReturn(false);
        when(workspacePort.size(resolved)).thenReturn(64L);
        byte[] withNul = new byte[]{1, 2, 0, 4};
        when(workspacePort.readChunk(eq(resolved), eq(0L), Mockito.anyInt()))
                .thenReturn(new WorkspacePort.ReadChunkResult(0, 64, withNul, withNul.length));

        RunFileContentResult result = service.readFile(run.getId(), "logo.png");

        assertTrue(result.binary());
        assertNull(result.content());
    }

    @Test
    void changesFallBackToHeadWhenBaseShaMissing() {
        RunEntity run = readyRun(null);
        when(core.listChanges(eq(run), any())).thenReturn(List.of());

        RunCodeChangesResult result = service.listChanges(run.getId());

        assertEquals("head", result.diffBase());
        assertTrue(result.workspaceReady());
    }
}
