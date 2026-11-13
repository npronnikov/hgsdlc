package ru.hgd.sdlc.adapters.persistence.externalgate;

import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalAdapterConfigRepository;
import ru.hgd.sdlc.domain.externalgate.ExternalAdapterConfigEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalAdapterStatus;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@Transactional
public class ExternalAdapterConfigRepositoryImpl implements ExternalAdapterConfigRepository {
    private final ExternalAdapterConfigJpaRepository repository;
    private final RunExternalGateBindingJpaRepository bindings;
    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;

    public ExternalAdapterConfigRepositoryImpl(ExternalAdapterConfigJpaRepository repository,
            RunExternalGateBindingJpaRepository bindings) {
        this.repository = repository;
        this.bindings = bindings;
    }

    @Override
    public List<ExternalAdapterConfigEntity> findByProjectId(UUID projectId) {
        return repository.findByProjectIdOrderByDisplayNameAsc(projectId).stream()
                .filter(a -> a.getDeletedAt() == null).toList();
    }

    @Override
    public List<ExternalAdapterConfigEntity> findActiveByProjectIdAndProviderType(UUID projectId, String providerType) {
        return repository.findByProjectIdAndStatusAndProviderType(projectId, ExternalAdapterStatus.ACTIVE, providerType)
                .stream().filter(a -> a.getDeletedAt() == null).toList();
    }

    @Override
    public Optional<ExternalAdapterConfigEntity> findById(String id) {
        return repository.findById(id);
    }

    @Override
    public Optional<ExternalAdapterConfigEntity> lockById(String id) {
        var locked = repository.lockById(id);
        // A selection query may have loaded the adapter before another writer committed.
        locked.ifPresent(adapter -> entityManager.refresh(adapter, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE));
        return locked;
    }

    @Override
    public ExternalAdapterConfigEntity save(ExternalAdapterConfigEntity entity) {
        return repository.save(entity);
    }

    @Override
    public void deleteById(String id) {
        repository.deleteById(id);
    }

    @Override
    public Optional<ExternalAdapterStatus> findStatusById(String id) {
        return repository.findById(id).filter(a -> a.getDeletedAt() == null)
                .map(ExternalAdapterConfigEntity::getStatus);
    }

    @Override
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public void markSecretDeletedAndFinalize(String id) {
        repository.lockById(id).ifPresent(adapter -> {
            if (adapter.getDeletedAt() == null) return;
            adapter.setSecretDeletedAt(java.time.Instant.now());
            repository.saveAndFlush(adapter);
            if (!bindings.existsByAdapterId(id)) repository.delete(adapter);
        });
    }

    @Override
    public List<ExternalAdapterConfigEntity> findPendingSecretCleanup() {
        return repository.findByDeletedAtIsNotNullAndSecretDeletedAtIsNull();
    }
}
