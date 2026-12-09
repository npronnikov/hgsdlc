package ru.hgd.sdlc.application.execution.support;

import ru.hgd.sdlc.application.execution.result.CommandResult;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.settings.ScmGitAuthService;
import ru.hgd.sdlc.application.settings.ScmProviderConfigService;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;
import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
public class RunBranchSyncService {
    private static final Pattern FULL_OBJECT_ID_PATTERN = Pattern.compile("(?:[0-9a-fA-F]{40}|[0-9a-fA-F]{64})");

    private final RunGitCommandRunner gitCommandRunner;
    private final RunWorkspacePaths runWorkspacePaths;
    private final SettingsService settingsService;
    private final ProjectRepository projectRepository;
    private final ScmProviderConfigService scmProviderConfigService;
    private final ScmGitAuthService scmGitAuthService;

    public void ensureOnWorkBranch(RunEntity run, RunRepositoryWorkspace repository) {
        runGitOrThrow(
                run,
                repository.root(),
                "checkout_work_branch",
                List.of("git", "-C", repository.root().toString(), "checkout", repository.workBranch())
        );
    }

    public void configureLocalGitIdentity(RunEntity run, RunRepositoryWorkspace repository) {
        configureLocalGitIdentity(run, repository.root());
    }

    private void configureLocalGitIdentity(RunEntity run, Path root) {
        SettingsService.RuntimeSettings settings = settingsService.getRuntimeSettings();
        String localUser = TextUtil.trimToNull(settings.localGitUsername());
        String localEmail = TextUtil.trimToNull(settings.localGitEmail());
        if (localUser == null || localEmail == null) {
            throw new BranchSyncException("identity", "LOCAL_AUTH_INVALID", "Runtime local git identity is empty");
        }
        runGitOrThrow(
                run,
                root,
                "config_user_name",
                List.of("git", "-C", root.toString(), "config", "user.name", localUser)
        );
        runGitOrThrow(
                run,
                root,
                "config_user_email",
                List.of("git", "-C", root.toString(), "config", "user.email", localEmail)
        );
    }

    public boolean hasUncommittedChanges(RunEntity run, RunRepositoryWorkspace repository) {
        return trimStdout(runGitOrThrow(
                run,
                repository.root(),
                "status_porcelain",
                List.of("git", "-C", repository.root().toString(), "status", "--porcelain")
        )) != null;
    }

    /**
     * Коммитит снимок рабочего дерева. Вызывается только для репозиториев, которые
     * {@link #hasUncommittedChanges} уже признал грязными, поэтому повторный {@code git status}
     * здесь не выполняется, а сообщение коммита обязано быть готовым.
     */
    public String createHandoffSnapshotCommit(
            RunEntity run,
            RunRepositoryWorkspace repository,
            String commitMessage
    ) {
        if (commitMessage == null || commitMessage.isBlank()) {
            throw new ValidationException("Takeover snapshot commit message is required");
        }

        runGitOrThrow(
                run,
                repository.root(),
                "handoff_add",
                gitAddAllCommand(run, repository.root())
        );
        runGitOrThrow(
                run,
                repository.root(),
                "handoff_commit",
                List.of("git", "-C", repository.root().toString(), "commit", "--allow-empty", "-m", commitMessage)
        );
        return resolveHead(run, repository);
    }

    public void pushWorkBranch(RunEntity run, RunRepositoryWorkspace repository, String remoteName) {
        pushWorkBranch(run, repository, remoteName, run.isDebugMode());
    }

    /**
     * Пуш рабочей ветки с явным force: ветка принадлежит одному рану (при старте
     * имя гарантированно свободно на remote), поэтому повторный прогон узла —
     * например, rework с откатом воркспейса — обязан обновлять её и не-fast-forward'ом.
     */
    public void pushWorkBranch(RunEntity run, RunRepositoryWorkspace repository, String remoteName, boolean force) {
        runGitOrThrow(
                run,
                repository.root(),
                "push_work_branch",
                buildRemoteCommand(run, repository, pushWorkBranchArgs(remoteName, repository.workBranch(), force))
        );
    }

    private List<String> pushWorkBranchArgs(String remoteName, String workBranch, boolean force) {
        List<String> args = new ArrayList<>(List.of("push"));
        if (force) {
            args.add("--force");
        }
        args.addAll(List.of("--set-upstream", remoteName, workBranch));
        return args;
    }

    public Optional<String> readRemoteHead(RunEntity run, RunRepositoryWorkspace repository, String remoteName, String branch) {
        String ref = "refs/heads/" + branch;
        var result = runGit(run, repository.root(), "read_publish_remote_ref",
                buildRemoteCommand(run, repository, List.of("ls-remote", "--refs", "--exit-code", remoteName, ref)));
        String output = TextUtil.trimToNull(result.stdout());
        if (result.exitCode() == 2 && output == null) {
            return Optional.empty();
        }
        if (result.exitCode() == 0 && output != null) {
            String[] fields = output.split("\\s+", 2);
            if (fields.length == 2 && ref.equals(fields[1]) && FULL_OBJECT_ID_PATTERN.matcher(fields[0]).matches()) {
                return Optional.of(fields[0].toLowerCase(Locale.ROOT));
            }
        }
        throw new BranchSyncException("remote_ref", "PUBLISH_REMOTE_REF_UNAVAILABLE", "The remote ref could not be verified");
    }

    public void pushCommitWithLease(RunEntity run, RunRepositoryWorkspace repository, String remoteName, String branch,
            String commitSha, String expectedRemoteSha, boolean requireFastForward) {
        if (commitSha == null || !FULL_OBJECT_ID_PATTERN.matcher(commitSha).matches()
                || (expectedRemoteSha != null && !FULL_OBJECT_ID_PATTERN.matcher(expectedRemoteSha).matches())) {
            throw new ValidationException("A publish lease requires full Git object IDs");
        }
        if (requireFastForward) {
            if (expectedRemoteSha == null) {
                throw new BranchSyncException("push", "PUBLISH_TARGET_MISSING", "The target ref must exist for direct push");
            }
            if (!isAncestor(run, repository, expectedRemoteSha, commitSha)) {
                throw new BranchSyncException("push", "TARGET_NOT_ANCESTOR", "The publish commit does not fast-forward the target ref");
            }
        }
        String ref = "refs/heads/" + branch;
        String lease = "--force-with-lease=" + ref + ":" + (expectedRemoteSha == null ? "" : expectedRemoteSha);
        var result = runGit(run, repository.root(), "push_publish_commit", buildRemoteCommand(run, repository,
                List.of("push", lease, remoteName, commitSha + ":" + ref)));
        if (result.exitCode() != 0) {
            throw new BranchSyncException("push", "PUBLISH_PUSH_UNCONFIRMED", "The remote did not confirm the conditional push");
        }
    }

    public void pinPublishCommit(RunEntity run, RunRepositoryWorkspace repository, String commitSha) {
        if (commitSha == null || !FULL_OBJECT_ID_PATTERN.matcher(commitSha).matches()) {
            throw new ValidationException("A publish pin requires a full Git object ID");
        }
        String ref = "refs/hgsdlc/publish/" + run.getId() + "/" + repository.alias();
        Path root = repository.root();
        var existing = runGit(run, root, "read_publish_pin",
                List.of("git", "-C", root.toString(), "rev-parse", "--verify", "--quiet", ref));
        if (existing.exitCode() == 0 && commitSha.equalsIgnoreCase(trimStdout(existing))) {
            return;
        }
        if (existing.exitCode() != 1) {
            throw new BranchSyncException("push", "PUBLISH_PIN_CONFLICT", "The local publish pin does not match the publish commit");
        }
        runGitOrThrow(run, root, "pin_publish_commit", List.of("git", "-C", root.toString(), "update-ref", "--no-deref",
                ref, commitSha, "0".repeat(commitSha.length())));
    }

    public String resolveHead(RunEntity run, RunRepositoryWorkspace repository) {
        return resolveRevision(run, repository, "HEAD");
    }

    public boolean isCommitObjectId(RunEntity run, RunRepositoryWorkspace repository, String objectId) {
        String normalizedObjectId = TextUtil.trimToNull(objectId);
        if (normalizedObjectId == null || !FULL_OBJECT_ID_PATTERN.matcher(normalizedObjectId).matches()) {
            return false;
        }
        CommandResult result = runGit(
                run,
                repository.root(),
                "verify_commit_object",
                List.of(
                        "git", "-C", repository.root().toString(),
                        "rev-parse", "--verify", normalizedObjectId + "^{commit}"
                )
        );
        String resolvedObjectId = result.exitCode() == 0 ? trimStdout(result) : null;
        return normalizedObjectId.equalsIgnoreCase(resolvedObjectId);
    }

    public String fetchBranch(RunEntity run, RunRepositoryWorkspace repository, String remoteName, String branch) {
        runGitOrThrow(
                run,
                repository.root(),
                "fetch_branch",
                buildRemoteCommand(run, repository, List.of("fetch", remoteName, branch))
        );
        return resolveRevision(run, repository, "FETCH_HEAD");
    }

    public boolean isAncestor(RunEntity run, RunRepositoryWorkspace repository, String ancestorSha, String descendantSha) {
        CommandResult result = runGit(
                run,
                repository.root(),
                "merge_base_is_ancestor",
                List.of("git", "-C", repository.root().toString(), "merge-base", "--is-ancestor", ancestorSha, descendantSha)
        );
        return result.exitCode() == 0;
    }

    public void resetWorkBranchToCommit(RunEntity run, RunRepositoryWorkspace repository, String branch, String commitSha) {
        ensureOnWorkBranch(run, repository);
        runGitOrThrow(
                run,
                repository.root(),
                "reset_work_branch",
                List.of("git", "-C", repository.root().toString(), "reset", "--hard", commitSha)
        );
        runGitOrThrow(
                run,
                repository.root(),
                "clean_work_branch",
                gitCleanCommand(run, repository.root())
        );
    }

    private String resolveRevision(RunEntity run, RunRepositoryWorkspace repository, String revision) {
        CommandResult result = runGitOrThrow(
                run,
                repository.root(),
                "resolve_revision",
                List.of("git", "-C", repository.root().toString(), "rev-parse", "--verify", revision)
        );
        String sha = trimStdout(result);
        if (sha == null) {
            throw new BranchSyncException("revision", "REVISION_MISSING", "Failed to resolve git revision: " + revision);
        }
        return sha;
    }

    private CommandResult runGitOrThrow(RunEntity run, Path workingDirectory, String operationName, List<String> command) {
        CommandResult result = runGit(run, workingDirectory, operationName, command);
        if (result.exitCode() == 0) {
            return result;
        }
        String message = TextUtil.trimToNull(result.stderr());
        if (message == null) {
            message = TextUtil.trimToNull(result.stdout());
        }
        throw new BranchSyncException(operationName, "GIT_COMMAND_FAILED", TextUtil.truncate(message, 1000));
    }

    private CommandResult runGit(RunEntity run, Path workingDirectory, String operationName, List<String> command) {
        Path opRoot = runWorkspacePaths.resolveRunScopeRoot(runWorkspacePaths.resolveRunWorkspaceRoot(run))
                .resolve(".runtime")
                .resolve("takeover");
        Path stdoutPath = opRoot.resolve(operationName + "-" + System.nanoTime() + ".stdout.log");
        Path stderrPath = opRoot.resolve(operationName + "-" + System.nanoTime() + ".stderr.log");
        try {
            return gitCommandRunner.runGitCommand(run.getId(), command, workingDirectory, stdoutPath, stderrPath);
        } catch (IOException ex) {
            throw new BranchSyncException(operationName, "GIT_COMMAND_IO_FAILED", ex.getMessage());
        }
    }

    private List<String> buildRemoteCommand(RunEntity run, RunRepositoryWorkspace repository, List<String> gitArgs) {
        List<String> command = new ArrayList<>(List.of("git", "-C", repository.root().toString()));
        command.addAll(gitArgs);
        ScmProviderConfig provider = resolveRunScmProvider(run);
        if (provider == null) {
            return command;
        }
        return new ArrayList<>(scmGitAuthService.applyHttpAuth(command, repository.repoUrl(), provider));
    }

    private ScmProviderConfig resolveRunScmProvider(RunEntity run) {
        if (run == null || run.getProjectId() == null) {
            return null;
        }
        return projectRepository.findById(run.getProjectId())
                .map(Project::getScmProviderId)
                .map(scmProviderConfigService::getRequired)
                .orElse(null);
    }

    private List<String> gitAddAllCommand(RunEntity run, Path root) {
        if (root.equals(runWorkspacePaths.resolveRunWorkspaceRoot(run))) {
            return List.of("git", "-C", root.toString(), "add", "-A", "--", ".", ":(top,exclude).hgsdlc/**");
        }
        return List.of("git", "-C", root.toString(), "add", "-A", "--", ".");
    }

    private List<String> gitCleanCommand(RunEntity run, Path root) {
        if (root.equals(runWorkspacePaths.resolveRunWorkspaceRoot(run))) {
            return List.of("git", "-C", root.toString(), "clean", "-fd", "-e", ".hgsdlc/");
        }
        return List.of("git", "-C", root.toString(), "clean", "-fd");
    }

    private String trimStdout(CommandResult result) {
        String stdout = TextUtil.trimToNull(result.stdout());
        if (stdout == null) {
            return null;
        }
        return stdout.split("\\R", 2)[0].trim().toLowerCase(Locale.ROOT);
    }

    public static final class BranchSyncException extends RuntimeException {
        private final String step;
        private final String errorCode;

        public BranchSyncException(String step, String errorCode, String message) {
            super(message);
            this.step = step;
            this.errorCode = errorCode;
        }

        public String step() {
            return step;
        }

        public String errorCode() {
            return errorCode;
        }
    }
}
