package ru.hgd.sdlc.application.project.port.out;

import ru.hgd.sdlc.domain.project.Project;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ProjectRepository {
    List<Project> findAllByOrderByUpdatedAtDesc();

    List<Project> findAllById(Iterable<UUID> projectIds);

    Optional<Project> findById(UUID projectId);

    Optional<Project> findFirstByRepoUrl(String repoUrl);

    Project save(Project project);
}
