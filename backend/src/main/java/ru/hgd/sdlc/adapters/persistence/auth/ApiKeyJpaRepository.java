package ru.hgd.sdlc.adapters.persistence.auth;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.domain.auth.ApiKeyEntity;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ApiKeyJpaRepository extends JpaRepository<ApiKeyEntity, UUID> {
    Optional<ApiKeyEntity> findByKeyPrefix(String keyPrefix);
    List<ApiKeyEntity> findAllByOrderByCreatedAtDesc();
    void deleteByExpiresAtBeforeAndRevokedAtIsNotNull(Instant threshold);
}
