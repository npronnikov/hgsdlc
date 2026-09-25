package ru.hgd.sdlc.application.execution.support;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.result.CommandResult;
import ru.hgd.sdlc.application.execution.service.RunStepService;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.nio.file.Files;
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
    private final AuditTxService auditTxService;
    private final RunRepositoryWorkspaceService runRepositoryWorkspaceService;

    @Autowired
    public RevisitWorkspaceService(
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            RunGitCommandRunner gitCommandRunner,
            RunWorkspacePaths runWorkspacePaths,
            JsonPayloads jsonPayloads,
            AuditTxService auditTxService,
            RunRepositoryWorkspaceService runRepositoryWorkspaceService
    ) {
        this.nodeExecutionRepository = nodeExecutionRepository;
        this.gitCommandRunner = gitCommandRunner;
        this.runWorkspacePaths = runWorkspacePaths;
        this.jsonPayloads = jsonPayloads;
        this.auditTxService = auditTxService;
        this.runRepositoryWorkspaceService = runRepositoryWorkspaceService;
    }

    public RevisitWorkspaceService(
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            RunGitCommandRunner gitCommandRunner,
            RunWorkspacePaths runWorkspacePaths,
            JsonPayloads jsonPayloads
    ) {
        this(
                nodeExecutionRepository,
                gitCommandRunner,
                runWorkspacePaths,
                jsonPayloads,
                null,
                null
        );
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
        String nodeKind = TextUtil.normalize(failedExecution.getNodeKind());
        if (!"ai".equals(nodeKind) && !"command".equals(nodeKind)) {
            throw new ValidationException("Manual retry rollback requires AI or command execution");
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

        List<java.util.Map<String, Object>> restoredRepositories = restoreRepositoriesFromCheckpoint(
                run, targetExecution, preAttemptSha, checkpointRef, operationRoot, targetNodeId);

        List<NodeExecutionEntity> downstreamExecutions = findDownstreamExecutions(
                run.getId(),
                targetExecution.getId(),
                sourceNodeExecutionId
        );
        Set<String> invalidatedNodeIds = new LinkedHashSet<>();
        List<UUID> invalidatedExecutionIds = new ArrayList<>();
        if (!downstreamExecutions.isEmpty()) {
            for (NodeExecutionEntity downstreamExecution : downstreamExecutions) {
                deleteDownstreamCheckpointRefs(run, downstreamExecution, operationRoot, preAttemptSha, targetNodeId);
                downstreamExecution.setPreAttemptSha(null);
                downstreamExecution.setCheckpointRef(null);
                downstreamExecution.setPreAttemptCreatedAt(null);
                invalidatedExecutionIds.add(downstreamExecution.getId());
                invalidatedNodeIds.add(downstreamExecution.getNodeId());
            }
            nodeExecutionRepository.saveAll(downstreamExecutions);
        }
        appendRestoreAudit(run, targetExecution.getId(), targetNodeId, restoredRepositories);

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

        List<java.util.Map<String, Object>> restoredRepositories = restoreRepositoriesFromCheckpoint(
                run, targetExecution, preAttemptSha, checkpointRef, operationRoot, targetNodeId);

        List<NodeExecutionEntity> downstreamExecutions = findDownstreamExecutions(
                run.getId(),
                targetExecution.getId(),
                sourceNodeExecutionId
        );
        Set<String> invalidatedNodeIds = new LinkedHashSet<>();
        List<UUID> invalidatedExecutionIds = new ArrayList<>();
        if (!downstreamExecutions.isEmpty()) {
            for (NodeExecutionEntity downstreamExecution : downstreamExecutions) {
                deleteDownstreamCheckpointRefs(run, downstreamExecution, operationRoot, preAttemptSha, targetNodeId);
                invalidatedExecutionIds.add(downstreamExecution.getId());
                invalidatedNodeIds.add(downstreamExecution.getNodeId());
            }
        }
        appendRestoreAudit(run, targetExecution.getId(), targetNodeId, restoredRepositories);

        return new PreparedRevisit(
                preAttemptSha,
                checkpointRef,
                invalidatedExecutionIds,
                List.copyOf(invalidatedNodeIds)
        );
    }

    private List<java.util.Map<String, Object>> restoreRepositoriesFromCheckpoint(
            RunEntity run,
            NodeExecutionEntity targetExecution,
            String primaryPreAttemptSha,
            String primaryCheckpointRef,
            Path operationRoot,
            String targetNodeId
    ) {
        List<java.util.Map<String, Object>> result = new ArrayList<>();
        List<RunRepositoryWorkspace> runRepositories = repositoriesForRun(run);
        for (RunRepositoryWorkspace repository : runRepositories) {
            Path repositoryOperationRoot = operationRoot.resolve(repository.alias());
            ensureOperationRoot(repositoryOperationRoot);
            String checkpointRef = checkpointRefFor(run, targetExecution, repository, primaryCheckpointRef);
            String restoreTarget = repository.alias().equals(runRepositories.getFirst().alias())
                    ? primaryPreAttemptSha
                    : checkpointRef;
            cleanUntrackedProjectFiles(
                    run,
                    restoreTarget,
                    targetNodeId,
                    repository.root(),
                    repositoryOperationRoot,
                    "revisit_pre_restore_clean"
            );
            restoreWorkspaceFromCheckpoint(run, restoreTarget, repository.root(), repositoryOperationRoot, targetNodeId);
            cleanUntrackedProjectFiles(
                    run,
                    restoreTarget,
                    targetNodeId,
                    repository.root(),
                    repositoryOperationRoot,
                    "revisit_clean"
            );
            result.add(jsonPayloads.mapOf(
                    "alias", repository.alias(),
                    "pre_attempt_sha", restoreTarget,
                    "checkpoint_ref", checkpointRef,
                    "project_root", repository.root().toString()
            ));
        }
        return result;
    }

    private List<RunRepositoryWorkspace> repositoriesForRun(RunEntity run) {
        if (runRepositoryWorkspaceService != null) {
            return runRepositoryWorkspaceService.repositoriesForRun(run);
        }
        return List.of(new RunRepositoryWorkspace(
                run.getId(),
                RunWorkspacePaths.PRIMARY_REPOSITORY_SLUG,
                runWorkspacePaths.resolveProjectRoot(run),
                null,
                run.getTargetBranch(),
                run.getWorkBranch(),
                run.getBaseHeadSha()
        ));
    }

    private String checkpointRefFor(
            RunEntity run,
            NodeExecutionEntity execution,
            RunRepositoryWorkspace repository,
            String primaryCheckpointRef
    ) {
        RunRepositoryWorkspace defaultRepository = repositoriesForRun(run).getFirst();
        if (repository.alias().equals(defaultRepository.alias()) && TextUtil.trimToNull(primaryCheckpointRef) != null) {
            return primaryCheckpointRef;
        }
        return "refs/hgdlc/checkpoints/" + run.getId() + "/" + execution.getNodeId()
                + "/" + repository.alias() + "/base";
    }

    private void deleteDownstreamCheckpointRefs(
            RunEntity run,
            NodeExecutionEntity downstreamExecution,
            Path operationRoot,
            String preAttemptSha,
            String targetNodeId
    ) {
        for (RunRepositoryWorkspace repository : repositoriesForRun(run)) {
            String downstreamRef = checkpointRefFor(
                    run,
                    downstreamExecution,
                    repository,
                    TextUtil.trimToNull(downstreamExecution.getCheckpointRef())
            );
            deleteHiddenCheckpointRefIfExists(
                    run.getId(),
                    downstreamRef,
                    repository.root(),
                    operationRoot.resolve(repository.alias()),
                    preAttemptSha,
                    targetNodeId
            );
        }
    }

    private void appendRestoreAudit(
            RunEntity run,
            UUID executionId,
            String targetNodeId,
            List<java.util.Map<String, Object>> repositories
    ) {
        if (auditTxService == null) {
            return;
        }
        auditTxService.appendAudit(
                run.getId(),
                executionId,
                null,
                "revisit_workspace_restored",
                ActorType.SYSTEM,
                "runtime",
                jsonPayloads.mapOf(
                        "target_node_id", targetNodeId,
                        "repositories", repositories
                )
        );
    }

    private void ensureOperationRoot(Path operationRoot) {
        try {
            Files.createDirectories(operationRoot);
        } catch (IOException ex) {
            throw new RunStepService.NodeFailureException(
                    "REVISIT_WORKSPACE_RESET_FAILED",
                    "Failed to prepare revisit operation directory",
                    false
            );
        }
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
