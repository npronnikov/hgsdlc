package ru.hgd.sdlc.application.project.port.out;

import ru.hgd.sdlc.domain.project.Project;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ProjectRepository {
    List<Project> findAllByOrderByUpdatedAtDesc();

    List<Project> findByTeamIdOrderByUpdatedAtDesc(UUID teamId);

    List<Project> findAllById(Iterable<UUID> projectIds);

    List<Project> findByLastRunIdIn(Collection<UUID> runIds);

    Optional<Project> findById(UUID projectId);

    Optional<Project> lockById(UUID projectId);

    Optional<Project> findByIdAndTeamId(UUID projectId, UUID teamId);

    Project save(Project project);

    Project saveAndFlush(Project project);

    List<Project> saveAll(List<Project> projects);

    int clearScmProviderId(UUID scmProviderId);
}
