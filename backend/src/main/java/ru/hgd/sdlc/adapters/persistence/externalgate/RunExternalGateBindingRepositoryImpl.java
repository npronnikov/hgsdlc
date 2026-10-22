package ru.hgd.sdlc.adapters.persistence.externalgate;

import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.externalgate.port.out.RunExternalGateBindingRepository;
import ru.hgd.sdlc.domain.externalgate.RunExternalGateBindingEntity;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@Transactional
public class RunExternalGateBindingRepositoryImpl implements RunExternalGateBindingRepository {
    private final RunExternalGateBindingJpaRepository repository;

    public RunExternalGateBindingRepositoryImpl(RunExternalGateBindingJpaRepository repository) {
        this.repository = repository;
    }

    @Override
    public Optional<RunExternalGateBindingEntity> findById(UUID id) {
        return repository.findById(id);
    }

    @Override
    public Optional<RunExternalGateBindingEntity> findByRunIdAndNodeId(UUID runId, String nodeId) {
        return repository.findByRunIdAndNodeId(runId, nodeId);
    }

    @Override
    public List<RunExternalGateBindingEntity> findByRunId(UUID runId) {
        return repository.findByRunId(runId);
    }

    @Override
    public RunExternalGateBindingEntity save(RunExternalGateBindingEntity entity) {
        return repository.save(entity);
    }

    @Override
    public boolean existsByAdapterId(String adapterId) {
        return repository.existsByAdapterId(adapterId);
    }
}
