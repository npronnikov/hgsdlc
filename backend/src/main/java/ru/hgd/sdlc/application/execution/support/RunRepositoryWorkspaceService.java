package ru.hgd.sdlc.application.execution.support;

import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.file.Path;
import java.util.List;

@Service
public class RunRepositoryWorkspaceService {
    private final RunRepositoryRepository runRepositoryRepository;
    private final RunWorkspacePaths runWorkspacePaths;

    public RunRepositoryWorkspaceService(
            RunRepositoryRepository runRepositoryRepository,
            RunWorkspacePaths runWorkspacePaths
    ) {
        this.runRepositoryRepository = runRepositoryRepository;
        this.runWorkspacePaths = runWorkspacePaths;
    }

    public List<RunRepositoryWorkspace> repositoriesForRun(RunEntity run) {
        Path runRoot = runWorkspacePaths.resolveRunWorkspaceRoot(run);
        var repositories = runRepositoryRepository.findByRunIdOrderBySelectionOrderAscAliasAsc(run.getId());
        if (repositories.isEmpty()) {
            throw new ValidationException("Run repositories are missing for run " + run.getId());
        }
        return repositories.stream()
                .map(repo -> new RunRepositoryWorkspace(
                        run.getId(),
                        repo.getAlias(),
                        repositoryRoot(runRoot, repo.getAlias()),
                        repo.getRepoUrl(),
                        repo.getTargetBranch(),
                        repo.getWorkBranch(),
                        repo.getBaseHeadSha()
                ))
                .toList();
    }

    private Path repositoryRoot(Path runRoot, String alias) {
        Path primaryRoot = runRoot.resolve(RunWorkspacePaths.PRIMARY_REPOSITORY_SLUG).toAbsolutePath().normalize();
        if (RunWorkspacePaths.PRIMARY_REPOSITORY_SLUG.equals(alias)
                && !primaryRoot.toFile().exists()
                && runRoot.resolve(".git").toFile().exists()) {
            return runRoot.toAbsolutePath().normalize();
        }
        return runRoot.resolve(alias).toAbsolutePath().normalize();
    }
}
