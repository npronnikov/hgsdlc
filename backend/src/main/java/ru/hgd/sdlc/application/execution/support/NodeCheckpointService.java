package ru.hgd.sdlc.application.execution.support;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.result.CommandResult;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.service.RunStepService;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Set;

@Component
public class NodeCheckpointService {

    private final RunGitCommandRunner gitCommandRunner;
    private final NodeExecutionTxService nodeExecutionTxService;
    private final AuditTxService auditTxService;
    private final RunWorkspacePaths runWorkspacePaths;
    private final SettingsService settingsService;
    private final ClockPort clockPort;
    private final JsonPayloads jsonPayloads;

    public NodeCheckpointService(
            RunGitCommandRunner gitCommandRunner,
            NodeExecutionTxService nodeExecutionTxService,
            AuditTxService auditTxService,
            RunWorkspacePaths runWorkspacePaths,
            SettingsService settingsService,
            ClockPort clockPort,
            JsonPayloads jsonPayloads
    ) {
        this.gitCommandRunner = gitCommandRunner;
        this.nodeExecutionTxService = nodeExecutionTxService;
        this.auditTxService = auditTxService;
        this.runWorkspacePaths = runWorkspacePaths;
        this.settingsService = settingsService;
        this.clockPort = clockPort;
        this.jsonPayloads = jsonPayloads;
    }

    public void createCheckpointBeforeExecution(
            RunEntity run,
            NodeModel node,
            NodeExecutionEntity execution,
            String nodeKind) {
        if (!Boolean.TRUE.equals(node.getCheckpointBeforeRun())) {
            return;
        }
        if (!Set.of(NodeKind.AI, NodeKind.COMMAND).contains(nodeKind)) {
            return;
        }

        Path operationRoot = runWorkspacePaths.resolveNodeExecutionRoot(run, execution);
        Path workingDirectory = runWorkspacePaths.resolveProjectRoot(run);
        String checkpointCommitMessage = "checkpoint:" + node.getId() + ":" + execution.getId();
        configureCheckpointGitIdentity(run, execution, workingDirectory, operationRoot);

        CommandResult addResult = runGitCommand(run, execution, "checkpoint_add",
                List.of("git", "add", "-A"), workingDirectory, operationRoot);
        ensureGitCommandSuccess("checkpoint add", addResult);

        CommandResult commitResult = runGitCommand(run, execution, "checkpoint_commit",
                List.of("git", "commit", "--allow-empty", "-m", checkpointCommitMessage),
                workingDirectory, operationRoot);
        ensureGitCommandSuccess("checkpoint commit", commitResult);

        CommandResult shaResult = runGitCommand(run, execution, "checkpoint_rev_parse",
                List.of("git", "rev-parse", "HEAD"), workingDirectory, operationRoot);
        ensureGitCommandSuccess("checkpoint rev-parse", shaResult);

        String checkpointSha = parseCheckpointSha(shaResult.stdout());
        if (checkpointSha == null) {
            auditTxService.appendAudit(
                    run.getId(), execution.getId(), null,
                    "checkpoint_creation_failed", ActorType.SYSTEM, "runtime",
                    jsonPayloads.mapOf(
                            "phase", "rev_parse",
                            "reason", "empty_or_invalid_sha",
                            "stdout", TextUtil.truncate(shaResult.stdout(), 4000),
                            "stderr", TextUtil.truncate(shaResult.stderr(), 4000)));
            throw new RunStepService.NodeFailureException(
                    "CHECKPOINT_CREATION_FAILED",
                    "Failed to resolve checkpoint commit SHA",
                    false);
        }

        nodeExecutionTxService.markNodeExecutionCheckpoint(run.getId(), execution.getId(), checkpointSha, clockPort.now());
        auditTxService.appendAudit(
                run.getId(), execution.getId(), null,
                "checkpoint_created", ActorType.SYSTEM, "runtime",
                jsonPayloads.mapOf(
                        "checkpoint_commit_sha", checkpointSha,
                        "stdout", TextUtil.truncate(commitResult.stdout(), 4000),
                        "stderr", TextUtil.truncate(commitResult.stderr(), 4000)));
    }

    private void configureCheckpointGitIdentity(
            RunEntity run,
            NodeExecutionEntity execution,
            Path workingDirectory,
            Path operationRoot) {
        SettingsService.RuntimeSettings settings = settingsService.getRuntimeSettings();
        String localUser = TextUtil.trimToNull(settings.localGitUsername());
        String localEmail = TextUtil.trimToNull(settings.localGitEmail());
        if (localUser == null || localEmail == null) {
            throw new RunStepService.NodeFailureException(
                    "CHECKPOINT_CREATION_FAILED",
                    "Runtime local git identity is empty",
                    false);
        }

        CommandResult configNameResult = runGitCommand(run, execution, "checkpoint_config_user_name",
                List.of("git", "config", "user.name", localUser), workingDirectory, operationRoot);
        ensureGitCommandSuccess("checkpoint config user.name", configNameResult);

        CommandResult configEmailResult = runGitCommand(run, execution, "checkpoint_config_user_email",
                List.of("git", "config", "user.email", localEmail), workingDirectory, operationRoot);
        ensureGitCommandSuccess("checkpoint config user.email", configEmailResult);
    }

    private CommandResult runGitCommand(
            RunEntity run,
            NodeExecutionEntity execution,
            String operationName,
            List<String> command,
            Path workingDirectory,
            Path operationRoot) {
        Path stdoutPath = operationRoot.resolve(operationName + ".stdout.log");
        Path stderrPath = operationRoot.resolve(operationName + ".stderr.log");
        try {
            return gitCommandRunner.runGitCommand(run.getId(), command, workingDirectory, stdoutPath, stderrPath);
        } catch (IOException ex) {
            auditTxService.appendAudit(
                    run.getId(),
                    execution == null ? null : execution.getId(),
                    null,
                    "checkpoint_command_failed", ActorType.SYSTEM, "runtime",
                    jsonPayloads.mapOf(
                            "operation", operationName,
                            "command", command,
                            "error", ex.getMessage()));
            throw new RunStepService.NodeFailureException(
                    "CHECKPOINT_CREATION_FAILED",
                    "Checkpoint command failed: " + operationName,
                    false);
        }
    }

    private void ensureGitCommandSuccess(String operation, CommandResult result) {
        if (result.exitCode() == 0) {
            return;
        }
        throw new RunStepService.NodeFailureException(
                "CHECKPOINT_CREATION_FAILED",
                operation + " failed with exit code " + result.exitCode(),
                false,
                jsonPayloads.mapOf(
                        "stdout", TextUtil.truncate(result.stdout(), 4000),
                        "stderr", TextUtil.truncate(result.stderr(), 4000)));
    }

    private String parseCheckpointSha(String stdout) {
        String normalized = TextUtil.trimToNull(stdout);
        if (normalized == null) {
            return null;
        }
        String firstLine = normalized.split("\\R", 2)[0].trim();
        if (firstLine.matches("^[0-9a-fA-F]{40}$")) {
            return firstLine.toLowerCase(Locale.ROOT);
        }
        return null;
    }
}
