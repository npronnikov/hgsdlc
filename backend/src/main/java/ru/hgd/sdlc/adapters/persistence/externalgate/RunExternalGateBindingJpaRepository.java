package ru.hgd.sdlc.adapters.persistence.externalgate;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.domain.externalgate.RunExternalGateBindingEntity;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RunExternalGateBindingJpaRepository extends JpaRepository<RunExternalGateBindingEntity, UUID> {
    Optional<RunExternalGateBindingEntity> findByRunIdAndNodeId(UUID runId, String nodeId);

    List<RunExternalGateBindingEntity> findByRunId(UUID runId);

    boolean existsByAdapterId(String adapterId);
}
