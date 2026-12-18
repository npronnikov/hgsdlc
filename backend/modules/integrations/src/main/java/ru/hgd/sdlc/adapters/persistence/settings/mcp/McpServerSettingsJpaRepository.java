package ru.hgd.sdlc.adapters.persistence.settings.mcp;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.List;
import java.util.UUID;

public interface McpServerSettingsJpaRepository extends JpaRepository<McpServerSettingPersistenceEntity, UUID> {
    List<McpServerSettingPersistenceEntity> findByProjectIdIsNull();

    List<McpServerSettingPersistenceEntity> findByProjectId(UUID projectId);

    Optional<McpServerSettingPersistenceEntity> findByProjectIdIsNullAndCanonicalNameIgnoreCase(String canonicalName);

    Optional<McpServerSettingPersistenceEntity> findByProjectIdAndCanonicalNameIgnoreCase(UUID projectId, String canonicalName);
}
