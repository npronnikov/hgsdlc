package ru.hgd.sdlc.adapters.persistence.settings.mcp;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.domain.settings.mcp.McpServerSettingEntity;

import java.util.Optional;
import java.util.List;
import java.util.UUID;

public interface McpServerSettingsJpaRepository extends JpaRepository<McpServerSettingEntity, UUID> {
    List<McpServerSettingEntity> findByProjectIdIsNull();

    List<McpServerSettingEntity> findByProjectId(UUID projectId);

    Optional<McpServerSettingEntity> findByProjectIdIsNullAndCanonicalNameIgnoreCase(String canonicalName);

    Optional<McpServerSettingEntity> findByProjectIdAndCanonicalNameIgnoreCase(UUID projectId, String canonicalName);
}
