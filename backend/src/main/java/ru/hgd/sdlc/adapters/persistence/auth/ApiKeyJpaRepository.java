package ru.hgd.sdlc.adapters.persistence.auth;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.hgd.sdlc.domain.auth.ApiKeyEntity;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ApiKeyJpaRepository extends JpaRepository<ApiKeyEntity, UUID> {
    Optional<ApiKeyEntity> findByKeyPrefix(String keyPrefix);
    List<ApiKeyEntity> findAllByOrderByCreatedAtDesc();
    void deleteByExpiresAtBeforeAndRevokedAtIsNotNull(Instant threshold);

    @Modifying
    @Query("update ApiKeyEntity a set a.lastUsedAt = :now where a.id = :id")
    int touchLastUsed(@Param("id") UUID id, @Param("now") Instant now);
}
