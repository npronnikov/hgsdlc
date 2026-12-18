package ru.hgd.sdlc.adapters.persistence.project;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ProjectJpaRepository extends JpaRepository<ProjectPersistenceEntity, UUID> {
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Project p where p.id = :projectId")
    Optional<ProjectPersistenceEntity> lockById(@Param("projectId") UUID projectId);

    List<ProjectPersistenceEntity> findAllByOrderByUpdatedAtDesc();

    List<ProjectPersistenceEntity> findByTeamIdOrderByUpdatedAtDesc(UUID teamId);

    List<ProjectPersistenceEntity> findByLastRunIdIn(Collection<UUID> runIds);

    Optional<ProjectPersistenceEntity> findByIdAndTeamId(UUID projectId, UUID teamId);

    @Modifying
    @Query("update Project p set p.scmProviderId = null where p.scmProviderId = :scmProviderId")
    int clearScmProviderId(@Param("scmProviderId") UUID scmProviderId);

}
