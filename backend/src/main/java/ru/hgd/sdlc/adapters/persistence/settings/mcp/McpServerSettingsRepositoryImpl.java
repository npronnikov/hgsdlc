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
    private final ru.hgd.sdlc.application.shared.conflict.ConcurrentInsertConflictClassifier conflictClassifier;

    public McpServerSettingsRepositoryImpl(McpServerSettingsJpaRepository repository,
            ru.hgd.sdlc.application.shared.conflict.ConcurrentInsertConflictClassifier conflictClassifier) {
        this.repository = repository;
        this.conflictClassifier = conflictClassifier;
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
        try {
            return repository.saveAndFlush(entity);
        } catch (org.springframework.dao.DataIntegrityViolationException ex) {
            // P01: конкурентный create того же canonical_name (ux_mcp_server_settings_canonical_name)
            // — известный conflict 409; неизвестные integrity-сбои не маскируются.
            ru.hgd.sdlc.domain.shared.ConflictException conflict =
                    conflictClassifier.asConflictIfConcurrentlyCreated(
                            () -> repository.findByCanonicalNameIgnoreCase(entity.getCanonicalName())
                                    .filter(found -> !found.getId().equals(entity.getId())),
                            "MCP server setting already exists (created concurrently): " + entity.getCanonicalName());
            if (conflict != null) {
                throw conflict;
            }
            throw ex;
        }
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
