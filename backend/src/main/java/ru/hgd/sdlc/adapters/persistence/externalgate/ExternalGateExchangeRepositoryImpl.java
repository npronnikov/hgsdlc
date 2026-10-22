package ru.hgd.sdlc.adapters.persistence.externalgate;

import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateExchangeRepository;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExchangeDirection;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExchangeEntity;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@Transactional
public class ExternalGateExchangeRepositoryImpl implements ExternalGateExchangeRepository {
    private final ExternalGateExchangeJpaRepository repository;

    public ExternalGateExchangeRepositoryImpl(ExternalGateExchangeJpaRepository repository) {
        this.repository = repository;
    }

    @Override
    public ExternalGateExchangeEntity save(ExternalGateExchangeEntity entity) {
        return repository.save(entity);
    }

    @Override
    public Optional<ExternalGateExchangeEntity> findById(UUID id) {
        return repository.findById(id);
    }

    @Override
    public List<ExternalGateExchangeEntity> findByExecutionIdOrderBySequenceNo(UUID executionId) {
        return repository.findByExecutionIdOrderBySequenceNoAsc(executionId);
    }

    @Override
    public Optional<ExternalGateExchangeEntity> findFirstByExecutionId(UUID executionId) {
        return repository.findFirstByExecutionIdOrderBySequenceNoAsc(executionId);
    }

    @Override
    public List<ExternalGateExchangeEntity> findByExecutionIdOrderBySequenceNoDesc(UUID executionId) {
        return repository.findByExecutionIdOrderBySequenceNoDesc(executionId);
    }

    @Override
    public Optional<ExternalGateExchangeEntity> findDuplicate(
            UUID executionId,
            ExternalGateExchangeDirection direction,
            String dedupeKey
    ) {
        return repository.findByExecutionIdAndDirectionAndDedupeKey(executionId, direction, dedupeKey);
    }

    @Override
    public int findMaxSequenceNo(UUID executionId) {
        return repository.findMaxSequenceNo(executionId);
    }

    @Override
    public void deleteById(UUID id) {
        repository.deleteById(id);
    }
}
