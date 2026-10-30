package ru.hgd.sdlc.application.externalgate.port.out;

import ru.hgd.sdlc.domain.externalgate.RunExternalGateBindingEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RunExternalGateBindingRepository {
    Optional<RunExternalGateBindingEntity> findById(UUID id);

    Optional<RunExternalGateBindingEntity> findByRunIdAndNodeId(UUID runId, String nodeId);

    List<RunExternalGateBindingEntity> findByRunId(UUID runId);

    RunExternalGateBindingEntity save(RunExternalGateBindingEntity entity);

    boolean existsByAdapterId(String adapterId);

    boolean existsByAdapterIdAndRunStatusIn(String adapterId, List<RunStatus> statuses);

    boolean existsByRunIdAndDeletedAdapter(UUID runId);

    void assertRunAdaptersAvailable(UUID runId);
}
