package ru.hgd.sdlc.application.execution.support;

import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.result.CommandResult;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

@Service
public class GateApproveCommitService {
    private static final int MAX_GATE_COMMENT_LENGTH = 400;

    private final RunGitCommandRunner gitCommandRunner;
    private final RunWorkspacePaths runWorkspacePaths;
    private final SettingsService settingsService;

    public GateApproveCommitService(
            RunGitCommandRunner gitCommandRunner,
            RunWorkspacePaths runWorkspacePaths,
            SettingsService settingsService
    ) {
        this.gitCommandRunner = gitCommandRunner;
        this.runWorkspacePaths = runWorkspacePaths;
        this.settingsService = settingsService;
    }

    public String commitApprove(RunEntity run, GateInstanceEntity gate, String comment, String approverUsername) {
        Path operationRoot = runWorkspacePaths.resolveRunScopeRoot(runWorkspacePaths.resolveRunWorkspaceRoot(run))
                .resolve(".runtime")
                .resolve("gate-approve")
                .resolve(gate.getId().toString());
        Path workingDirectory = runWorkspacePaths.resolveProjectRoot(run);
        ensureGitIdentity(run.getId(), workingDirectory, operationRoot);

        ensureSuccess("git add -A", runGit(
                run.getId(),
                List.of("git", "add", "-A", "--", ".", ":(top,exclude).hgsdlc/**"),
                workingDirectory,
                operationRoot,
                "approve_add"
        ));

        String message = buildApproveCommitMessage(run, gate, comment, approverUsername);
        CommandResult commitResult = runGit(
                run.getId(),
                List.of("git", "commit", "--allow-empty", "-m", message),
                workingDirectory,
                operationRoot,
                "approve_commit"
        );
        ensureSuccess("git commit", commitResult);

        CommandResult shaResult = runGit(
                run.getId(),
                List.of("git", "rev-parse", "--verify", "HEAD"),
                workingDirectory,
                operationRoot,
                "approve_rev_parse"
        );
        ensureSuccess("git rev-parse", shaResult);
        String commitSha = TextUtil.trimToNull(shaResult.stdout());
        if (commitSha == null) {
            throw new ValidationException("Failed to resolve approve commit sha");
        }
        return commitSha.split("\\R", 2)[0].trim();
    }

    private void ensureGitIdentity(UUID runId, Path workingDirectory, Path operationRoot) {
        SettingsService.RuntimeSettings settings = settingsService.getRuntimeSettings();
        String localUser = TextUtil.trimToNull(settings.localGitUsername());
        String localEmail = TextUtil.trimToNull(settings.localGitEmail());
        if (localUser == null || localEmail == null) {
            throw new ValidationException("Runtime local git identity is empty");
        }
        ensureSuccess("git config user.name", runGit(
                runId,
                List.of("git", "config", "user.name", localUser),
                workingDirectory,
                operationRoot,
                "approve_config_user_name"
        ));
        ensureSuccess("git config user.email", runGit(
                runId,
                List.of("git", "config", "user.email", localEmail),
                workingDirectory,
                operationRoot,
                "approve_config_user_email"
        ));
    }

    private CommandResult runGit(
            UUID runId,
            List<String> command,
            Path workingDirectory,
            Path operationRoot,
            String operationName
    ) {
        Path stdoutPath = operationRoot.resolve(operationName + ".stdout.log");
        Path stderrPath = operationRoot.resolve(operationName + ".stderr.log");
        try {
            return gitCommandRunner.runGitCommand(runId, command, workingDirectory, stdoutPath, stderrPath);
        } catch (IOException ex) {
            throw new ValidationException("Approve git command failed: " + operationName);
        }
    }

    private void ensureSuccess(String operation, CommandResult result) {
        if (result.exitCode() == 0) {
            return;
        }
        String errorMessage = TextUtil.trimToNull(result.stderr());
        if (errorMessage == null) {
            errorMessage = TextUtil.trimToNull(result.stdout());
        }
        throw new ValidationException(
                operation + " failed: "
                        + TextUtil.truncate(errorMessage, 1000)
        );
    }

    private String buildApproveCommitMessage(
            RunEntity run,
            GateInstanceEntity gate,
            String comment,
            String approverUsername
    ) {
        StringBuilder message = new StringBuilder();
        message.append("hgdlc(approve): gate=").append(gate.getId()).append(" run=").append(run.getId()).append("\n\n")
                .append("Gate-Id: ").append(gate.getId()).append('\n')
                .append("Run-Id: ").append(run.getId()).append('\n')
                .append("Decision: approve");
        String normalizedApproverUsername = TextUtil.trimToNull(approverUsername);
        if (normalizedApproverUsername != null) {
            message.append('\n').append("Approved-By: ").append(normalizedApproverUsername);
        }
        String normalizedComment = normalizeGateComment(comment);
        if (normalizedComment != null) {
            message.append("\n\nGate-Comment:\n").append(normalizedComment);
        }
        return message.toString();
    }

    private String normalizeGateComment(String comment) {
        String trimmed = TextUtil.trimToNull(comment);
        if (trimmed == null) {
            return null;
        }
        String normalized = trimmed.replace("\r\n", "\n").replace('\r', '\n');
        normalized = TextUtil.truncate(normalized, MAX_GATE_COMMENT_LENGTH);
        return TextUtil.trimToNull(normalized);
    }
}
