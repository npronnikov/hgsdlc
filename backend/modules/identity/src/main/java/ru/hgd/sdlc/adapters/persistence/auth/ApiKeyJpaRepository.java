package ru.hgd.sdlc.adapters.persistence.auth;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ApiKeyJpaRepository extends JpaRepository<ApiKeyPersistenceEntity, UUID> {
    Optional<ApiKeyPersistenceEntity> findByKeyPrefix(String keyPrefix);
    List<ApiKeyPersistenceEntity> findAllByOrderByCreatedAtDesc();

    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from ApiKeyEntity a where a.id = :id")
    Optional<ApiKeyPersistenceEntity> findForUpdate(@Param("id") UUID id);

    @Modifying
    @Query("update ApiKeyEntity a set a.lastUsedAt = :now where a.id = :id")
    int touchLastUsed(@Param("id") UUID id, @Param("now") Instant now);
}
