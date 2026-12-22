package ru.hgd.sdlc.runtime.application.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.service.RunCodeEditService;
import ru.hgd.sdlc.application.execution.service.RunGitReviewCore;
import ru.hgd.sdlc.application.execution.support.ContentHashing;
import ru.hgd.sdlc.application.execution.support.DebugContinuationGuard;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RunCodeEditServiceTest {

    private final ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
    private final RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
    private final WorkspacePort workspacePort = Mockito.mock(WorkspacePort.class);
    private final RunGitReviewCore gitReviewCore = Mockito.mock(RunGitReviewCore.class);
    private final RunCodeEditService service = new RunCodeEditService(
            runRepository, runWorkspacePaths, workspacePort, gitReviewCore,
            new ru.hgd.sdlc.application.execution.support.RunWorkflowLockService(),
            Mockito.mock(ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository.class), new ru.hgd.sdlc.application.execution.support.HumanApprovalContract(new ru.hgd.sdlc.application.execution.support.JsonPayloads(new com.fasterxml.jackson.databind.ObjectMapper())),
            Mockito.mock(DebugContinuationGuard.class), Mockito.mock(ru.hgd.sdlc.application.execution.support.VisualGateProofInvalidation.class));

    @ParameterizedTest
    @ValueSource(strings = {".hgsdlc/context/prompt.md", ".claude-profile/projects/session.jsonl", "alias"})
    void saveFileRejectsHiddenRunScopePathsInTakeoverMode(String hiddenPath) throws Exception {
        Path projectRoot = Path.of("/ws").toAbsolutePath();
        when(workspacePort.realPathIfExists(projectRoot)).thenReturn(projectRoot);
        when(workspacePort.realPathIfExists(projectRoot.resolve("alias")))
                .thenReturn(projectRoot.resolve(".claude-profile/projects/session.jsonl"));
        Path resolved = projectRoot.resolve(hiddenPath);
        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .status(RunStatus.WAITING_GATE)
                .build();
        String currentContent = "runtime context\n";
        String currentHash = ContentHashing.sha256Hex(currentContent);
        when(runRepository.findById(run.getId())).thenReturn(Optional.of(run));
        when(gitReviewCore.sanitizePath(hiddenPath)).thenReturn(hiddenPath);
        when(runWorkspacePaths.resolveProjectRoot(run)).thenReturn(projectRoot);
        when(runWorkspacePaths.resolveRunWorkspaceRoot(run)).thenReturn(projectRoot);
        when(workspacePort.exists(resolved)).thenReturn(true);
        when(workspacePort.isDirectory(resolved)).thenReturn(false);
        when(workspacePort.readString(resolved, StandardCharsets.UTF_8)).thenReturn(currentContent);

        assertThrows(NotFoundException.class,
                () -> service.saveFile(run.getId(), hiddenPath, "edited\n", currentHash));
        verify(workspacePort, never()).writeString(Mockito.eq(resolved), Mockito.anyString(),
                Mockito.eq(StandardCharsets.UTF_8), Mockito.any());
    }

    @Test
    void saveFileRejectsUserCtxPaths() throws Exception {
        Path projectRoot = Path.of("/ws").toAbsolutePath();
        String hiddenPath = ".hgsdlc/user_ctx/spec.md";
        Path resolved = projectRoot.resolve(hiddenPath);
        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .status(RunStatus.WAITING_GATE)
                .build();
        String currentContent = "# Spec\n";
        String currentHash = ContentHashing.sha256Hex(currentContent);
        when(runRepository.findById(run.getId())).thenReturn(Optional.of(run));
        when(gitReviewCore.sanitizePath(hiddenPath)).thenReturn(hiddenPath);
        when(runWorkspacePaths.resolveProjectRoot(run)).thenReturn(projectRoot);
        when(runWorkspacePaths.resolveRunWorkspaceRoot(run)).thenReturn(projectRoot);
        when(workspacePort.exists(resolved)).thenReturn(true);
        when(workspacePort.isDirectory(resolved)).thenReturn(false);
        when(workspacePort.readString(resolved, StandardCharsets.UTF_8)).thenReturn(currentContent);

        assertThrows(NotFoundException.class,
                () -> service.saveFile(run.getId(), hiddenPath, "edited\n", currentHash));
        verify(workspacePort, never()).writeString(Mockito.eq(resolved), Mockito.anyString(),
                Mockito.eq(StandardCharsets.UTF_8), Mockito.any());
    }

    @Test
    void saveFileRejectsQueuedRunAsWorkspaceBusy() throws Exception {
        Path projectRoot = Path.of("/ws").toAbsolutePath();
        String path = "README.md";
        Path resolved = projectRoot.resolve(path);
        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .status(RunStatus.QUEUED)
                .build();
        String currentContent = "readme\n";
        String currentHash = ContentHashing.sha256Hex(currentContent);
        when(runRepository.findById(run.getId())).thenReturn(Optional.of(run));
        when(gitReviewCore.sanitizePath(path)).thenReturn(path);
        when(runWorkspacePaths.resolveProjectRoot(run)).thenReturn(projectRoot);
        when(runWorkspacePaths.resolveRunWorkspaceRoot(run)).thenReturn(projectRoot);
        when(workspacePort.exists(resolved)).thenReturn(true);
        when(workspacePort.isDirectory(resolved)).thenReturn(false);
        when(workspacePort.readString(resolved, StandardCharsets.UTF_8)).thenReturn(currentContent);

        assertThrows(ConflictException.class,
                () -> service.saveFile(run.getId(), path, "edited\n", currentHash));
        verify(workspacePort, never()).writeString(Mockito.eq(resolved), Mockito.anyString(),
                Mockito.eq(StandardCharsets.UTF_8), Mockito.any());
    }
}
