package ru.hgd.sdlc.application.settings.mcp;

import ru.hgd.sdlc.domain.settings.mcp.McpServerSettingEntity;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface McpServerSettingsRepository {
    List<McpServerSettingEntity> findAll();

    Optional<McpServerSettingEntity> findById(UUID id);

    Optional<McpServerSettingEntity> findByCanonicalName(String canonicalName);

    McpServerSettingEntity save(McpServerSettingEntity entity);

    void flush();

    void deleteById(UUID id);
}
