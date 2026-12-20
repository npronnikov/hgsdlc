package ru.hgd.sdlc.adapters.persistence.settings;

import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.settings.port.out.ScmProviderConfigRepository;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Transactional
public class ScmProviderConfigRepositoryImpl implements ScmProviderConfigRepository {
    private final ScmProviderConfigJpaRepository repository;

    public ScmProviderConfigRepositoryImpl(ScmProviderConfigJpaRepository repository) {
        this.repository = repository;
    }

    @Override
    public List<ScmProviderConfig> findAllByOrderByNameAsc() {
        return repository.findAllByOrderByNameAsc().stream().map(ScmProviderPersistenceEntity::toDomain).toList();
    }

    @Override
    public Optional<ScmProviderConfig> findById(UUID id) {
        return repository.findById(id).map(ScmProviderPersistenceEntity::toDomain);
    }

    @Override
    public Optional<ScmProviderConfig> findCurrentById(UUID id) {
        return repository.findCurrentById(id);
    }

    @Override
    public Optional<ScmProviderConfig> findByNameIgnoreCase(String name) {
        return repository.findByNameIgnoreCase(name).map(ScmProviderPersistenceEntity::toDomain);
    }

    @Override
    public ScmProviderConfig saveAndFlush(ScmProviderConfig provider) {
        return repository.saveAndFlush(ScmProviderPersistenceEntity.fromDomain(provider)).toDomain();
    }

    @Override
    public void delete(ScmProviderConfig provider) {
        repository.delete(ScmProviderPersistenceEntity.fromDomain(provider));
    }
}
