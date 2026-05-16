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
import java.util.List;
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

    public String apply(RunEntity run, String targetNodeId, boolean keepChanges) {
        if (keepChanges) {
            return null;
        }
        NodeExecutionEntity targetExecution = nodeExecutionRepository
                .findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(run.getId(), targetNodeId)
                .orElseThrow(() -> new ValidationException(
                        "PRE_ATTEMPT_SHA_NOT_FOUND: execution not found for node " + targetNodeId
                ));
        String preAttemptSha = TextUtil.trimToNull(targetExecution.getPreAttemptSha());
        if (preAttemptSha == null) {
            throw new ValidationException(
                    "PRE_ATTEMPT_SHA_NOT_FOUND: pre-attempt checkpoint is missing for node " + targetNodeId
            );
        }

        Path operationRoot = runWorkspacePaths.resolveRunScopeRoot(runWorkspacePaths.resolveRunWorkspaceRoot(run))
                .resolve(".runtime")
                .resolve("revisit-reset");
        Path workingDirectory = runWorkspacePaths.resolveProjectScopeRoot(runWorkspacePaths.resolveRunWorkspaceRoot(run));

        CommandResult resetResult = runGitCommand(
                run.getId(),
                List.of("git", "reset", "--hard", preAttemptSha),
                workingDirectory,
                operationRoot.resolve("revisit_reset.stdout.log"),
                operationRoot.resolve("revisit_reset.stderr.log")
        );
        ensureCommandSuccess("git reset --hard", preAttemptSha, targetNodeId, resetResult);

        CommandResult cleanResult = runGitCommand(
                run.getId(),
                List.of("git", "clean", "-fd"),
                workingDirectory,
                operationRoot.resolve("revisit_clean.stdout.log"),
                operationRoot.resolve("revisit_clean.stderr.log")
        );
        ensureCommandSuccess("git clean -fd", preAttemptSha, targetNodeId, cleanResult);

        return preAttemptSha;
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
        throw new RunStepService.NodeFailureException(
                "REVISIT_WORKSPACE_RESET_FAILED",
                operation + " failed for pre-attempt sha " + preAttemptSha,
                false,
                jsonPayloads.mapOf(
                        "target_node_id", targetNodeId,
                        "pre_attempt_sha", preAttemptSha,
                        "stdout", TextUtil.truncate(result.stdout(), 4000),
                        "stderr", TextUtil.truncate(result.stderr(), 4000)
                )
        );
    }
}
