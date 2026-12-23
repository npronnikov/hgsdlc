package ru.hgd.sdlc.application.project.port.in;

import ru.hgd.sdlc.domain.project.ProjectRepositoryEntity;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Project-owned configured repository aliases, returned as detached values. */
public interface ProjectRepositoryQueries {
    List<ProjectRepositoryEntity> findByProjectIdOrderByAliasAsc(UUID projectId);
    List<ProjectRepositoryEntity> findByProjectIdInOrderByProjectIdAscAliasAsc(Collection<UUID> projectIds);
    Optional<ProjectRepositoryEntity> findByProjectIdAndAlias(UUID projectId, String alias);
}
