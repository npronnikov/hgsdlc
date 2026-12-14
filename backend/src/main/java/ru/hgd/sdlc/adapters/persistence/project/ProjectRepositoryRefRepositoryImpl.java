package ru.hgd.sdlc.adapters.persistence.project;

import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.project.port.out.ProjectRepositoryRefRepository;
import ru.hgd.sdlc.domain.project.ProjectRepositoryEntity;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Transactional
public class ProjectRepositoryRefRepositoryImpl implements ProjectRepositoryRefRepository {
    private final ProjectRepositoryRefJpaRepository repository;

    public ProjectRepositoryRefRepositoryImpl(ProjectRepositoryRefJpaRepository repository) {
        this.repository = repository;
    }

    @Override
    public List<ProjectRepositoryEntity> findByProjectIdOrderByAliasAsc(UUID projectId) {
        return repository.findByProjectIdOrderByAliasAsc(projectId);
    }

    @Override
    public List<ProjectRepositoryEntity> findByProjectIdInOrderByProjectIdAscAliasAsc(Collection<UUID> projectIds) {
        if (projectIds == null || projectIds.isEmpty()) {
            return List.of();
        }
        return repository.findByProjectIdInOrderByProjectIdAscAliasAsc(projectIds);
    }

    @Override
    public Optional<ProjectRepositoryEntity> findByProjectIdAndAlias(UUID projectId, String alias) {
        return repository.findByProjectIdAndAlias(projectId, alias);
    }

    @Override
    public List<ProjectRepositoryEntity> saveAll(List<ProjectRepositoryEntity> repositories) {
        if (repositories == null || repositories.isEmpty()) {
            return List.of();
        }
        return repository.saveAll(repositories);
    }

    @Override
    public void deleteByProjectIdAndAliasIn(UUID projectId, Collection<String> aliases) {
        if (aliases == null || aliases.isEmpty()) {
            return;
        }
        repository.deleteByProjectIdAndAliasIn(projectId, aliases);
    }
}
