package ru.hgd.sdlc.application.project.port.out;

import ru.hgd.sdlc.application.project.port.in.ProjectRepositoryQueries;
import ru.hgd.sdlc.domain.project.ProjectRepositoryEntity;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface ProjectRepositoryRefRepository extends ProjectRepositoryQueries {
    List<ProjectRepositoryEntity> saveAll(List<ProjectRepositoryEntity> repositories);
    void deleteByProjectIdAndAliasIn(UUID projectId, Collection<String> aliases);
}
