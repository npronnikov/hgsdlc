package ru.hgd.sdlc.application.project.port.in;

import ru.hgd.sdlc.domain.project.Project;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Public, detached project lookups. */
public interface ProjectQueries {
    List<Project> findAllByOrderByUpdatedAtDesc();
    List<Project> findByTeamIdOrderByUpdatedAtDesc(UUID teamId);
    List<Project> findAllById(Iterable<UUID> projectIds);
    Optional<Project> findById(UUID projectId);
    Optional<Project> findByIdAndTeamId(UUID projectId, UUID teamId);
}
