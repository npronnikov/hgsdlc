package ru.hgd.sdlc.application.project.port.out;

import ru.hgd.sdlc.domain.project.ProjectLaunchProfileEntity;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ProjectLaunchProfileRepository {

    ProjectLaunchProfileEntity save(ProjectLaunchProfileEntity entity);

    Optional<ProjectLaunchProfileEntity> findByIdAndProjectId(UUID id, UUID projectId);

    Optional<ProjectLaunchProfileEntity> findByProjectIdAndName(UUID projectId, String name);

    List<ProjectLaunchProfileEntity> findByProjectIdOrderByNameAsc(UUID projectId);

    List<ProjectLaunchProfileEntity> findByProjectIdIn(List<UUID> projectIds);

    void deleteById(UUID id);
}
