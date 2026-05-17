package ru.hgd.sdlc.application.auth.port.out;

import ru.hgd.sdlc.domain.auth.ApiKeyEntity;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ApiKeyRepository {
    ApiKeyEntity save(ApiKeyEntity entity);
    Optional<ApiKeyEntity> findById(UUID id);
    Optional<ApiKeyEntity> findByKeyPrefix(String keyPrefix);
    List<ApiKeyEntity> findAll();
    void flush();

    void deleteExpiredRevokedBefore(java.time.Instant threshold);
}
