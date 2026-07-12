package ru.hgd.sdlc.application.execution.support;

import ru.hgd.sdlc.application.execution.result.CommandResult;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;

@Service
public class RunBranchSyncService {
    private static final String DEFAULT_PUSH_USER = "x-access-token";

    private final RunGitCommandRunner gitCommandRunner;
    private final RunWorkspacePaths runWorkspacePaths;
    private final SettingsService settingsService;
    private final ProjectRepository projectRepository;

    public RunBranchSyncService(
            RunGitCommandRunner gitCommandRunner,
            RunWorkspacePaths runWorkspacePaths,
            SettingsService settingsService,
            ProjectRepository projectRepository
    ) {
        this.gitCommandRunner = gitCommandRunner;
        this.runWorkspacePaths = runWorkspacePaths;
        this.settingsService = settingsService;
        this.projectRepository = projectRepository;
    }

    public void ensureOnWorkBranch(RunEntity run) {
        runGitOrThrow(
                run,
                "checkout_work_branch",
                List.of("git", "-C", projectRoot(run).toString(), "checkout", run.getWorkBranch())
        );
    }

    public void ensureOnWorkBranch(RunEntity run, RunRepositoryWorkspace repository) {
        runGitOrThrow(
                run,
                repository.root(),
                "checkout_work_branch",
                List.of("git", "-C", repository.root().toString(), "checkout", repository.workBranch())
        );
    }

    public void configureLocalGitIdentity(RunEntity run) {
        configureLocalGitIdentity(run, projectRoot(run));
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

    public String createHandoffSnapshotCommitIfNeeded(RunEntity run, GateInstanceEntity gate, String comment, String username) {
        Path root = projectRoot(run);
        String status = trimStdout(runGitOrThrow(
                run,
                root,
                "status_porcelain",
                List.of("git", "-C", root.toString(), "status", "--porcelain")
        ));
        if (status == null) {
            return null;
        }

        runGitOrThrow(
                run,
                root,
                "handoff_add",
                gitAddAllCommand(run, root)
        );
        runGitOrThrow(
                run,
                root,
                "handoff_commit",
                List.of("git", "-C", root.toString(), "commit", "--allow-empty", "-m",
                        buildSnapshotCommitMessage(run, gate, comment, username))
        );
        return resolveHead(run);
    }

    public String createHandoffSnapshotCommitIfNeeded(
            RunEntity run,
            RunRepositoryWorkspace repository,
            GateInstanceEntity gate,
            String comment,
            String username
    ) {
        String status = trimStdout(runGitOrThrow(
                run,
                repository.root(),
                "status_porcelain",
                List.of("git", "-C", repository.root().toString(), "status", "--porcelain")
        ));
        if (status == null) {
            return null;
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
                List.of("git", "-C", repository.root().toString(), "commit", "--allow-empty", "-m",
                        buildSnapshotCommitMessage(run, gate, comment, username))
        );
        return resolveHead(run, repository);
    }

    public void pushWorkBranch(RunEntity run, String remoteName) {
        runGitOrThrow(
                run,
                "push_work_branch",
                buildRemoteCommand(run, List.of("push", "--set-upstream", remoteName, run.getWorkBranch()))
        );
    }

    public void pushWorkBranch(RunEntity run, RunRepositoryWorkspace repository, String remoteName) {
        runGitOrThrow(
                run,
                repository.root(),
                "push_work_branch",
                buildRemoteCommand(run, repository, List.of("push", "--set-upstream", remoteName, repository.workBranch()))
        );
    }

    public String resolveHead(RunEntity run) {
        return resolveRevision(run, "HEAD");
    }

    public String resolveHead(RunEntity run, RunRepositoryWorkspace repository) {
        return resolveRevision(run, repository, "HEAD");
    }

    public String fetchBranch(RunEntity run, String remoteName, String branch) {
        runGitOrThrow(
                run,
                "fetch_branch",
                buildRemoteCommand(run, List.of("fetch", remoteName, branch))
        );
        return resolveRevision(run, "FETCH_HEAD");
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

    public boolean isAncestor(RunEntity run, String ancestorSha, String descendantSha) {
        CommandResult result = runGit(
                run,
                "merge_base_is_ancestor",
                List.of("git", "-C", projectRoot(run).toString(), "merge-base", "--is-ancestor", ancestorSha, descendantSha)
        );
        return result.exitCode() == 0;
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

    public void resetWorkBranchToCommit(RunEntity run, String branch, String commitSha) {
        ensureOnWorkBranch(run);
        runGitOrThrow(
                run,
                "reset_work_branch",
                List.of("git", "-C", projectRoot(run).toString(), "reset", "--hard", commitSha)
        );
        runGitOrThrow(
                run,
                "clean_work_branch",
                gitCleanCommand(run)
        );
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

    private String resolveRevision(RunEntity run, String revision) {
        CommandResult result = runGitOrThrow(
                run,
                "resolve_revision",
                List.of("git", "-C", projectRoot(run).toString(), "rev-parse", "--verify", revision)
        );
        String sha = trimStdout(result);
        if (sha == null) {
            throw new BranchSyncException("revision", "REVISION_MISSING", "Failed to resolve git revision: " + revision);
        }
        return sha;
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

    private CommandResult runGitOrThrow(RunEntity run, String operationName, List<String> command) {
        CommandResult result = runGit(run, operationName, command);
        if (result.exitCode() == 0) {
            return result;
        }
        String message = TextUtil.trimToNull(result.stderr());
        if (message == null) {
            message = TextUtil.trimToNull(result.stdout());
        }
        throw new BranchSyncException(operationName, "GIT_COMMAND_FAILED", TextUtil.truncate(message, 1000));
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

    private CommandResult runGit(RunEntity run, String operationName, List<String> command) {
        return runGit(run, projectRoot(run), operationName, command);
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

    private List<String> buildRemoteCommand(RunEntity run, List<String> gitArgs) {
        Project project = projectRepository.findById(run.getProjectId())
                .orElseThrow(() -> new NotFoundException("Project not found: " + run.getProjectId()));
        String repoUrl = TextUtil.trimToNull(project.getRepoUrl());
        List<String> command = new ArrayList<>(List.of("git", "-C", projectRoot(run).toString()));
        if (repoUrl != null && isHttpRepoUrl(repoUrl)) {
            String token = TextUtil.trimToNull(settingsService.getRuntimeSettings().scmApiToken());
            if (token != null) {
                String username = TextUtil.trimToNull(settingsService.getRuntimeSettings().gitUsername());
                if (username == null) {
                    username = DEFAULT_PUSH_USER;
                }
                command.add("-c");
                command.add("http.extraHeader=Authorization: Basic " + encodeBasicAuth(username, token));
            }
        }
        command.addAll(gitArgs);
        return command;
    }

    private List<String> buildRemoteCommand(RunEntity run, RunRepositoryWorkspace repository, List<String> gitArgs) {
        String repoUrl = TextUtil.trimToNull(repository.repoUrl());
        List<String> command = new ArrayList<>(List.of("git", "-C", repository.root().toString()));
        if (repoUrl != null && isHttpRepoUrl(repoUrl)) {
            String token = TextUtil.trimToNull(settingsService.getRuntimeSettings().scmApiToken());
            if (token != null) {
                String username = TextUtil.trimToNull(settingsService.getRuntimeSettings().gitUsername());
                if (username == null) {
                    username = DEFAULT_PUSH_USER;
                }
                command.add("-c");
                command.add("http.extraHeader=Authorization: Basic " + encodeBasicAuth(username, token));
            }
        }
        command.addAll(gitArgs);
        return command;
    }

    private boolean isHttpRepoUrl(String repoUrl) {
        try {
            String scheme = URI.create(repoUrl).getScheme();
            return "http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme);
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private String encodeBasicAuth(String username, String token) {
        return Base64.getEncoder()
                .encodeToString((username + ":" + token).getBytes(StandardCharsets.UTF_8));
    }

    private Path projectRoot(RunEntity run) {
        return runWorkspacePaths.resolveProjectRoot(run);
    }

    private List<String> gitAddAllCommand(RunEntity run, Path root) {
        if (root.equals(runWorkspacePaths.resolveRunWorkspaceRoot(run))) {
            return List.of("git", "-C", root.toString(), "add", "-A", "--", ".", ":(top,exclude).hgsdlc/**");
        }
        return List.of("git", "-C", root.toString(), "add", "-A", "--", ".");
    }

    private List<String> gitCleanCommand(RunEntity run) {
        Path root = projectRoot(run);
        return gitCleanCommand(run, root);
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

    private String buildSnapshotCommitMessage(RunEntity run, GateInstanceEntity gate, String comment, String username) {
        StringBuilder message = new StringBuilder()
                .append("hgdlc(takeover): handoff snapshot gate=").append(gate.getId())
                .append(" run=").append(run.getId());
        String normalizedComment = TextUtil.trimToNull(comment);
        String normalizedUsername = TextUtil.trimToNull(username);
        if (normalizedUsername != null || normalizedComment != null) {
            message.append("\n\n");
        }
        if (normalizedUsername != null) {
            message.append("Takeover-Started-By: ").append(normalizedUsername);
        }
        if (normalizedComment != null) {
            if (normalizedUsername != null) {
                message.append('\n');
            }
            message.append("Takeover-Comment: ").append(normalizedComment);
        }
        return message.toString();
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
