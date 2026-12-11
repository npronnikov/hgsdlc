package ru.hgd.sdlc.application.execution.support;

import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceRootProvider;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.file.Path;
import java.util.List;

@Service
public class RunRepositoryWorkspaceService {
    private final RunRepositoryRepository runRepositoryRepository;
    private final WorkspaceRootProvider workspaceRootProvider;

    public RunRepositoryWorkspaceService(
            RunRepositoryRepository runRepositoryRepository,
            WorkspaceRootProvider workspaceRootProvider
    ) {
        this.runRepositoryRepository = runRepositoryRepository;
        this.workspaceRootProvider = workspaceRootProvider;
    }

    public List<RunRepositoryWorkspace> repositoriesForRun(RunEntity run) {
        Path runRoot = runRoot(run);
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

    /**
     * Корень первичного репозитория рана по его фактическому alias:
     * {@code <runRoot>/<alias>} вместо жёсткого slug "main" (alias может отличаться,
     * когда проект создан из URL репозитория — alias выводится из имени репозитория).
     * Для ранов без repo-биндингов — легаси-путь {@code <runRoot>/main}.
     */
    public Path primaryRepositoryRoot(RunEntity run) {
        var repositories = runRepositoryRepository.findByRunIdOrderBySelectionOrderAscAliasAsc(run.getId());
        if (repositories.isEmpty()) {
            return repositoryRoot(runRoot(run), "main");
        }
        return repositoryRoot(runRoot(run), repositories.getFirst().getAlias());
    }

    private Path runRoot(RunEntity run) {
        return RunWorkspaceRoot.resolveRunRoot(run.getWorkspaceRoot(), run.getId(), workspaceRootProvider);
    }

    private Path repositoryRoot(Path runRoot, String alias) {
        return runRoot.resolve(alias).toAbsolutePath().normalize();
    }
}
