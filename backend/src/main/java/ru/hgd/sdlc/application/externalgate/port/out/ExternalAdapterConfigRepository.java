package ru.hgd.sdlc.application.externalgate.port.out;

import ru.hgd.sdlc.domain.externalgate.ExternalAdapterConfigEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalAdapterStatus;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ExternalAdapterConfigRepository {
    List<ExternalAdapterConfigEntity> findByTeamId(UUID teamId);

    List<ExternalAdapterConfigEntity> findActiveByTeamAndProviderType(UUID teamId, String providerType);

    Optional<ExternalAdapterConfigEntity> findById(String id);

    ExternalAdapterConfigEntity save(ExternalAdapterConfigEntity entity);

    void deleteById(String id);

    Optional<ExternalAdapterStatus> findStatusById(String id);
}
