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
    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;

    public ExternalAdapterConfigRepositoryImpl(ExternalAdapterConfigJpaRepository repository) {
        this.repository = repository;
    }

    @Override
    public List<ExternalAdapterConfigEntity> findByProjectId(UUID projectId) {
        return repository.findByProjectIdOrderByDisplayNameAsc(projectId).stream()
                .filter(a -> a.getDeletedAt() == null).map(ExternalAdapterPersistenceEntity::toDomain).toList();
    }

    @Override
    public List<ExternalAdapterConfigEntity> findActiveByProjectIdAndProviderType(UUID projectId, String providerType) {
        return repository.findByProjectIdAndStatusAndProviderType(projectId, ExternalAdapterStatus.ACTIVE, providerType)
                .stream().filter(a -> a.getDeletedAt() == null).map(ExternalAdapterPersistenceEntity::toDomain).toList();
    }

    @Override
    public Optional<ExternalAdapterConfigEntity> findById(String id) {
        return repository.findById(id).map(ExternalAdapterPersistenceEntity::toDomain);
    }

    @Override
    public Optional<ExternalAdapterConfigEntity> lockById(String id) {
        var locked = repository.lockById(id);
        // A selection query may have loaded the adapter before another writer committed.
        locked.ifPresent(adapter -> entityManager.refresh(adapter, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE));
        return locked.map(ExternalAdapterPersistenceEntity::toDomain);
    }

    @Override
    public ExternalAdapterConfigEntity save(ExternalAdapterConfigEntity entity) {
        return repository.saveAndFlush(ExternalAdapterPersistenceEntity.fromDomain(entity)).toDomain();
    }

    @Override
    public void deleteById(String id) {
        repository.deleteById(id);
    }

    @Override
    public Optional<ExternalAdapterStatus> findStatusById(String id) {
        return repository.findById(id).filter(a -> a.getDeletedAt() == null)
                .map(ExternalAdapterPersistenceEntity::getStatus);
    }
}
