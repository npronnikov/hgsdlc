package ru.hgd.sdlc.adapters.persistence.project;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.domain.project.ProjectRepositoryEntity;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ProjectRepositoryRefJpaRepository extends JpaRepository<ProjectRepositoryEntity, UUID> {
    List<ProjectRepositoryEntity> findByProjectIdOrderByAliasAsc(UUID projectId);

    List<ProjectRepositoryEntity> findByProjectIdInOrderByProjectIdAscAliasAsc(Collection<UUID> projectIds);

    Optional<ProjectRepositoryEntity> findByProjectIdAndAlias(UUID projectId, String alias);

    void deleteByProjectIdAndAliasIn(UUID projectId, Collection<String> aliases);
}
