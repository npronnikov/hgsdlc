package ru.hgd.sdlc.application.execution.support;

import ru.hgd.sdlc.application.execution.result.CommandResult;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.settings.ScmGitAuthService;
import ru.hgd.sdlc.application.settings.ScmProviderConfigReader;
import ru.hgd.sdlc.application.execution.port.out.RunGitIdentitySettings;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;
import org.springframework.stereotype.Service;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

@Service
public class RunBranchSyncService extends RunGitReviewRefs {
    private final RunWorkspacePaths runWorkspacePaths;
    private final RunGitIdentitySettings gitIdentitySettings;

    public RunBranchSyncService(RunGitCommandRunner gitCommandRunner, RunWorkspacePaths runWorkspacePaths,
            RunGitIdentitySettings gitIdentitySettings, ProjectRepository projectRepository,
            ScmProviderConfigReader scmProviderConfigReader, ScmGitAuthService scmGitAuthService) {
        super(gitCommandRunner, runWorkspacePaths, projectRepository, scmProviderConfigReader::getRequired, scmGitAuthService);
        this.runWorkspacePaths = runWorkspacePaths;
        this.gitIdentitySettings = gitIdentitySettings;
    }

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
        var identity = gitIdentitySettings.runtimeGitIdentity();
        String localUser = TextUtil.trimToNull(identity.username());
        String localEmail = TextUtil.trimToNull(identity.email());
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
            String commitSha, String expectedRemoteSha, boolean requireExistingRef) {
        if (commitSha == null || !FULL_OBJECT_ID_PATTERN.matcher(commitSha).matches()
                || (expectedRemoteSha != null && !FULL_OBJECT_ID_PATTERN.matcher(expectedRemoteSha).matches())) {
            throw new ValidationException("A publish lease requires full Git object IDs");
        }
        if (requireExistingRef && expectedRemoteSha == null) {
            throw new BranchSyncException("push", "PUBLISH_TARGET_MISSING", "The target ref must exist for direct push");
        }
        if (expectedRemoteSha != null && !isAncestor(run, repository, expectedRemoteSha, commitSha)) {
            throw new BranchSyncException("push", "TARGET_NOT_ANCESTOR", "The publish commit does not fast-forward the remote ref");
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

}
