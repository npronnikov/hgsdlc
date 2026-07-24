package ru.hgd.sdlc.adapters.persistence.settings.mcp;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.domain.settings.mcp.McpServerSettingEntity;

import java.util.Optional;
import java.util.UUID;

public interface McpServerSettingsJpaRepository extends JpaRepository<McpServerSettingEntity, UUID> {
    Optional<McpServerSettingEntity> findByCanonicalNameIgnoreCase(String canonicalName);
}
