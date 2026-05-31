package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateStatus;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface GateInstanceJpaRepository extends JpaRepository<GateInstanceEntity, UUID> {
    Optional<GateInstanceEntity> findFirstByRunIdAndStatusInOrderByOpenedAtDesc(
            UUID runId,
            Collection<GateStatus> statuses
    );

    long countByStatusIn(Collection<GateStatus> statuses);

    List<GateInstanceEntity> findByStatusInOrderByOpenedAtAsc(Collection<GateStatus> statuses);

    List<GateInstanceEntity> findByRunIdOrderByOpenedAtDesc(UUID runId);

    List<GateInstanceEntity> findByRunIdInOrderByOpenedAtDesc(Collection<UUID> runIds);

    void deleteByRunIdIn(Collection<UUID> runIds);
}
