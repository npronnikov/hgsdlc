package ru.hgd.sdlc.application.externalgate.port.out;

import ru.hgd.sdlc.domain.externalgate.RunExternalGateBindingEntity;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RunExternalGateBindingRepository {
    Optional<RunExternalGateBindingEntity> findById(UUID id);

    Optional<RunExternalGateBindingEntity> findByRunIdAndNodeId(UUID runId, String nodeId);

    List<RunExternalGateBindingEntity> findByRunId(UUID runId);

    RunExternalGateBindingEntity save(RunExternalGateBindingEntity entity);

    boolean existsByAdapterId(String adapterId);
}
