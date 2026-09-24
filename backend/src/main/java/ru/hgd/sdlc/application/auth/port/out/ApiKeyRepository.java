package ru.hgd.sdlc.application.auth.port.out;

import ru.hgd.sdlc.domain.auth.ApiKeyEntity;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ApiKeyRepository {
    ApiKeyEntity save(ApiKeyEntity entity);
    Optional<ApiKeyEntity> findById(UUID id);
    Optional<ApiKeyEntity> findByKeyPrefix(String keyPrefix);
    List<ApiKeyEntity> findAll();

    /** Bulk last_used_at touch: telemetry only, must not version-bump or load the entity. */
    void touchLastUsed(UUID id, Instant now);

    void deleteExpiredRevokedBefore(Instant threshold);
}
