package ru.hgd.sdlc.adapters.persistence.externalgate;

import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateCallbackRepository;
import ru.hgd.sdlc.domain.externalgate.ExternalGateCallbackEntity;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@Transactional
public class ExternalGateCallbackRepositoryImpl implements ExternalGateCallbackRepository {

    private final ExternalGateCallbackJpaRepository repository;

    public ExternalGateCallbackRepositoryImpl(ExternalGateCallbackJpaRepository repository) {
        this.repository = repository;
    }

    @Override
    public ExternalGateCallbackEntity save(ExternalGateCallbackEntity entity) {
        return repository.save(entity);
    }

    @Override
    public Optional<ExternalGateCallbackEntity> findByExecutionIdAndDedupeKey(UUID executionId, String dedupeKey) {
        return repository.findByExecutionIdAndDedupeKey(executionId, dedupeKey);
    }

    @Override
    public List<ExternalGateCallbackEntity> findByRunId(UUID runId) {
        return repository.findByRunIdOrderByCreatedAtAsc(runId);
    }
}
