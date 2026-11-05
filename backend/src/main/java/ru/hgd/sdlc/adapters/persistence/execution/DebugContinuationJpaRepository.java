package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.domain.execution.DebugContinuationEntity;
import ru.hgd.sdlc.domain.execution.DebugContinuationStatus;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DebugContinuationJpaRepository extends JpaRepository<DebugContinuationEntity, UUID> {
    Optional<DebugContinuationEntity> findByIdAndRunId(UUID id, UUID runId);
    Optional<DebugContinuationEntity> findByRunIdAndRequestKey(UUID runId, String requestKey);
    Optional<DebugContinuationEntity> findFirstByRunIdOrderByCreatedAtDescIdDesc(UUID runId);
    List<DebugContinuationEntity> findByRunIdAndStatusNot(UUID runId, DebugContinuationStatus status);
}
