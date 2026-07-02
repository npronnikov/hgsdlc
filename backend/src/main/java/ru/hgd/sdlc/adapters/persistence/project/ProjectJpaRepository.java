package ru.hgd.sdlc.adapters.persistence.project;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.domain.project.Project;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ProjectJpaRepository extends JpaRepository<Project, UUID> {
    List<Project> findAllByOrderByUpdatedAtDesc();

    List<Project> findByTeamIdOrderByUpdatedAtDesc(UUID teamId);

    List<Project> findByLastRunIdIn(Collection<UUID> runIds);

    Optional<Project> findByIdAndTeamId(UUID projectId, UUID teamId);

    Optional<Project> findFirstByRepoUrl(String repoUrl);
}
