package ru.hgd.sdlc.adapters.persistence.settings.mcp;

import org.springframework.stereotype.Repository;
import ru.hgd.sdlc.application.settings.mcp.McpServerSecretRepository;
import ru.hgd.sdlc.application.shared.secret.SecretStorePort;
import ru.hgd.sdlc.application.shared.secret.SecretUnavailableException;
import ru.hgd.sdlc.domain.settings.mcp.McpServerSecretEntity;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class McpServerSecretRepositoryImpl implements McpServerSecretRepository {
    private final McpServerSecretJpaRepository repository;
    private final SecretStorePort secretStore;

    public McpServerSecretRepositoryImpl(McpServerSecretJpaRepository repository, SecretStorePort secretStore) {
        this.repository = repository;
        this.secretStore = secretStore;
    }

    @Override
    public Optional<String> resolve(UUID id) {
        return findById(id)
                .map(McpServerSecretEntity::getSecretRef)
                .flatMap(reference -> {
                    try {
                        return Optional.of(new String(secretStore.resolve(reference), StandardCharsets.UTF_8));
                    } catch (SecretUnavailableException ex) {
                        return Optional.empty();
                    }
                });
    }

    @Override
    public Optional<McpServerSecretEntity> findById(UUID id) {
        return repository.findById(id).map(McpServerSecretPersistenceEntity::toDomain);
    }

    @Override
    public List<McpServerSecretEntity> findByServerId(UUID serverId) {
        return repository.findByServerId(serverId).stream().map(McpServerSecretPersistenceEntity::toDomain).toList();
    }

    @Override
    public McpServerSecretEntity save(McpServerSecretEntity entity) {
        return repository.save(McpServerSecretPersistenceEntity.fromDomain(entity)).toDomain();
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
