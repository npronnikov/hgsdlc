package ru.hgd.sdlc.adapters.persistence.project;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ProjectRepositoryRefJpaRepository extends JpaRepository<ProjectRepositoryRefPersistenceEntity, UUID> {
    List<ProjectRepositoryRefPersistenceEntity> findByProjectIdOrderByAliasAsc(UUID projectId);

    List<ProjectRepositoryRefPersistenceEntity> findByProjectIdInOrderByProjectIdAscAliasAsc(Collection<UUID> projectIds);

    Optional<ProjectRepositoryRefPersistenceEntity> findByProjectIdAndAlias(UUID projectId, String alias);

    void deleteByProjectIdAndAliasIn(UUID projectId, Collection<String> aliases);
}
