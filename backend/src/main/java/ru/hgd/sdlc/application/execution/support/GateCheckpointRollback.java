package ru.hgd.sdlc.application.execution.support;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.RuntimeStepTxService;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.result.CommandResult;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

@Component
public class GateCheckpointRollback {

    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final RunGitCommandRunner gitCommandRunner;
    private final RunWorkspacePaths runWorkspacePaths;
    private final RuntimeStepTxService runtimeStepTxService;
    private final JsonPayloads jsonPayloads;

    public GateCheckpointRollback(
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            RunGitCommandRunner gitCommandRunner,
            RunWorkspacePaths runWorkspacePaths,
            RuntimeStepTxService runtimeStepTxService,
            JsonPayloads jsonPayloads
    ) {
        this.nodeExecutionRepository = nodeExecutionRepository;
        this.gitCommandRunner = gitCommandRunner;
        this.runWorkspacePaths = runWorkspacePaths;
        this.runtimeStepTxService = runtimeStepTxService;
        this.jsonPayloads = jsonPayloads;
    }

    public void rollback(RunEntity run, String reworkTargetNodeId, UUID gateId) {
        NodeExecutionEntity targetExecution = nodeExecutionRepository
                .findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(run.getId(), reworkTargetNodeId)
                .orElseThrow(() -> new ValidationException(
                        "CHECKPOINT_NOT_FOUND_FOR_REWORK: execution not found for node " + reworkTargetNodeId
                ));

        String checkpointCommitSha = TextUtil.trimToNull(targetExecution.getCheckpointCommitSha());
        if (!targetExecution.isCheckpointEnabled() || checkpointCommitSha == null) {
            throw new ValidationException(
                    "CHECKPOINT_NOT_FOUND_FOR_REWORK: checkpoint is missing for node " + reworkTargetNodeId
            );
        }

        Path operationRoot = runWorkspacePaths.resolveRunScopeRoot(runWorkspacePaths.resolveRunWorkspaceRoot(run))
                .resolve(".runtime").resolve("rework-reset");
        Path workingDirectory = runWorkspacePaths.resolveProjectScopeRoot(runWorkspacePaths.resolveRunWorkspaceRoot(run));

        CommandResult resetResult;
        CommandResult cleanResult;
        try {
            resetResult = gitCommandRunner.runGitCommand(
                    run.getId(),
                    List.of("git", "reset", "--hard", checkpointCommitSha),
                    workingDirectory,
                    operationRoot.resolve("checkpoint_reset.stdout.log"),
                    operationRoot.resolve("checkpoint_reset.stderr.log")
            );
            cleanResult = gitCommandRunner.runGitCommand(
                    run.getId(),
                    List.of("git", "clean", "-fd"),
                    workingDirectory,
                    operationRoot.resolve("checkpoint_clean.stdout.log"),
                    operationRoot.resolve("checkpoint_clean.stderr.log")
            );
        } catch (IOException ex) {
            runtimeStepTxService.appendAudit(
                    run.getId(), null, gateId, "checkpoint_reset_failed",
                    ActorType.SYSTEM, "runtime",
                    jsonPayloads.mapOf(
                            "rework_target_node_id", reworkTargetNodeId,
                            "checkpoint_commit_sha", checkpointCommitSha,
                            "error", ex.getMessage()
                    )
            );
            throw new ValidationException(
                    "REWORK_RESET_FAILED: git reset --hard failed for checkpoint " + checkpointCommitSha
            );
        }

        if (resetResult.exitCode() != 0) {
            runtimeStepTxService.appendAudit(
                    run.getId(), null, gateId, "checkpoint_reset_failed",
                    ActorType.SYSTEM, "runtime",
                    jsonPayloads.mapOf(
                            "rework_target_node_id", reworkTargetNodeId,
                            "checkpoint_commit_sha", checkpointCommitSha,
                            "stdout", TextUtil.truncate(resetResult.stdout(), 4000),
                            "stderr", TextUtil.truncate(resetResult.stderr(), 4000)
                    )
            );
            throw new ValidationException(
                    "REWORK_RESET_FAILED: git reset --hard failed for checkpoint " + checkpointCommitSha
            );
        }
        if (cleanResult.exitCode() != 0) {
            runtimeStepTxService.appendAudit(
                    run.getId(), null, gateId, "checkpoint_reset_failed",
                    ActorType.SYSTEM, "runtime",
                    jsonPayloads.mapOf(
                            "phase", "clean",
                            "rework_target_node_id", reworkTargetNodeId,
                            "checkpoint_commit_sha", checkpointCommitSha,
                            "stdout", TextUtil.truncate(cleanResult.stdout(), 4000),
                            "stderr", TextUtil.truncate(cleanResult.stderr(), 4000)
                    )
            );
            throw new ValidationException(
                    "REWORK_RESET_FAILED: git clean -fd failed after reset for checkpoint " + checkpointCommitSha
            );
        }

        runtimeStepTxService.appendAudit(
                run.getId(), null, gateId, "checkpoint_reset_applied",
                ActorType.SYSTEM, "runtime",
                jsonPayloads.mapOf(
                        "rework_target_node_id", reworkTargetNodeId,
                        "checkpoint_commit_sha", checkpointCommitSha,
                        "reset_stdout", TextUtil.truncate(resetResult.stdout(), 4000),
                        "reset_stderr", TextUtil.truncate(resetResult.stderr(), 4000),
                        "clean_stdout", TextUtil.truncate(cleanResult.stdout(), 4000),
                        "clean_stderr", TextUtil.truncate(cleanResult.stderr(), 4000)
                )
        );
    }
}
