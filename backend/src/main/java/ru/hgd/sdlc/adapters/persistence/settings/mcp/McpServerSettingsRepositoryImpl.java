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
        return repository.findAll();
    }

    @Override
    public Optional<McpServerSettingEntity> findById(UUID id) {
        return repository.findById(id);
    }

    @Override
    public Optional<McpServerSettingEntity> findByCanonicalName(String canonicalName) {
        return repository.findByCanonicalNameIgnoreCase(canonicalName);
    }

    @Override
    public McpServerSettingEntity save(McpServerSettingEntity entity) {
        return repository.save(entity);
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
