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

    public ExternalAdapterConfigRepositoryImpl(ExternalAdapterConfigJpaRepository repository) {
        this.repository = repository;
    }

    @Override
    public List<ExternalAdapterConfigEntity> findByProjectId(UUID projectId) {
        return repository.findByProjectIdOrderByDisplayNameAsc(projectId);
    }

    @Override
    public List<ExternalAdapterConfigEntity> findActiveByProjectIdAndProviderType(UUID projectId, String providerType) {
        return repository.findByProjectIdAndStatusAndProviderType(projectId, ExternalAdapterStatus.ACTIVE, providerType);
    }

    @Override
    public Optional<ExternalAdapterConfigEntity> findById(String id) {
        return repository.findById(id);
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
        return repository.findById(id).map(ExternalAdapterConfigEntity::getStatus);
    }
}
