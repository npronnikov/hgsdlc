package ru.hgd.sdlc.application.externalgate.port.out;

import ru.hgd.sdlc.domain.externalgate.ExternalAdapterConfigEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalAdapterStatus;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ExternalAdapterConfigRepository {
    List<ExternalAdapterConfigEntity> findByProjectId(UUID projectId);

    List<ExternalAdapterConfigEntity> findActiveByProjectIdAndProviderType(UUID projectId, String providerType);

    Optional<ExternalAdapterConfigEntity> findById(String id);

    Optional<ExternalAdapterConfigEntity> lockById(String id);

    ExternalAdapterConfigEntity save(ExternalAdapterConfigEntity entity);

    void deleteById(String id);

    Optional<ExternalAdapterStatus> findStatusById(String id);

    void markSecretDeletedAndFinalize(String id);

    List<ExternalAdapterConfigEntity> findPendingSecretCleanup();
}
