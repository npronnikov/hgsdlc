package ru.hgd.sdlc.application.execution.service;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.result.GitChangeEntry;
import ru.hgd.sdlc.application.execution.result.SaveRunFileResult;
import ru.hgd.sdlc.application.execution.support.ContentHashing;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

/** Запись файла в workspace рана (редактирование кода на вкладке Code). */
@Service
public class RunCodeEditService {

    private static final Set<RunStatus> TERMINAL = EnumSet.of(
            RunStatus.COMPLETED, RunStatus.FAILED, RunStatus.CANCELLED, RunStatus.CRASHED);

    private final ExecutionRunRepository runRepository;
    private final RunWorkspacePaths runWorkspacePaths;
    private final WorkspacePort workspacePort;
    private final RunGitReviewCore gitReviewCore;
    private final RunCodeViewService runCodeViewService;

    public RunCodeEditService(
            ExecutionRunRepository runRepository,
            RunWorkspacePaths runWorkspacePaths,
            WorkspacePort workspacePort,
            RunGitReviewCore gitReviewCore,
            RunCodeViewService runCodeViewService
    ) {
        this.runRepository = runRepository;
        this.runWorkspacePaths = runWorkspacePaths;
        this.workspacePort = workspacePort;
        this.gitReviewCore = gitReviewCore;
        this.runCodeViewService = runCodeViewService;
    }

    @Transactional
    public SaveRunFileResult saveFile(UUID runId, String path, String content, String baseHash) {
        RunEntity run = runRepository.findById(runId)
                .orElseThrow(() -> new NotFoundException("Run not found: " + runId));
        if (TERMINAL.contains(run.getStatus())) {
            throw new ForbiddenException("run_terminal: workspace is read-only for a finished run");
        }
        String sanitized = gitReviewCore.sanitizePath(path);
        Path projectRoot = runWorkspacePaths.resolveProjectRoot(run);
        Path resolved = projectRoot.resolve(sanitized).normalize();
        if (!resolved.startsWith(projectRoot)) {
            throw new ValidationException("path escapes repository root");
        }
        if (run.getStatus() == RunStatus.RUNNING) {
            throw new ConflictException("workspace_busy: run is executing an AI node");
        }
        if (!workspacePort.exists(resolved) || workspacePort.isDirectory(resolved)) {
            throw new NotFoundException("File not found: " + sanitized);
        }
        String current;
        try {
            current = ContentHashing.sha256Hex(workspacePort.readString(resolved, StandardCharsets.UTF_8));
        } catch (java.io.IOException ex) {
            throw new ValidationException("Failed to read file content for path: " + sanitized);
        }
        if (baseHash == null || !baseHash.equals(current)) {
            throw new ConflictException("stale: file changed on disk since it was read");
        }
        try {
            workspacePort.writeString(resolved, content, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
        } catch (java.io.IOException ex) {
            throw new ValidationException("Failed to write file content for path: " + sanitized);
        }
        String newHash = ContentHashing.sha256Hex(content);
        GitChangeEntry change = runCodeViewService.listChanges(runId).changes().stream()
                .filter((c) -> c.path().equals(sanitized))
                .findFirst()
                .orElse(new GitChangeEntry(sanitized, "modified", 0, 0, false));
        return new SaveRunFileResult(newHash, change);
    }
}
