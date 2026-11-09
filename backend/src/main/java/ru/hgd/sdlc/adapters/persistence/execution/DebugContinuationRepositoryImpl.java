package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.stereotype.Repository;
import ru.hgd.sdlc.application.execution.port.out.DebugContinuationRepository;
import ru.hgd.sdlc.domain.execution.DebugContinuationEntity;
import ru.hgd.sdlc.domain.execution.DebugContinuationStatus;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class DebugContinuationRepositoryImpl implements DebugContinuationRepository {
    private final DebugContinuationJpaRepository repository;

    public DebugContinuationRepositoryImpl(DebugContinuationJpaRepository repository) {
        this.repository = repository;
    }

    public Optional<DebugContinuationEntity> findByIdAndRunId(UUID id, UUID runId) {
        return repository.findByIdAndRunId(id, runId);
    }

    public Optional<DebugContinuationEntity> findByRunIdAndRequestKey(UUID runId, String requestKey) {
        return repository.findByRunIdAndRequestKey(runId, requestKey);
    }

    public Optional<DebugContinuationEntity> findLatestByRunId(UUID runId) {
        return repository.findFirstByRunIdOrderByCreatedAtDescIdDesc(runId);
    }

    public List<DebugContinuationEntity> findByRunIdAndStatusNot(UUID runId, DebugContinuationStatus status) {
        return repository.findByRunIdAndStatusNot(runId, status);
    }

    public DebugContinuationEntity save(DebugContinuationEntity operation) {
        return repository.saveAndFlush(operation);
    }
}
