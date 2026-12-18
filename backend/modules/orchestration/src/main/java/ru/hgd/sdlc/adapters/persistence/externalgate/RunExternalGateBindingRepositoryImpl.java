package ru.hgd.sdlc.adapters.persistence.externalgate;

import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.externalgate.port.out.RunExternalGateBindingRepository;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalAdapterRuntimeQueries;
import ru.hgd.sdlc.domain.externalgate.RunExternalGateBindingEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@Transactional
public class RunExternalGateBindingRepositoryImpl implements RunExternalGateBindingRepository {
    private final RunExternalGateBindingJpaRepository repository;
    private final ExternalAdapterRuntimeQueries adapters;

    public RunExternalGateBindingRepositoryImpl(RunExternalGateBindingJpaRepository repository,
            ExternalAdapterRuntimeQueries adapters) {
        this.repository = repository;
        this.adapters = adapters;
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

    @Override
    public boolean existsByAdapterIdAndRunStatusIn(String adapterId, List<RunStatus> statuses) {
        return repository.existsByAdapterIdAndRunStatusIn(adapterId, statuses);
    }

    @Override
    public boolean existsByAdapterIdAndActiveRun(String adapterId) {
        return repository.existsByAdapterIdAndRunStatusIn(adapterId, RunStatus.activeStatuses());
    }

    @Override
    public boolean existsByRunIdAndDeletedAdapter(UUID runId) {
        return repository.existsByRunIdAndDeletedAdapter(runId);
    }

    @Override
    public void assertRunAdaptersAvailable(UUID runId) {
        List<String> ids = repository.findByRunId(runId).stream().map(RunExternalGateBindingEntity::getAdapterId)
                .distinct().sorted().toList();
        for (String id : ids) {
            var adapter = adapters.lockById(id).orElse(null);
            if (adapter == null || adapter.getDeletedAt() != null
                    || adapter.getStatus() != ru.hgd.sdlc.domain.externalgate.ExternalAdapterStatus.ACTIVE) {
                throw new ConflictException("External Gate adapter is unavailable: " + id);
            }
        }
    }
}
