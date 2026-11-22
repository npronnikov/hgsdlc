package ru.hgd.sdlc.application.execution.service;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.UUID;
import java.util.List;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.result.SaveRunFileResult;
import ru.hgd.sdlc.application.execution.support.ContentHashing;
import ru.hgd.sdlc.application.execution.support.AiClarificationPaths;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.RunWorkflowLockService;
import ru.hgd.sdlc.application.execution.support.HumanApprovalContract;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

/** Запись файла в workspace рана (редактирование кода на вкладке Code). */
@Service
public class RunCodeEditService {

    private final HumanApprovalContract approvalContract;
    private final ExecutionRunRepository runRepository;
    private final RunWorkspacePaths runWorkspacePaths;
    private final WorkspacePort workspacePort;
    private final RunGitReviewCore gitReviewCore;
    private final RunWorkflowLockService workflowLocks;
    private final ExecutionGateInstanceRepository gates;
    private DebugContinuationTxService continuationTx;

    public RunCodeEditService(
            ExecutionRunRepository runRepository,
            RunWorkspacePaths runWorkspacePaths,
            WorkspacePort workspacePort,
            RunGitReviewCore gitReviewCore,
            RunWorkflowLockService workflowLocks,
            ExecutionGateInstanceRepository gates, HumanApprovalContract approvalContract
    ) {
        this.approvalContract = approvalContract;
        this.runRepository = runRepository;
        this.runWorkspacePaths = runWorkspacePaths;
        this.workspacePort = workspacePort;
        this.gitReviewCore = gitReviewCore;
        this.workflowLocks = workflowLocks;
        this.gates = gates;
    }

    @org.springframework.beans.factory.annotation.Autowired
    void setDebugContinuationGuard(DebugContinuationTxService continuationTx) {
        this.continuationTx = continuationTx;
    }

    // Serialize application workspace writes with finalization; repository reads use short transactions.
    public SaveRunFileResult saveFile(UUID runId, String path, String content, String baseHash) {
        return workflowLocks.withLock(runId, () -> saveFileLocked(runId, path, content, baseHash));
    }

    private SaveRunFileResult saveFileLocked(UUID runId, String path, String content, String baseHash) {
        if (continuationTx != null) continuationTx.requireNoPendingGitRestore(runId);
        RunEntity run = runRepository.findById(runId)
                .orElseThrow(() -> new NotFoundException("Run not found: " + runId));
        if (run.getStatus().isTerminal()) {
            throw new ForbiddenException("run_terminal: workspace is read-only for a finished run");
        }
        gates.findFirstByRunIdAndStatusInOrderByOpenedAtDesc(runId, List.of(
                GateStatus.AWAITING_ASSIGNEE_DECISION, GateStatus.REVIEW_IN_PROGRESS,
                GateStatus.AWAITING_FINAL_ASSIGNEE_DECISION))
                .filter(gate -> gate.getGateKind() == GateKind.HUMAN_APPROVAL)
                .ifPresent(approvalContract::requireNoFinalizationIntent);
        String sanitized = gitReviewCore.sanitizePath(path);
        if (RunCodePathVisibility.isHidden(sanitized)) {
            throw new NotFoundException("File not found: " + sanitized);
        }
        Path projectRoot = runWorkspacePaths.resolveProjectRoot(run);
        Path resolved = resolveWorkspacePath(run, projectRoot, sanitized);
        if (run.getStatus().blocksWorkspaceEdit()) {
            throw new ConflictException("workspace_busy: run is executing or queued for an AI node");
        }
        Path runScope = runWorkspacePaths.resolveRunScopeRoot(runWorkspacePaths.resolveRunWorkspaceRoot(run));
        if (AiClarificationPaths.resolvesToServicePath(runScope, resolved)) {
            throw new NotFoundException("File not found: " + sanitized);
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
        return new SaveRunFileResult(newHash);
    }

    private Path resolveWorkspacePath(RunEntity run, Path projectRoot, String sanitized) {
        Path runRoot = runWorkspacePaths.resolveRunWorkspaceRoot(run);
        Path workspacePath = runRoot.resolve(sanitized).normalize();
        if (!workspacePath.startsWith(runRoot)) {
            throw new ValidationException("path escapes workspace root");
        }
        if (workspacePort.exists(workspacePath)) {
            return workspacePath;
        }
        Path projectPath = projectRoot.resolve(sanitized).normalize();
        if (!projectPath.startsWith(projectRoot)) {
            throw new ValidationException("path escapes repository root");
        }
        return projectPath;
    }
}
