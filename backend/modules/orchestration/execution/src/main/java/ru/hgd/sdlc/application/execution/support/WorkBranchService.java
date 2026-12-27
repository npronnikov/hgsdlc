package ru.hgd.sdlc.application.execution.support;

import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.config.GitOperationProperties;
import ru.hgd.sdlc.application.execution.result.CommandResult;
import ru.hgd.sdlc.application.project.port.in.ProjectQueries;
import ru.hgd.sdlc.application.settings.ScmGitAuthService;
import ru.hgd.sdlc.application.settings.ScmProviderConfigReader;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.nio.file.StandardCopyOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Component
@RequiredArgsConstructor
public class WorkBranchService {
    private static final String LAUNCH_BASE_REF = "refs/hgsdlc/launch-base";
    private final RunGitCommandRunner gitCommandRunner;
    private final RunWorkspacePaths runWorkspacePaths;
    private final GitOperationProperties gitOperationProperties;
    private final WorkspacePort workspacePort;
    private final WorkspaceFs workspaceFs;
    private final AuditTxService auditTxService;
    private final JsonPayloads jsonPayloads;
    private final ProjectQueries projectRepository;
    private final ScmProviderConfigReader scmProviderConfigReader;
    private final ScmGitAuthService scmGitAuthService;

    public CommandResult runGitCheckout(RunEntity run, Path projectRoot) {
        throw new NodeFailureException(
                "CHECKOUT_FAILED",
                "Run repository metadata is required for checkout",
                jsonPayloads.mapOf(
                        "target_branch", run.getTargetBranch(),
                        "work_branch", run.getWorkBranch(),
                        "project_root", projectRoot.toString()
                )
        );
    }

    public CommandResult runGitCheckout(RunEntity run, RunRepositoryWorkspace repository) {
        return runGitCheckout(run, repository.root(), repository.repoUrl(), repository.targetBranch(), repository.workBranch());
    }

    private CommandResult runGitCheckout(
            RunEntity run,
            Path projectRoot,
            String repositoryUrl,
            String targetBranch,
            String workBranch
    ) {
        Path runWorkspaceRoot = runWorkspacePaths.resolveRunWorkspaceRoot(run);
        Path workspaceParent = runWorkspaceRoot.getParent() == null ? runWorkspaceRoot : runWorkspaceRoot.getParent();
        Path checkoutStdout = workspaceParent.resolve(run.getId() + ".checkout.stdout.log");
        Path checkoutStderr = workspaceParent.resolve(run.getId() + ".checkout.stderr.log");
        String repoUrl = TextUtil.trimToNull(repositoryUrl);
        if (repoUrl == null) {
            throw new NodeFailureException(
                    "CHECKOUT_FAILED",
                    "Project repo_url is empty",
                    jsonPayloads.mapOf(
                            "target_branch", targetBranch,
                            "work_branch", workBranch,
                            "project_root", projectRoot.toString()
                    )
            );
        }
        workspaceFs.createDirectories(runWorkspaceRoot);
        ensureRemoteWorkBranchFree(run, repoUrl, targetBranch, workBranch, runWorkspaceRoot);
        if (workspacePort.exists(projectRoot)) {
            deleteDirectoryContents(projectRoot);
            try {
                workspacePort.deleteIfExists(projectRoot);
            } catch (IOException ex) {
                throw new NodeFailureException("CHECKOUT_FAILED", "Failed to clean project root before checkout");
            }
        }
        try {
            List<String> cloneCommand = List.of(
                    "git", "clone", "--branch", targetBranch, "--single-branch", repoUrl, projectRoot.toString());
            ScmProviderConfig provider = resolveRunScmProvider(run);
            if (provider != null) {
                cloneCommand = scmGitAuthService.applyHttpAuth(cloneCommand, repoUrl, provider);
            }
            CommandResult rawCloneResult = executeGitCommand(
                    run.getId(),
                    cloneCommand,
                    runWorkspaceRoot,
                    gitOperationProperties.getTimeoutSeconds(),
                    checkoutStdout,
                    checkoutStderr
            );
            CommandResult cloneResult = relocateCheckoutResult(run, rawCloneResult, checkoutStdout, checkoutStderr);
            if (cloneResult.exitCode() != 0) {
                String stderr = TextUtil.trimToNull(cloneResult.stderr());
                String reason = stderr == null ? "unknown git error" : TextUtil.truncate(stderr, 2000);
                throw new NodeFailureException(
                        "CHECKOUT_FAILED",
                        "git clone failed with exit code " + cloneResult.exitCode()
                                + "; reason: " + reason
                                + "; stderr_log=" + cloneResult.stderrPath()
                                + "; stdout_log=" + cloneResult.stdoutPath(),
                        jsonPayloads.mapOf(
                                "repo_url", redactRepoUrl(repoUrl),
                                "target_branch", targetBranch,
                                "work_branch", workBranch,
                                "project_root", projectRoot.toString(),
                                "exit_code", cloneResult.exitCode(),
                                "stdout_path", cloneResult.stdoutPath(),
                                "stderr_path", cloneResult.stderrPath(),
                                "stdout", TextUtil.truncate(cloneResult.stdout(), 12000),
                                "stderr", TextUtil.truncate(cloneResult.stderr(), 12000)
                        )
                );
            }
            prepareWorkBranch(run, projectRoot, targetBranch, workBranch);
            return cloneResult;
        } catch (IOException ex) {
            checkoutStdout = relocateCheckoutLog(run, checkoutStdout, "checkout.stdout.log");
            checkoutStderr = relocateCheckoutLog(run, checkoutStderr, "checkout.stderr.log");
            throw new NodeFailureException(
                    "CHECKOUT_FAILED",
                    "git clone I/O failure: " + ex.getMessage()
                            + "; stderr_log=" + checkoutStderr
                            + "; stdout_log=" + checkoutStdout,
                    jsonPayloads.mapOf(
                            "repo_url", redactRepoUrl(repoUrl),
                            "target_branch", targetBranch,
                            "work_branch", workBranch,
                            "project_root", projectRoot.toString(),
                            "stdout_path", checkoutStdout.toString(),
                            "stderr_path", checkoutStderr.toString()
                    )
            );
        }
    }

    private void ensureRemoteWorkBranchFree(RunEntity run, String repoUrl, String targetBranch, String workBranch,
                                            Path runWorkspaceRoot) {
        if (workBranch.equals(targetBranch)) {
            throw new NodeFailureException(
                    "CHECKOUT_FAILED",
                    "work_branch must differ from target_branch",
                    jsonPayloads.mapOf(
                            "repo_url", redactRepoUrl(repoUrl),
                            "target_branch", targetBranch,
                            "work_branch", workBranch
                    )
            );
        }
        if (run.isDebugMode()) {
            // debug-run owns its work branch (debug/<runId>) and force-pushes it, so a leftover
            // remote branch from a previous push of the same run must not block checkout
            return;
        }
        Path runtimeLogsRoot = runWorkspacePaths.resolveRuntimeLogsRoot(run);
        workspaceFs.createDirectories(runtimeLogsRoot);
        Path stdoutPath = runtimeLogsRoot.resolve("work-branch-remote-check.stdout.log");
        Path stderrPath = runtimeLogsRoot.resolve("work-branch-remote-check.stderr.log");
        List<String> lsRemoteCommand = List.of("git", "ls-remote", "--heads", repoUrl, workBranch);
        ScmProviderConfig provider = resolveRunScmProvider(run);
        if (provider != null) {
            lsRemoteCommand = scmGitAuthService.applyHttpAuth(lsRemoteCommand, repoUrl, provider);
        }
        CommandResult result;
        try {
            result = executeGitCommand(
                    run.getId(),
                    lsRemoteCommand,
                    runWorkspaceRoot,
                    Math.max(10, gitOperationProperties.getTimeoutSeconds()),
                    stdoutPath,
                    stderrPath
            );
        } catch (IOException ex) {
            throw new NodeFailureException(
                    "CHECKOUT_FAILED",
                    "Failed to check remote work_branch: " + ex.getMessage(),
                    jsonPayloads.mapOf(
                            "repo_url", redactRepoUrl(repoUrl),
                            "work_branch", workBranch,
                            "stdout_path", stdoutPath.toString(),
                            "stderr_path", stderrPath.toString()
                    )
            );
        }
        if (result.exitCode() != 0) {
            String stderr = TextUtil.trimToNull(result.stderr());
            String reason = stderr == null ? "unknown git error" : TextUtil.truncate(stderr, 2000);
            throw new NodeFailureException(
                    "CHECKOUT_FAILED",
                    "git ls-remote failed with exit code " + result.exitCode()
                            + "; reason: " + reason
                            + "; stderr_log=" + result.stderrPath()
                            + "; stdout_log=" + result.stdoutPath(),
                    jsonPayloads.mapOf(
                            "repo_url", redactRepoUrl(repoUrl),
                            "target_branch", targetBranch,
                            "work_branch", workBranch,
                            "exit_code", result.exitCode(),
                            "stdout_path", result.stdoutPath(),
                            "stderr_path", result.stderrPath(),
                            "stdout", TextUtil.truncate(result.stdout(), 12000),
                            "stderr", TextUtil.truncate(result.stderr(), 12000)
                    )
            );
        }
        String stdout = TextUtil.trimToNull(result.stdout());
        if (result.exitCode() == 0 && stdout != null
                && stdout.lines().anyMatch(line -> line.endsWith("\trefs/heads/" + workBranch))) {
            throw new NodeFailureException(
                    "CHECKOUT_FAILED",
                    "work_branch '" + workBranch + "' already exists on remote of " + redactRepoUrl(repoUrl)
                            + "; choose another work_branch or remove/rename the remote branch",
                    jsonPayloads.mapOf(
                            "repo_url", redactRepoUrl(repoUrl),
                            "target_branch", targetBranch,
                            "work_branch", workBranch,
                            "stdout_path", stdoutPath.toString(),
                            "stderr_path", stderrPath.toString()
                    )
            );
        }
    }

    String pinLaunchBase(RunEntity run, RunRepositoryWorkspace repository) {
        workspaceFs.createDirectories(repository.root());
        if (!workspacePort.isDirectory(repository.root().resolve(".git"))) {
            runCheckoutGit(run, repository, "init", false, List.of("init", "--quiet"));
        }
        String existing = readLaunchPin(run, repository);
        if (existing != null) {
            return existing;
        }
        if (run.isBenchmarkProtected()) {
            String baseline = repository.baseHeadSha();
            if (!validLaunchSha(baseline)) {
                throw new NodeFailureException("CHECKOUT_FAILED", "Benchmark baseline is missing for " + repository.alias());
            }
            runCheckoutGit(run, repository, "pin_benchmark_base", false,
                    List.of("update-ref", LAUNCH_BASE_REF, baseline));
        } else {
            ensureRemoteWorkBranchFree(run, repository.repoUrl(), repository.targetBranch(),
                    repository.workBranch(), repository.root());
            runCheckoutGit(run, repository, "configure_origin", false,
                    List.of("config", "remote.origin.url", repository.repoUrl()));
            String targetRef = "refs/heads/" + repository.targetBranch();
            runCheckoutGit(run, repository, "configure_fetch", false, List.of("config",
                    "remote.origin.fetch", "+" + targetRef + ":refs/remotes/origin/" + repository.targetBranch()));
            runCheckoutGit(run, repository, "pin_launch_base", true, List.of("fetch", "--no-tags",
                    "--no-write-fetch-head", "--no-recurse-submodules", "origin", targetRef + ":" + LAUNCH_BASE_REF));
        }
        String pinned = readLaunchPin(run, repository);
        if (pinned == null) {
            throw new NodeFailureException("CHECKOUT_FAILED", "Launch pin is missing for " + repository.alias());
        }
        return pinned;
    }

    void requireLaunchPin(RunEntity run, RunRepositoryWorkspace repository, String expectedSha) {
        if (!validLaunchSha(expectedSha) || !expectedSha.equals(readLaunchPin(run, repository))) {
            throw new NodeFailureException("CHECKOUT_FAILED", "Launch pin disagrees with checkout plan for " + repository.alias());
        }
    }

    void checkoutLaunchBase(RunEntity run, RunRepositoryWorkspace repository, String sha) {
        runCheckoutGit(run, repository, "checkout_launch_base", false,
                List.of("checkout", "--force", "--no-track", "-B", repository.workBranch(), sha));
        requireLaunchHead(run, repository, sha);
    }

    void requireLaunchHead(RunEntity run, RunRepositoryWorkspace repository, String sha) {
        String actual = runCheckoutGit(run, repository, "verify_launch_head", false,
                List.of("rev-parse", "--verify", "HEAD")).stdout().trim();
        if (!sha.equals(actual)) {
            throw new NodeFailureException("CHECKOUT_FAILED", "Checkout HEAD disagrees with plan for " + repository.alias());
        }
        runCheckoutGit(run, repository, "verify_launch_tree", false, List.of("diff", "--quiet", "HEAD", "--"));
    }

    private String readLaunchPin(RunEntity run, RunRepositoryWorkspace repository) {
        if (!workspacePort.isDirectory(repository.root().resolve(".git"))) {
            return null;
        }
        Path logs = runWorkspacePaths.resolveRuntimeLogsRoot(run);
        String output = repository.alias() + ".check-launch-pin";
        CommandResult exists;
        try {
            exists = executeGitCommand(run.getId(),
                    List.of("git", "show-ref", "--verify", "--quiet", LAUNCH_BASE_REF),
                    repository.root(), 30, logs.resolve(output + ".stdout.log"), logs.resolve(output + ".stderr.log"));
        } catch (IOException ex) {
            throw new NodeFailureException("CHECKOUT_FAILED", "Cannot read launch pin for " + repository.alias());
        }
        if (exists.exitCode() == 1) {
            return null;
        }
        if (exists.exitCode() != 0) {
            throw new NodeFailureException("CHECKOUT_FAILED", "Cannot read launch pin for " + repository.alias());
        }
        String sha = runCheckoutGit(run, repository, "resolve_launch_pin", false,
                List.of("rev-parse", "--verify", LAUNCH_BASE_REF + "^{commit}")).stdout().trim();
        if (!validLaunchSha(sha)) {
            throw new NodeFailureException("CHECKOUT_FAILED", "Invalid launch pin for " + repository.alias());
        }
        return sha;
    }

    private boolean validLaunchSha(String sha) {
        return sha != null && sha.matches("[0-9a-f]{40}(?:[0-9a-f]{24})?");
    }

    private CommandResult runCheckoutGit(RunEntity run, RunRepositoryWorkspace repository, String step,
            boolean remote, List<String> arguments) {
        Path logs = runWorkspacePaths.resolveRuntimeLogsRoot(run);
        List<String> command = new ArrayList<>(List.of("git", "-c", "core.fsync=all", "-c", "core.fsyncMethod=fsync"));
        command.addAll(arguments);
        ScmProviderConfig provider = remote ? resolveRunScmProvider(run) : null;
        if (provider != null) {
            command = scmGitAuthService.applyHttpAuth(command, repository.repoUrl(), provider);
        }
        String logName = repository.alias() + "." + step;
        return runGitOrThrow(run, repository.root(), command, step, repository.targetBranch(), repository.workBranch(),
                logs.resolve(logName + ".stdout.log"), logs.resolve(logName + ".stderr.log"));
    }

    public void prepareWorkBranch(RunEntity run, Path projectRoot) {
        prepareWorkBranch(run, projectRoot, run.getTargetBranch(), run.getWorkBranch());
    }

    public void prepareWorkBranch(RunEntity run, Path projectRoot, String targetBranch, String workBranch) {
        Path runtimeLogsRoot = runWorkspacePaths.resolveRuntimeLogsRoot(run);
        Path stdoutPath = runtimeLogsRoot.resolve("work-branch.stdout.log");
        Path stderrPath = runtimeLogsRoot.resolve("work-branch.stderr.log");

        CommandResult existsResult;
        try {
            existsResult = executeGitCommand(
                    run.getId(),
                    List.of("git", "-C", projectRoot.toString(), "show-ref", "--verify", "--quiet", "refs/heads/" + workBranch),
                    projectRoot,
                    Math.max(10, gitOperationProperties.getTimeoutSeconds()),
                    stdoutPath,
                    stderrPath
            );
        } catch (IOException ex) {
            throw new NodeFailureException("CHECKOUT_FAILED", "Failed to check local work_branch: " + ex.getMessage());
        }

        boolean workBranchExists = existsResult.exitCode() == 0;
        if (existsResult.exitCode() != 0 && existsResult.exitCode() != 1) {
            throw new NodeFailureException(
                    "CHECKOUT_FAILED",
                    "Failed to check local work_branch (exit=" + existsResult.exitCode() + ")",
                    jsonPayloads.mapOf(
                            "work_branch", workBranch,
                            "target_branch", targetBranch,
                            "stdout_path", stdoutPath.toString(),
                            "stderr_path", stderrPath.toString(),
                            "stdout", TextUtil.truncate(existsResult.stdout(), 4000),
                            "stderr", TextUtil.truncate(existsResult.stderr(), 4000)
                    )
            );
        }

        if (workBranchExists) {
            CommandResult checkoutTargetResult = runGitOrThrow(
                    run, projectRoot,
                    List.of("git", "-C", projectRoot.toString(), "checkout", targetBranch),
                    "checkout_target_before_recreate", targetBranch, workBranch, stdoutPath, stderrPath
            );
            CommandResult deleteBranchResult = runGitOrThrow(
                    run, projectRoot,
                    List.of("git", "-C", projectRoot.toString(), "branch", "-D", workBranch),
                    "delete_existing_work_branch", targetBranch, workBranch, stdoutPath, stderrPath
            );
            auditTxService.appendAudit(
                    run.getId(), null, null, "work_branch_recreated", ActorType.SYSTEM, "runtime",
                    jsonPayloads.mapOf(
                            "work_branch", workBranch,
                            "target_branch", targetBranch,
                            "checkout_stdout", TextUtil.truncate(checkoutTargetResult.stdout(), 2000),
                            "checkout_stderr", TextUtil.truncate(checkoutTargetResult.stderr(), 2000),
                            "delete_stdout", TextUtil.truncate(deleteBranchResult.stdout(), 2000),
                            "delete_stderr", TextUtil.truncate(deleteBranchResult.stderr(), 2000),
                            "stdout_path", stdoutPath.toString(),
                            "stderr_path", stderrPath.toString()
                    )
            );
        }

        CommandResult createBranchResult = runGitOrThrow(
                run, projectRoot,
                List.of("git", "-C", projectRoot.toString(), "checkout", "-b", workBranch, targetBranch),
                "create_work_branch", targetBranch, workBranch, stdoutPath, stderrPath
        );
        auditTxService.appendAudit(
                run.getId(), null, null, "work_branch_created", ActorType.SYSTEM, "runtime",
                jsonPayloads.mapOf(
                        "work_branch", workBranch,
                        "target_branch", targetBranch,
                        "stdout_path", stdoutPath.toString(),
                        "stderr_path", stderrPath.toString(),
                        "stdout", TextUtil.truncate(createBranchResult.stdout(), 4000),
                        "stderr", TextUtil.truncate(createBranchResult.stderr(), 4000)
                )
        );
    }

    public String readGitHead(RunEntity run, Path projectRoot) {
        Path runtimeLogsRoot = runWorkspacePaths.resolveRuntimeLogsRoot(run);
        Path stdoutPath = runtimeLogsRoot.resolve("git-head.stdout.log");
        Path stderrPath = runtimeLogsRoot.resolve("git-head.stderr.log");
        try {
            CommandResult result = executeGitCommand(
                    null,
                    List.of("git", "-C", projectRoot.toString(), "rev-parse", "HEAD"),
                    projectRoot,
                    30,
                    stdoutPath,
                    stderrPath
            );
            if (result.exitCode() != 0) {
                return null;
            }
            return TextUtil.trimToNull(result.stdout());
        } catch (IOException ex) {
            return null;
        }
    }

    private CommandResult runGitOrThrow(RunEntity run, Path projectRoot, List<String> command, String step,
                                         String targetBranch, String workBranch, Path stdoutPath, Path stderrPath) {
        CommandResult result;
        try {
            result = executeGitCommand(run.getId(), command, projectRoot,
                    Math.max(10, gitOperationProperties.getTimeoutSeconds()), stdoutPath, stderrPath);
        } catch (IOException ex) {
            throw new NodeFailureException("CHECKOUT_FAILED",
                    "Failed to prepare work_branch at step " + step + ": " + ex.getMessage());
        }
        if (result.exitCode() == 0) {
            return result;
        }
        throw new NodeFailureException(
                "CHECKOUT_FAILED",
                "Failed to prepare work_branch at step " + step + " (exit=" + result.exitCode() + ")",
                jsonPayloads.mapOf(
                        "step", step,
                        "work_branch", workBranch,
                        "target_branch", targetBranch,
                        "stdout_path", stdoutPath.toString(),
                        "stderr_path", stderrPath.toString(),
                        "stdout", TextUtil.truncate(result.stdout(), 4000),
                        "stderr", TextUtil.truncate(result.stderr(), 4000)
                )
        );
    }

    private CommandResult executeGitCommand(UUID runId, List<String> command, Path workingDirectory,
                                             int timeoutSeconds, Path stdoutPath, Path stderrPath) throws IOException {
        return gitCommandRunner.runGitCommand(runId, command, workingDirectory, timeoutSeconds, stdoutPath, stderrPath);
    }

    private ScmProviderConfig resolveRunScmProvider(RunEntity run) {
        if (run == null || run.getProjectId() == null) {
            return null;
        }
        return projectRepository.findById(run.getProjectId())
                .map(Project::getScmProviderId)
                .map(scmProviderConfigReader::getRequired)
                .orElse(null);
    }

    private CommandResult relocateCheckoutResult(RunEntity run, CommandResult result, Path stdoutPath, Path stderrPath) {
        Path relocatedStdout = relocateCheckoutLog(run, stdoutPath, "checkout.stdout.log");
        Path relocatedStderr = relocateCheckoutLog(run, stderrPath, "checkout.stderr.log");
        return new CommandResult(
                result.exitCode(),
                result.stdout(),
                result.stderr(),
                relocatedStdout.toString(),
                relocatedStderr.toString()
        );
    }

    private Path relocateCheckoutLog(RunEntity run, Path source, String targetFileName) {
        Path target = runWorkspacePaths.resolveRuntimeLogsRoot(run).resolve(targetFileName);
        if (source.equals(target) || !workspacePort.exists(source)) {
            return target;
        }
        try {
            workspacePort.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
            workspacePort.deleteIfExists(source);
            return target;
        } catch (IOException ex) {
            throw new NodeFailureException("CHECKOUT_FAILED", "Failed to relocate checkout log: " + source);
        }
    }

    private void deleteDirectoryContents(Path directory) {
        if (directory == null || !workspacePort.exists(directory)) {
            return;
        }
        try {
            for (Path path : workspacePort.listDescendantsReverse(directory)) {
                workspacePort.deleteIfExists(path);
            }
        } catch (IOException ex) {
            throw new NodeFailureException("CHECKOUT_FAILED", "Failed to clean directory: " + directory);
        }
    }

    private String redactRepoUrl(String repoUrl) {
        if (repoUrl == null || repoUrl.isBlank()) {
            return repoUrl;
        }
        return repoUrl.replaceFirst("://([^/@]+)@", "://***@");
    }
}
