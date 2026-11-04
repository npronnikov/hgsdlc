package ru.hgd.sdlc.application.execution.support;

import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Autowired;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.config.GitOperationProperties;
import ru.hgd.sdlc.application.execution.result.CommandResult;
import ru.hgd.sdlc.application.execution.service.RunStepService;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Component
public class CheckpointService {

    private final RunGitCommandRunner gitCommandRunner;
    private final NodeExecutionTxService nodeExecutionTxService;
    private final AuditTxService auditTxService;
    private final RunWorkspacePaths runWorkspacePaths;
    private final SettingsService settingsService;
    private final GitOperationProperties gitOperationProperties;
    private final ClockPort clockPort;
    private final JsonPayloads jsonPayloads;
    private final RunRepositoryWorkspaceService runRepositoryWorkspaceService;

    @Autowired
    public CheckpointService(
            RunGitCommandRunner gitCommandRunner,
            NodeExecutionTxService nodeExecutionTxService,
            AuditTxService auditTxService,
            RunWorkspacePaths runWorkspacePaths,
            SettingsService settingsService,
            GitOperationProperties gitOperationProperties,
            ClockPort clockPort,
            JsonPayloads jsonPayloads,
            RunRepositoryWorkspaceService runRepositoryWorkspaceService
    ) {
        this.gitCommandRunner = gitCommandRunner;
        this.nodeExecutionTxService = nodeExecutionTxService;
        this.auditTxService = auditTxService;
        this.runWorkspacePaths = runWorkspacePaths;
        this.settingsService = settingsService;
        this.gitOperationProperties = gitOperationProperties;
        this.clockPort = clockPort;
        this.jsonPayloads = jsonPayloads;
        this.runRepositoryWorkspaceService = runRepositoryWorkspaceService;
    }

    public CheckpointService(
            RunGitCommandRunner gitCommandRunner,
            NodeExecutionTxService nodeExecutionTxService,
            AuditTxService auditTxService,
            RunWorkspacePaths runWorkspacePaths,
            SettingsService settingsService,
            GitOperationProperties gitOperationProperties,
            ClockPort clockPort,
            JsonPayloads jsonPayloads
    ) {
        this(
                gitCommandRunner,
                nodeExecutionTxService,
                auditTxService,
                runWorkspacePaths,
                settingsService,
                gitOperationProperties,
                clockPort,
                jsonPayloads,
                null
        );
    }

    public void takePreAttemptCheckpoint(RunEntity run, NodeExecutionEntity execution) {
        String nodeKind = TextUtil.normalize(TextUtil.trimToNull(execution.getNodeKind()));
        if (!"ai".equals(nodeKind) && !"command".equals(nodeKind)) {
            return;
        }
        try {
            Path nodeOperationRoot = runWorkspacePaths.resolveNodeExecutionRoot(run, execution);
            List<Map<String, Object>> repositories = new ArrayList<>();
            String primaryCheckpointSha = null;
            String primaryCheckpointRef = null;
            boolean anyCreatedNow = false;
            List<RunRepositoryWorkspace> runRepositories = repositoriesForRun(run);
            for (RunRepositoryWorkspace repository : runRepositories) {
                Path operationRoot = nodeOperationRoot.resolve("checkpoint-" + repository.alias());
                Path workingDirectory = repository.root();
                ensureOperationRoot(operationRoot);
                ensureGitRepository(run, execution, workingDirectory, operationRoot);
                configureCheckpointGitIdentity(run, execution, workingDirectory, operationRoot);

                String checkpointRef = checkpointRef(run, execution, repository.alias());
                String checkpointSha = resolveCheckpointRefSha(run, execution, checkpointRef, workingDirectory, operationRoot);
                boolean createdNow = false;
                if (checkpointSha == null) {
                    checkpointSha = createHiddenCheckpointCommit(
                            run, execution, checkpointRef, workingDirectory, operationRoot);
                    createdNow = true;
                }
                anyCreatedNow = anyCreatedNow || createdNow;
                if (repository.alias().equals(runRepositories.getFirst().alias())) {
                    primaryCheckpointSha = checkpointSha;
                    primaryCheckpointRef = checkpointRef;
                }
                repositories.add(jsonPayloads.mapOf(
                        "alias", repository.alias(),
                        "pre_attempt_sha", checkpointSha,
                        "checkpoint_ref", checkpointRef,
                        "created", createdNow
                ));
            }

            nodeExecutionTxService.markNodeExecutionPreAttempt(
                    run.getId(),
                    execution.getId(),
                    primaryCheckpointSha,
                    primaryCheckpointRef,
                    clockPort.now()
            );
            auditTxService.appendAudit(
                    run.getId(),
                    execution.getId(),
                    null,
                    anyCreatedNow ? "checkpoint_created" : "checkpoint_loaded",
                    ActorType.SYSTEM,
                    "runtime",
                    jsonPayloads.mapOf("repositories", repositories)
            );
        } catch (ValidationException ex) {
            throw checkpointCreationFailure(ex.getMessage(), ex);
        }
    }

    private String checkpointRef(RunEntity run, NodeExecutionEntity execution) {
        return checkpointRef(run, execution, RunWorkspacePaths.PRIMARY_REPOSITORY_SLUG);
    }

    private String checkpointRef(RunEntity run, NodeExecutionEntity execution, String repositoryAlias) {
        return "refs/hgdlc/checkpoints/" + run.getId() + "/" + execution.getNodeId()
                + "/" + repositoryAlias + "/"
                + (run.usesPerAttemptCheckpoints() ? "attempt-" + execution.getId() : "base");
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

    private void ensureOperationRoot(Path operationRoot) {
        try {
            Files.createDirectories(operationRoot);
        } catch (IOException ex) {
            throw new RunStepService.NodeFailureException(
                    "CHECKPOINT_CREATION_FAILED",
                    "Failed to prepare checkpoint operation directory",
                    false
            );
        }
    }

    private String resolveCheckpointRefSha(
            RunEntity run,
            NodeExecutionEntity execution,
            String checkpointRef,
            Path workingDirectory,
            Path operationRoot
    ) {
        CommandResult resolveResult = runGitCommand(
                run,
                execution,
                "checkpoint_ref_resolve",
                List.of("git", "rev-parse", "--verify", checkpointRef + "^{commit}"),
                workingDirectory,
                operationRoot
        );
        if (resolveResult.exitCode() != 0) {
            return null;
        }
        String sha = parseCommitSha(resolveResult.stdout());
        if (sha == null) {
            throw new RunStepService.NodeFailureException(
                    "CHECKPOINT_CREATION_FAILED",
                    "Failed to resolve checkpoint ref SHA",
                    false
            );
        }
        return sha;
    }

    private String createHiddenCheckpointCommit(
            RunEntity run,
            NodeExecutionEntity execution,
            String checkpointRef,
            Path workingDirectory,
            Path operationRoot
    ) {
        Path tempIndexPath = operationRoot.resolve("checkpoint.index");
        try {
            Files.deleteIfExists(tempIndexPath);
            ensureGitCommandSuccess(
                    "checkpoint read-tree --empty",
                    runGitCommand(
                            run,
                            execution,
                            "checkpoint_read_tree_empty",
                            List.of("git", "read-tree", "--empty"),
                            tempIndexEnvironment(tempIndexPath),
                            workingDirectory,
                            operationRoot
                    )
            );
            ensureGitCommandSuccess(
                    "checkpoint add",
                    runGitCommand(
                            run,
                            execution,
                            "checkpoint_add",
                            List.of("git", "add", "-A", "--", ".", ":(top,exclude).hgsdlc/**"),
                            tempIndexEnvironment(tempIndexPath),
                            workingDirectory,
                            operationRoot
                    )
            );

            CommandResult treeResult = runGitCommand(
                    run,
                    execution,
                    "checkpoint_write_tree",
                    List.of("git", "write-tree"),
                    tempIndexEnvironment(tempIndexPath),
                    workingDirectory,
                    operationRoot
            );
            ensureGitCommandSuccess("checkpoint write-tree", treeResult);
            String treeSha = parseCommitSha(treeResult.stdout());
            if (treeSha == null) {
                throw new RunStepService.NodeFailureException(
                        "CHECKPOINT_CREATION_FAILED",
                        "Failed to resolve checkpoint tree SHA",
                        false
                );
            }

            String parentSha = resolveHeadShaOrNull(run, execution, workingDirectory, operationRoot);
            String message = buildCheckpointMessage(run, execution, checkpointRef);
            List<String> commitCommand = new ArrayList<>(List.of("git", "commit-tree", treeSha));
            if (parentSha != null) {
                commitCommand.add("-p");
                commitCommand.add(parentSha);
            }
            commitCommand.add("-m");
            commitCommand.add(message);

            CommandResult commitResult = runGitCommand(
                    run,
                    execution,
                    "checkpoint_commit_tree",
                    commitCommand,
                    tempIndexEnvironment(tempIndexPath),
                    workingDirectory,
                    operationRoot
            );
            ensureGitCommandSuccess("checkpoint commit-tree", commitResult);
            String commitSha = parseCommitSha(commitResult.stdout());
            if (commitSha == null) {
                throw new RunStepService.NodeFailureException(
                        "CHECKPOINT_CREATION_FAILED",
                        "Failed to resolve checkpoint commit SHA",
                        false
                );
            }

            CommandResult updateRefResult = runGitCommand(
                    run,
                    execution,
                    "checkpoint_update_ref",
                    List.of("git", "update-ref", checkpointRef, commitSha),
                    workingDirectory,
                    operationRoot
            );
            ensureGitCommandSuccess("checkpoint update-ref", updateRefResult);
            return commitSha;
        } catch (IOException ex) {
            throw new RunStepService.NodeFailureException(
                    "CHECKPOINT_CREATION_FAILED",
                    "Failed to prepare temporary checkpoint index",
                    false
            );
        } finally {
            try {
                Files.deleteIfExists(tempIndexPath);
            } catch (IOException ignored) {
                // no-op
            }
        }
    }

    private String resolveHeadShaOrNull(
            RunEntity run,
            NodeExecutionEntity execution,
            Path workingDirectory,
            Path operationRoot
    ) {
        CommandResult headResult = runGitCommand(
                run,
                execution,
                "checkpoint_head_resolve",
                List.of("git", "rev-parse", "--verify", "HEAD^{commit}"),
                workingDirectory,
                operationRoot
        );
        if (headResult.exitCode() != 0) {
            return null;
        }
        return parseCommitSha(headResult.stdout());
    }

    private String buildCheckpointMessage(RunEntity run, NodeExecutionEntity execution, String checkpointRef) {
        return "hgdlc(checkpoint): run=" + run.getId() + " node=" + execution.getNodeId() + " kind=entry\n\n"
                + "Run-Id: " + run.getId() + "\n"
                + "Node-Id: " + execution.getNodeId() + "\n"
                + "Visibility: hidden-ref\n"
                + "Ref: " + checkpointRef;
    }

    private Map<String, String> tempIndexEnvironment(Path tempIndexPath) {
        return Map.of("GIT_INDEX_FILE", tempIndexPath.toAbsolutePath().normalize().toString());
    }

    private void ensureGitRepository(
            RunEntity run,
            NodeExecutionEntity execution,
            Path workingDirectory,
            Path operationRoot
    ) {
        CommandResult checkResult = runGitCommand(
                run,
                execution,
                "checkpoint_git_repo_check",
                List.of("git", "rev-parse", "--is-inside-work-tree"),
                workingDirectory,
                operationRoot
        );
        if (checkResult.exitCode() == 0) {
            return;
        }
        CommandResult initResult = runGitCommand(
                run,
                execution,
                "checkpoint_git_init",
                List.of("git", "init"),
                workingDirectory,
                operationRoot
        );
        ensureGitCommandSuccess("git init", initResult);
    }

    private void configureCheckpointGitIdentity(
            RunEntity run,
            NodeExecutionEntity execution,
            Path workingDirectory,
            Path operationRoot
    ) {
        SettingsService.RuntimeSettings settings = settingsService.getRuntimeSettings();
        String localUser = TextUtil.trimToNull(settings.localGitUsername());
        String localEmail = TextUtil.trimToNull(settings.localGitEmail());
        if (localUser == null || localEmail == null) {
            throw new RunStepService.NodeFailureException(
                    "CHECKPOINT_CREATION_FAILED",
                    "Runtime local git identity is empty",
                    false
            );
        }

        CommandResult configNameResult = runGitCommand(
                run,
                execution,
                "checkpoint_config_user_name",
                List.of("git", "config", "user.name", localUser),
                workingDirectory,
                operationRoot
        );
        ensureGitCommandSuccess("checkpoint config user.name", configNameResult);

        CommandResult configEmailResult = runGitCommand(
                run,
                execution,
                "checkpoint_config_user_email",
                List.of("git", "config", "user.email", localEmail),
                workingDirectory,
                operationRoot
        );
        ensureGitCommandSuccess("checkpoint config user.email", configEmailResult);
    }

    private CommandResult runGitCommand(
            RunEntity run,
            NodeExecutionEntity execution,
            String operationName,
            List<String> command,
            Path workingDirectory,
            Path operationRoot
    ) {
        return runGitCommand(run, execution, operationName, command, Map.of(), workingDirectory, operationRoot);
    }

    private CommandResult runGitCommand(
            RunEntity run,
            NodeExecutionEntity execution,
            String operationName,
            List<String> command,
            Map<String, String> environment,
            Path workingDirectory,
            Path operationRoot
    ) {
        Path stdoutPath = operationRoot.resolve(operationName + ".stdout.log");
        Path stderrPath = operationRoot.resolve(operationName + ".stderr.log");
        try {
            return gitCommandRunner.runGitCommand(
                    run.getId(),
                    command,
                    workingDirectory,
                    environment,
                    gitOperationProperties.getTimeoutSeconds(),
                    stdoutPath,
                    stderrPath);
        } catch (IOException ex) {
            auditTxService.appendAudit(
                    run.getId(),
                    execution == null ? null : execution.getId(),
                    null,
                    "checkpoint_command_failed",
                    ActorType.SYSTEM,
                    "runtime",
                    jsonPayloads.mapOf(
                            "operation", operationName,
                            "command", command,
                            "error", ex.getMessage()
                    )
            );
            throw new RunStepService.NodeFailureException(
                    "CHECKPOINT_CREATION_FAILED",
                    "Checkpoint command failed: " + operationName,
                    false
            );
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
                        "stderr", TextUtil.truncate(result.stderr(), 4000)
                )
        );
    }

    private String parseCommitSha(String stdout) {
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

    private RunStepService.NodeFailureException checkpointCreationFailure(String message, ValidationException cause) {
        RunStepService.NodeFailureException failure = new RunStepService.NodeFailureException(
                "CHECKPOINT_CREATION_FAILED",
                message,
                "checkpoint_creation_failed",
                jsonPayloads.mapOf("error", message)
        );
        failure.initCause(cause);
        return failure;
    }
}
