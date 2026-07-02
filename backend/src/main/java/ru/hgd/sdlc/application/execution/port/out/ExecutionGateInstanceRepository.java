package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateStatus;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ExecutionGateInstanceRepository {
    Optional<GateInstanceEntity> findById(UUID id);

    Optional<GateInstanceEntity> findByIdAndProjectTeamId(UUID id, UUID teamId);

    GateInstanceEntity save(GateInstanceEntity gate);

    Optional<GateInstanceEntity> findFirstByRunIdAndStatusInOrderByOpenedAtDesc(
            UUID runId,
            Collection<GateStatus> statuses
    );

    long countByStatusIn(Collection<GateStatus> statuses);

    List<GateInstanceEntity> findByStatusInOrderByOpenedAtAsc(Collection<GateStatus> statuses);

    List<GateInstanceEntity> findByStatusInAndProjectTeamIdOrderByOpenedAtAsc(
            Collection<GateStatus> statuses,
            UUID teamId
    );

    List<GateInstanceEntity> findByRunIdOrderByOpenedAtDesc(UUID runId);

    List<GateInstanceEntity> findByRunIdInOrderByOpenedAtDesc(Collection<UUID> runIds);

    void deleteByRunIdIn(Collection<UUID> runIds);
}
