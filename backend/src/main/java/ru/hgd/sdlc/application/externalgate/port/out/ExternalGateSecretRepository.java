package ru.hgd.sdlc.application.externalgate.port.out;

import ru.hgd.sdlc.domain.externalgate.ExternalGateSecretEntity;

import java.util.Optional;
import java.util.UUID;

public interface ExternalGateSecretRepository {
    ExternalGateSecretEntity save(ExternalGateSecretEntity entity);

    Optional<ExternalGateSecretEntity> findById(UUID id);

    void deleteById(UUID id);
}
