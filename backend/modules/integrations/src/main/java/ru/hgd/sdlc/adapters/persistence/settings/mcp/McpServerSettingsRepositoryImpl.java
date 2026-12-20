package ru.hgd.sdlc.adapters.persistence.settings.mcp;

import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.settings.mcp.McpServerSettingsRepository;
import ru.hgd.sdlc.domain.settings.mcp.McpServerSettingEntity;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Transactional
public class McpServerSettingsRepositoryImpl implements McpServerSettingsRepository {
    private final McpServerSettingsJpaRepository repository;

    public McpServerSettingsRepositoryImpl(McpServerSettingsJpaRepository repository) {
        this.repository = repository;
    }

    @Override
    public List<McpServerSettingEntity> findAll() {
        return repository.findAll().stream().map(McpServerSettingPersistenceEntity::toDomain).toList();
    }

    @Override
    public List<McpServerSettingEntity> findGlobal() {
        return repository.findByProjectIdIsNull().stream().map(McpServerSettingPersistenceEntity::toDomain).toList();
    }

    @Override
    public List<McpServerSettingEntity> findByProjectId(UUID projectId) {
        return repository.findByProjectId(projectId).stream().map(McpServerSettingPersistenceEntity::toDomain).toList();
    }

    @Override
    public Optional<McpServerSettingEntity> findById(UUID id) {
        return repository.findById(id).map(McpServerSettingPersistenceEntity::toDomain);
    }

    @Override
    public Optional<McpServerSettingEntity> lockById(UUID id) {
        return repository.lockById(id).map(McpServerSettingPersistenceEntity::toDomain);
    }

    @Override
    public Optional<McpServerSettingEntity> findByCanonicalName(String canonicalName) {
        return repository.findByProjectIdIsNullAndCanonicalNameIgnoreCase(canonicalName).map(McpServerSettingPersistenceEntity::toDomain);
    }

    @Override
    public Optional<McpServerSettingEntity> findByProjectIdAndCanonicalName(UUID projectId, String canonicalName) {
        return repository.findByProjectIdAndCanonicalNameIgnoreCase(projectId, canonicalName).map(McpServerSettingPersistenceEntity::toDomain);
    }

    @Override
    public McpServerSettingEntity save(McpServerSettingEntity entity) {
        return repository.saveAndFlush(McpServerSettingPersistenceEntity.fromDomain(entity)).toDomain();
    }

    @Override
    public void flush() {
        repository.flush();
    }

    @Override
    public void deleteById(UUID id) {
        repository.deleteById(id);
    }
}
