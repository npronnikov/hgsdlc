package ru.hgd.sdlc.application.execution.support;

import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.result.CommandResult;
import ru.hgd.sdlc.application.execution.service.RunStepService;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
public class RevisitWorkspaceService {

    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final RunGitCommandRunner gitCommandRunner;
    private final RunWorkspacePaths runWorkspacePaths;
    private final JsonPayloads jsonPayloads;

    public RevisitWorkspaceService(
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            RunGitCommandRunner gitCommandRunner,
            RunWorkspacePaths runWorkspacePaths,
            JsonPayloads jsonPayloads
    ) {
        this.nodeExecutionRepository = nodeExecutionRepository;
        this.gitCommandRunner = gitCommandRunner;
        this.runWorkspacePaths = runWorkspacePaths;
        this.jsonPayloads = jsonPayloads;
    }

    public RevisitWorkspaceResult apply(
            RunEntity run,
            UUID sourceNodeExecutionId,
            String targetNodeId,
            boolean keepChanges
    ) {
        NodeExecutionEntity targetExecution = nodeExecutionRepository
                .findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(run.getId(), targetNodeId)
                .orElseThrow(() -> new ValidationException(
                        "PRE_ATTEMPT_SHA_NOT_FOUND: execution not found for node " + targetNodeId
                ));
        return rollbackToExecution(run, targetExecution, sourceNodeExecutionId, targetNodeId, keepChanges);
    }

    public PreparedRevisit prepareRevisit(
            RunEntity run,
            UUID sourceNodeExecutionId,
            String targetNodeId,
            boolean keepChanges
    ) {
        NodeExecutionEntity targetExecution = nodeExecutionRepository
                .findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(run.getId(), targetNodeId)
                .orElseThrow(() -> new ValidationException(
                        "PRE_ATTEMPT_SHA_NOT_FOUND: execution not found for node " + targetNodeId
                ));
        return prepareRollbackToExecution(run, targetExecution, sourceNodeExecutionId, targetNodeId, keepChanges);
    }

    public RevisitWorkspaceResult rollbackFailedExecution(RunEntity run, UUID failedExecutionId) {
        NodeExecutionEntity failedExecution = nodeExecutionRepository.findById(failedExecutionId)
                .orElseThrow(() -> new ValidationException("Failed execution not found: " + failedExecutionId));
        if (!"ai".equals(TextUtil.normalize(failedExecution.getNodeKind()))) {
            throw new ValidationException("Manual retry rollback requires AI execution");
        }
        return rollbackToExecution(run, failedExecution, failedExecutionId, failedExecution.getNodeId(), false);
    }

    private RevisitWorkspaceResult rollbackToExecution(
            RunEntity run,
            NodeExecutionEntity targetExecution,
            UUID sourceNodeExecutionId,
            String targetNodeId,
            boolean keepChanges
    ) {
        if (keepChanges) {
            return new RevisitWorkspaceResult(null, null, List.of(), List.of());
        }
        String preAttemptSha = TextUtil.trimToNull(targetExecution.getPreAttemptSha());
        String checkpointRef = TextUtil.trimToNull(targetExecution.getCheckpointRef());
        if (preAttemptSha == null) {
            throw new ValidationException(
                    "PRE_ATTEMPT_SHA_NOT_FOUND: pre-attempt checkpoint is missing for node " + targetNodeId
            );
        }

        Path operationRoot = runWorkspacePaths.resolveRunScopeRoot(runWorkspacePaths.resolveRunWorkspaceRoot(run))
                .resolve(".runtime")
                .resolve("revisit-reset");
        Path workingDirectory = runWorkspacePaths.resolveProjectScopeRoot(runWorkspacePaths.resolveRunWorkspaceRoot(run));

        cleanUntrackedProjectFiles(run, preAttemptSha, targetNodeId, workingDirectory, operationRoot, "revisit_pre_restore_clean");
        restoreWorkspaceFromCheckpoint(run, preAttemptSha, workingDirectory, operationRoot, targetNodeId);
        cleanUntrackedProjectFiles(run, preAttemptSha, targetNodeId, workingDirectory, operationRoot, "revisit_clean");

        List<NodeExecutionEntity> downstreamExecutions = findDownstreamExecutions(
                run.getId(),
                targetExecution.getId(),
                sourceNodeExecutionId
        );
        Set<String> invalidatedNodeIds = new LinkedHashSet<>();
        List<UUID> invalidatedExecutionIds = new ArrayList<>();
        if (!downstreamExecutions.isEmpty()) {
            for (NodeExecutionEntity downstreamExecution : downstreamExecutions) {
                String downstreamRef = TextUtil.trimToNull(downstreamExecution.getCheckpointRef());
                if (downstreamRef == null) {
                    downstreamRef = "refs/hgdlc/checkpoints/" + run.getId()
                            + "/" + downstreamExecution.getNodeId() + "/base";
                }
                deleteHiddenCheckpointRefIfExists(
                        run.getId(),
                        downstreamRef,
                        workingDirectory,
                        operationRoot,
                        preAttemptSha,
                        targetNodeId
                );
                downstreamExecution.setPreAttemptSha(null);
                downstreamExecution.setCheckpointRef(null);
                downstreamExecution.setPreAttemptCreatedAt(null);
                invalidatedExecutionIds.add(downstreamExecution.getId());
                invalidatedNodeIds.add(downstreamExecution.getNodeId());
            }
            nodeExecutionRepository.saveAll(downstreamExecutions);
        }

        return new RevisitWorkspaceResult(
                preAttemptSha,
                checkpointRef,
                invalidatedExecutionIds,
                List.copyOf(invalidatedNodeIds)
        );
    }

    private PreparedRevisit prepareRollbackToExecution(
            RunEntity run,
            NodeExecutionEntity targetExecution,
            UUID sourceNodeExecutionId,
            String targetNodeId,
            boolean keepChanges
    ) {
        if (keepChanges) {
            return new PreparedRevisit(null, null, List.of(), List.of());
        }
        String preAttemptSha = TextUtil.trimToNull(targetExecution.getPreAttemptSha());
        String checkpointRef = TextUtil.trimToNull(targetExecution.getCheckpointRef());
        if (preAttemptSha == null) {
            throw new ValidationException(
                    "PRE_ATTEMPT_SHA_NOT_FOUND: pre-attempt checkpoint is missing for node " + targetNodeId
            );
        }

        Path operationRoot = runWorkspacePaths.resolveRunScopeRoot(runWorkspacePaths.resolveRunWorkspaceRoot(run))
                .resolve(".runtime")
                .resolve("revisit-reset");
        Path workingDirectory = runWorkspacePaths.resolveProjectScopeRoot(runWorkspacePaths.resolveRunWorkspaceRoot(run));

        cleanUntrackedProjectFiles(run, preAttemptSha, targetNodeId, workingDirectory, operationRoot, "revisit_pre_restore_clean");
        restoreWorkspaceFromCheckpoint(run, preAttemptSha, workingDirectory, operationRoot, targetNodeId);
        cleanUntrackedProjectFiles(run, preAttemptSha, targetNodeId, workingDirectory, operationRoot, "revisit_clean");

        List<NodeExecutionEntity> downstreamExecutions = findDownstreamExecutions(
                run.getId(),
                targetExecution.getId(),
                sourceNodeExecutionId
        );
        Set<String> invalidatedNodeIds = new LinkedHashSet<>();
        List<UUID> invalidatedExecutionIds = new ArrayList<>();
        if (!downstreamExecutions.isEmpty()) {
            for (NodeExecutionEntity downstreamExecution : downstreamExecutions) {
                String downstreamRef = TextUtil.trimToNull(downstreamExecution.getCheckpointRef());
                if (downstreamRef == null) {
                    downstreamRef = "refs/hgdlc/checkpoints/" + run.getId()
                            + "/" + downstreamExecution.getNodeId() + "/base";
                }
                deleteHiddenCheckpointRefIfExists(
                        run.getId(),
                        downstreamRef,
                        workingDirectory,
                        operationRoot,
                        preAttemptSha,
                        targetNodeId
                );
                invalidatedExecutionIds.add(downstreamExecution.getId());
                invalidatedNodeIds.add(downstreamExecution.getNodeId());
            }
        }

        return new PreparedRevisit(
                preAttemptSha,
                checkpointRef,
                invalidatedExecutionIds,
                List.copyOf(invalidatedNodeIds)
        );
    }

    private void restoreWorkspaceFromCheckpoint(
            RunEntity run,
            String checkpointSha,
            Path workingDirectory,
            Path operationRoot,
            String targetNodeId
    ) {
        CommandResult restoreResult = runGitCommand(
                run.getId(),
                List.of("git", "checkout", checkpointSha, "--", "."),
                workingDirectory,
                operationRoot.resolve("revisit_restore.stdout.log"),
                operationRoot.resolve("revisit_restore.stderr.log")
        );
        ensureCommandSuccess("git checkout checkpoint", checkpointSha, targetNodeId, restoreResult);

        ensureStillOnWorkBranch(run, checkpointSha, workingDirectory, operationRoot, targetNodeId);
    }

    private void cleanUntrackedProjectFiles(
            RunEntity run,
            String preAttemptSha,
            String targetNodeId,
            Path workingDirectory,
            Path operationRoot,
            String logPrefix
    ) {
        CommandResult cleanResult = runGitCommand(
                run.getId(),
                gitCleanCommand(run, workingDirectory),
                workingDirectory,
                operationRoot.resolve(logPrefix + ".stdout.log"),
                operationRoot.resolve(logPrefix + ".stderr.log")
        );
        ensureCommandSuccess("git clean -fd", preAttemptSha, targetNodeId, cleanResult);
    }

    private List<String> gitCleanCommand(RunEntity run, Path workingDirectory) {
        if (workingDirectory.equals(runWorkspacePaths.resolveRunWorkspaceRoot(run))) {
            return List.of("git", "clean", "-fd", "-e", ".hgsdlc/");
        }
        return List.of("git", "clean", "-fd");
    }

    private void ensureStillOnWorkBranch(
            RunEntity run,
            String checkpointSha,
            Path workingDirectory,
            Path operationRoot,
            String targetNodeId
    ) {
        CommandResult branchResult = runGitCommand(
                run.getId(),
                List.of("git", "rev-parse", "--abbrev-ref", "HEAD"),
                workingDirectory,
                operationRoot.resolve("revisit_branch.stdout.log"),
                operationRoot.resolve("revisit_branch.stderr.log")
        );
        ensureCommandSuccess("git rev-parse --abbrev-ref HEAD", checkpointSha, targetNodeId, branchResult);
        String branchName = TextUtil.trimToNull(branchResult.stdout());
        if (!run.getWorkBranch().equals(branchName)) {
            throw new RunStepService.NodeFailureException(
                    "REVISIT_WORKSPACE_RESET_FAILED",
                    "Rollback left work branch context: expected " + run.getWorkBranch() + ", actual " + branchName,
                    false,
                    jsonPayloads.mapOf(
                            "target_node_id", targetNodeId,
                            "pre_attempt_sha", checkpointSha,
                            "expected_work_branch", run.getWorkBranch(),
                            "actual_work_branch", branchName
                    )
            );
        }
    }

    private List<NodeExecutionEntity> findDownstreamExecutions(
            UUID runId,
            UUID targetExecutionId,
            UUID sourceNodeExecutionId
    ) {
        List<NodeExecutionEntity> executions = nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(runId);
        int targetIndex = indexOfExecution(executions, targetExecutionId);
        if (targetIndex < 0) {
            return List.of();
        }
        int sourceIndex = indexOfExecution(executions, sourceNodeExecutionId);
        int upperExclusive = sourceIndex >= 0 ? sourceIndex + 1 : executions.size();
        if (targetIndex + 1 >= upperExclusive) {
            return List.of();
        }
        return new ArrayList<>(executions.subList(targetIndex + 1, upperExclusive));
    }

    private int indexOfExecution(List<NodeExecutionEntity> executions, UUID executionId) {
        if (executionId == null) {
            return -1;
        }
        for (int i = 0; i < executions.size(); i++) {
            if (executionId.equals(executions.get(i).getId())) {
                return i;
            }
        }
        return -1;
    }

    private void deleteHiddenCheckpointRefIfExists(
            UUID runId,
            String ref,
            Path workingDirectory,
            Path operationRoot,
            String preAttemptSha,
            String targetNodeId
    ) {
        CommandResult resolveResult = runGitCommand(
                runId,
                List.of("git", "rev-parse", "--verify", ref + "^{commit}"),
                workingDirectory,
                operationRoot.resolve("revisit_ref_resolve.stdout.log"),
                operationRoot.resolve("revisit_ref_resolve.stderr.log")
        );
        if (resolveResult.exitCode() != 0) {
            return;
        }
        CommandResult deleteResult = runGitCommand(
                runId,
                List.of("git", "update-ref", "-d", ref),
                workingDirectory,
                operationRoot.resolve("revisit_ref_delete.stdout.log"),
                operationRoot.resolve("revisit_ref_delete.stderr.log")
        );
        ensureCommandSuccess("git update-ref -d", preAttemptSha, targetNodeId, deleteResult);
    }

    private CommandResult runGitCommand(
            UUID runId,
            List<String> command,
            Path workingDirectory,
            Path stdoutPath,
            Path stderrPath
    ) {
        try {
            return gitCommandRunner.runGitCommand(runId, command, workingDirectory, stdoutPath, stderrPath);
        } catch (IOException ex) {
            throw new RunStepService.NodeFailureException(
                    "REVISIT_WORKSPACE_RESET_FAILED",
                    "Revisit workspace reset failed: " + ex.getMessage(),
                    false
            );
        }
    }

    private void ensureCommandSuccess(
            String operation,
            String preAttemptSha,
            String targetNodeId,
            CommandResult result
    ) {
        if (result.exitCode() == 0) {
            return;
        }
        String detail = TextUtil.truncate(TextUtil.trimToNull(result.stderr()), 500);
        if (detail == null) {
            detail = TextUtil.truncate(TextUtil.trimToNull(result.stdout()), 500);
        }
        throw new RunStepService.NodeFailureException(
                "REVISIT_WORKSPACE_RESET_FAILED",
                operation + " failed for pre-attempt sha " + preAttemptSha
                        + (detail == null ? "" : ": " + detail),
                false,
                jsonPayloads.mapOf(
                        "target_node_id", targetNodeId,
                        "pre_attempt_sha", preAttemptSha,
                        "stdout", TextUtil.truncate(result.stdout(), 4000),
                        "stderr", TextUtil.truncate(result.stderr(), 4000)
                )
        );
    }

    public record RevisitWorkspaceResult(
            String preAttemptSha,
            String checkpointRef,
            List<UUID> invalidatedExecutionIds,
            List<String> invalidatedNodeIds
    ) {
    }

    public record PreparedRevisit(
            String preAttemptSha,
            String checkpointRef,
            List<UUID> invalidatedExecutionIds,
            List<String> invalidatedNodeIds
    ) {
    }
}
