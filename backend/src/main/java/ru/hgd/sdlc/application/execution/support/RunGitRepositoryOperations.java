package ru.hgd.sdlc.application.execution.support;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.result.CommandResult;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.settings.ScmGitAuthService;
import ru.hgd.sdlc.application.settings.ScmProviderConfigService;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

@Component
public class RunGitRepositoryOperations {
    private final RunGitCommandRunner gitCommandRunner;
    private final RunWorkspacePaths runWorkspacePaths;
    private final ProjectRepository projectRepository;
    private final ScmProviderConfigService scmProviderConfigService;
    private final ScmGitAuthService scmGitAuthService;

    public RunGitRepositoryOperations(
            RunGitCommandRunner gitCommandRunner,
            RunWorkspacePaths runWorkspacePaths,
            ProjectRepository projectRepository,
            ScmProviderConfigService scmProviderConfigService,
            ScmGitAuthService scmGitAuthService
    ) {
        this.gitCommandRunner = gitCommandRunner;
        this.runWorkspacePaths = runWorkspacePaths;
        this.projectRepository = projectRepository;
        this.scmProviderConfigService = scmProviderConfigService;
        this.scmGitAuthService = scmGitAuthService;
    }

    public boolean hasChanges(RunEntity run, RunRepositoryWorkspace repository) {
        String status = TextUtil.trimToNull(runGitOrThrow(
                run,
                repository,
                "repo_status",
                List.of("git", "status", "--porcelain")
        ).stdout());
        return status != null;
    }

    public String commitAll(RunEntity run, RunRepositoryWorkspace repository, String message) {
        runGitOrThrow(
                run,
                repository,
                "repo_add",
                gitAddAllCommand(run, repository.root())
        );
        runGitOrThrow(
                run,
                repository,
                "repo_commit",
                List.of("git", "commit", "-m", message)
        );
        CommandResult result = runGitOrThrow(
                run,
                repository,
                "repo_rev_parse",
                List.of("git", "rev-parse", "--verify", "HEAD")
        );
        String sha = TextUtil.trimToNull(result.stdout());
        if (sha == null) {
            throw new ValidationException("Failed to resolve repository commit sha for " + repository.alias());
        }
        return sha.split("\\R", 2)[0].trim();
    }

    public void pushWorkBranch(RunEntity run, RunRepositoryWorkspace repository, String remoteName) {
        List<String> command = List.of("git", "push", "--set-upstream", remoteName, repository.workBranch());
        ScmProviderConfig provider = resolveRunScmProvider(run);
        if (provider != null) {
            command = scmGitAuthService.applyHttpAuth(command, repository.repoUrl(), provider);
        }
        runGitOrThrow(
                run,
                repository,
                "repo_push_work_branch",
                command
        );
    }

    public void resetWorkBranchToCommit(RunEntity run, RunRepositoryWorkspace repository, String commitSha) {
        runGitOrThrow(
                run,
                repository,
                "repo_checkout_work_branch",
                List.of("git", "checkout", repository.workBranch())
        );
        runGitOrThrow(
                run,
                repository,
                "repo_reset_work_branch",
                List.of("git", "reset", "--hard", commitSha)
        );
        runGitOrThrow(
                run,
                repository,
                "repo_clean_work_branch",
                gitCleanCommand(run, repository.root())
        );
    }

    private CommandResult runGitOrThrow(
            RunEntity run,
            RunRepositoryWorkspace repository,
            String operationName,
            List<String> command
    ) {
        Path operationRoot = runWorkspacePaths.resolveRunScopeRoot(runWorkspacePaths.resolveRunWorkspaceRoot(run))
                .resolve(".runtime")
                .resolve("repositories")
                .resolve(repository.alias());
        Path stdoutPath = operationRoot.resolve(operationName + "-" + System.nanoTime() + ".stdout.log");
        Path stderrPath = operationRoot.resolve(operationName + "-" + System.nanoTime() + ".stderr.log");
        try {
            CommandResult result = gitCommandRunner.runGitCommand(
                    run.getId(), command, repository.root(), stdoutPath, stderrPath);
            if (result.exitCode() == 0) {
                return result;
            }
            throw new ValidationException(
                    operationName + " failed for repository " + repository.alias()
                            + ": " + TextUtil.truncate(TextUtil.trimToNull(result.stderr()), 1000)
            );
        } catch (IOException ex) {
            throw new ValidationException(operationName + " failed for repository " + repository.alias());
        }
    }

    private List<String> gitAddAllCommand(RunEntity run, Path root) {
        if (root.equals(runWorkspacePaths.resolveRunWorkspaceRoot(run))) {
            return List.of("git", "add", "-A", "--", ".", ":(top,exclude).hgsdlc/**");
        }
        return List.of("git", "add", "-A", "--", ".");
    }

    private List<String> gitCleanCommand(RunEntity run, Path root) {
        if (root.equals(runWorkspacePaths.resolveRunWorkspaceRoot(run))) {
            return List.of("git", "clean", "-fd", "-e", ".hgsdlc/");
        }
        return List.of("git", "clean", "-fd");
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
}
