package ru.hgd.sdlc.adapters.persistence.settings.mcp;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface McpServerSecretJpaRepository extends JpaRepository<McpServerSecretPersistenceEntity, UUID> {
    List<McpServerSecretPersistenceEntity> findByServerId(UUID serverId);

    void deleteByServerId(UUID serverId);
}
