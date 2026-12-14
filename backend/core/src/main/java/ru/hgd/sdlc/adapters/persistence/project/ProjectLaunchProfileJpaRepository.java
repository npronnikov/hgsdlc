package ru.hgd.sdlc.adapters.persistence.project;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.domain.project.ProjectLaunchProfileEntity;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ProjectLaunchProfileJpaRepository extends JpaRepository<ProjectLaunchProfileEntity, UUID> {

    Optional<ProjectLaunchProfileEntity> findByIdAndProjectId(UUID id, UUID projectId);

    Optional<ProjectLaunchProfileEntity> findByProjectIdAndName(UUID projectId, String name);

    List<ProjectLaunchProfileEntity> findByProjectIdOrderByNameAsc(UUID projectId);

    List<ProjectLaunchProfileEntity> findByProjectIdIn(List<UUID> projectIds);
}
