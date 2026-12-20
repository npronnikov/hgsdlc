package ru.hgd.sdlc.adapters.persistence.settings.mcp;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.List;
import java.util.UUID;

public interface McpServerSettingsJpaRepository extends JpaRepository<McpServerSettingPersistenceEntity, UUID> {
    List<McpServerSettingPersistenceEntity> findByProjectIdIsNull();

    List<McpServerSettingPersistenceEntity> findByProjectId(UUID projectId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select server from McpServerSettingEntity server where server.id = :id")
    Optional<McpServerSettingPersistenceEntity> lockById(@Param("id") UUID id);

    Optional<McpServerSettingPersistenceEntity> findByProjectIdIsNullAndCanonicalNameIgnoreCase(String canonicalName);

    Optional<McpServerSettingPersistenceEntity> findByProjectIdAndCanonicalNameIgnoreCase(UUID projectId, String canonicalName);
}
