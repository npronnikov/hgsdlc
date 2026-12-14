package ru.hgd.sdlc.application.execution.support;

import ru.hgd.sdlc.application.execution.result.CommandResult;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.settings.ScmGitAuthService;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;

public class RunGitReviewRefs {
    protected static final Pattern FULL_OBJECT_ID_PATTERN = Pattern.compile("(?:[0-9a-fA-F]{40}|[0-9a-fA-F]{64})");

    private final RunGitCommandRunner gitCommandRunner;
    private final RunWorkspacePaths runWorkspacePaths;
    private final ProjectRepository projectRepository;
    private final Function<UUID, ScmProviderConfig> scmProvider;
    private final ScmGitAuthService scmGitAuthService;

    public RunGitReviewRefs(RunGitCommandRunner gitCommandRunner, RunWorkspacePaths runWorkspacePaths,
            ProjectRepository projectRepository, Function<UUID, ScmProviderConfig> scmProvider,
            ScmGitAuthService scmGitAuthService) {
        this.gitCommandRunner = gitCommandRunner;
        this.runWorkspacePaths = runWorkspacePaths;
        this.projectRepository = projectRepository;
        this.scmProvider = scmProvider;
        this.scmGitAuthService = scmGitAuthService;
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

    protected CommandResult runGitOrThrow(RunEntity run, Path workingDirectory, String operationName, List<String> command) {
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

    protected CommandResult runGit(RunEntity run, Path workingDirectory, String operationName, List<String> command) {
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

    protected List<String> buildRemoteCommand(RunEntity run, RunRepositoryWorkspace repository, List<String> gitArgs) {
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
                .map(scmProvider)
                .orElse(null);
    }

    protected String trimStdout(CommandResult result) {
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
