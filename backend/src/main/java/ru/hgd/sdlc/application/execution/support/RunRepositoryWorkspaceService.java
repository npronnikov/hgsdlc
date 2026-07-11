package ru.hgd.sdlc.application.execution.support;

import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.RepositoryAlias;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.nio.file.Path;
import java.util.List;

@Service
public class RunRepositoryWorkspaceService {
    private final RunRepositoryRepository runRepositoryRepository;
    private final RunWorkspacePaths runWorkspacePaths;
    private final ProjectRepository projectRepository;

    public RunRepositoryWorkspaceService(
            RunRepositoryRepository runRepositoryRepository,
            RunWorkspacePaths runWorkspacePaths,
            ProjectRepository projectRepository
    ) {
        this.runRepositoryRepository = runRepositoryRepository;
        this.runWorkspacePaths = runWorkspacePaths;
        this.projectRepository = projectRepository;
    }

    public List<RunRepositoryWorkspace> repositoriesForRun(RunEntity run) {
        Path runRoot = runWorkspacePaths.resolveRunWorkspaceRoot(run);
        var repositories = runRepositoryRepository.findByRunIdOrderByPrimaryDescAliasAsc(run.getId());
        if (repositories.isEmpty()) {
            Project project = run.getProjectId() == null
                    ? null
                    : projectRepository.findById(run.getProjectId())
                            .orElseThrow(() -> new NotFoundException("Project not found: " + run.getProjectId()));
            return List.of(new RunRepositoryWorkspace(
                    run.getId(),
                    RepositoryAlias.PRIMARY,
                    runWorkspacePaths.resolvePrimaryRepositoryRoot(run),
                    project == null ? null : project.getRepoUrl(),
                    run.getTargetBranch(),
                    run.getWorkBranch(),
                    run.getBaseHeadSha(),
                    true
            ));
        }
        return repositories.stream()
                .map(repo -> new RunRepositoryWorkspace(
                        run.getId(),
                        repo.getAlias(),
                        runRoot.resolve(repo.getAlias()).toAbsolutePath().normalize(),
                        repo.getRepoUrl(),
                        repo.getTargetBranch(),
                        repo.getWorkBranch(),
                        repo.getBaseHeadSha(),
                        repo.isPrimaryRepo()
                ))
                .toList();
    }
}
