package ru.hgd.sdlc.adapters.persistence.project;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.hgd.sdlc.domain.project.Project;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ProjectJpaRepository extends JpaRepository<Project, UUID> {
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Project p where p.id = :projectId")
    Optional<Project> lockById(@Param("projectId") UUID projectId);

    List<Project> findAllByOrderByUpdatedAtDesc();

    List<Project> findByTeamIdOrderByUpdatedAtDesc(UUID teamId);

    List<Project> findByLastRunIdIn(Collection<UUID> runIds);

    Optional<Project> findByIdAndTeamId(UUID projectId, UUID teamId);

    @Modifying
    @Query("update Project p set p.scmProviderId = null where p.scmProviderId = :scmProviderId")
    int clearScmProviderId(@Param("scmProviderId") UUID scmProviderId);

}
