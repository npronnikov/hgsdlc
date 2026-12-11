package ru.hgd.sdlc.adapters.persistence.externalgate;

import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateSecretRepository;
import ru.hgd.sdlc.domain.externalgate.ExternalGateSecretEntity;

import java.util.Optional;
import java.util.UUID;

@Repository
@Transactional
public class ExternalGateSecretRepositoryImpl implements ExternalGateSecretRepository {
    private final ExternalGateSecretJpaRepository repository;

    public ExternalGateSecretRepositoryImpl(ExternalGateSecretJpaRepository repository) {
        this.repository = repository;
    }

    @Override
    public ExternalGateSecretEntity save(ExternalGateSecretEntity entity) {
        return repository.save(entity);
    }

    @Override
    public Optional<ExternalGateSecretEntity> findById(UUID id) {
        return repository.findById(id);
    }

    @Override
    public void deleteById(UUID id) {
        repository.deleteById(id);
    }
}
