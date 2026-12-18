package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.domain.execution.DebugContinuationEntity;
import ru.hgd.sdlc.domain.execution.DebugContinuationStatus;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DebugContinuationRepository {
    Optional<DebugContinuationEntity> findByIdAndRunId(UUID id, UUID runId);
    Optional<DebugContinuationEntity> findByRunIdAndRequestKey(UUID runId, String requestKey);
    Optional<DebugContinuationEntity> findLatestByRunId(UUID runId);
    List<DebugContinuationEntity> findByRunIdAndStatusNot(UUID runId, DebugContinuationStatus status);
    DebugContinuationEntity save(DebugContinuationEntity operation);
}
