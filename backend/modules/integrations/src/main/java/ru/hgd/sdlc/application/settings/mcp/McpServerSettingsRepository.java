package ru.hgd.sdlc.application.settings.mcp;

import ru.hgd.sdlc.domain.settings.mcp.McpServerSettingEntity;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface McpServerSettingsRepository extends McpReferenceQueries {
    @Override
    default Optional<Boolean> findGlobalEnabled(String name) {
        return findByCanonicalName(name).map(McpServerSettingEntity::isEnabled);
    }

    List<McpServerSettingEntity> findAll();

    default List<McpServerSettingEntity> findGlobal() {
        return findAll().stream().filter(entity -> entity.getProjectId() == null).toList();
    }

    default List<McpServerSettingEntity> findByProjectId(UUID projectId) {
        return findAll().stream().filter(entity -> projectId.equals(entity.getProjectId())).toList();
    }

    Optional<McpServerSettingEntity> findById(UUID id);

    Optional<McpServerSettingEntity> lockById(UUID id);

    Optional<McpServerSettingEntity> findByCanonicalName(String canonicalName);

    default Optional<McpServerSettingEntity> findByProjectIdAndCanonicalName(UUID projectId, String canonicalName) {
        return findAll().stream()
                .filter(entity -> projectId.equals(entity.getProjectId()))
                .filter(entity -> canonicalName.equalsIgnoreCase(entity.getCanonicalName()))
                .findFirst();
    }

    McpServerSettingEntity save(McpServerSettingEntity entity);

    void flush();

    void deleteById(UUID id);
}
