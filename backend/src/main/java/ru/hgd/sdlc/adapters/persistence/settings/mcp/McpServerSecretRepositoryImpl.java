package ru.hgd.sdlc.adapters.persistence.settings.mcp;

import org.springframework.stereotype.Repository;
import ru.hgd.sdlc.application.settings.mcp.McpServerSecretRepository;
import ru.hgd.sdlc.domain.settings.mcp.McpServerSecretEntity;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class McpServerSecretRepositoryImpl implements McpServerSecretRepository {
    private final McpServerSecretJpaRepository repository;

    public McpServerSecretRepositoryImpl(McpServerSecretJpaRepository repository) {
        this.repository = repository;
    }

    @Override
    public Optional<McpServerSecretEntity> findById(UUID id) {
        return repository.findById(id);
    }

    @Override
    public List<McpServerSecretEntity> findByServerId(UUID serverId) {
        return repository.findByServerId(serverId);
    }

    @Override
    public McpServerSecretEntity save(McpServerSecretEntity entity) {
        return repository.save(entity);
    }

    @Override
    public void deleteByServerId(UUID serverId) {
        repository.deleteByServerId(serverId);
    }

    @Override
    public void flush() {
        repository.flush();
    }
}
