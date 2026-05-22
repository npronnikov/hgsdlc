package ru.hgd.sdlc.adapters.persistence.settings.mcp;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.domain.settings.mcp.McpServerSecretEntity;

import java.util.List;
import java.util.UUID;

public interface McpServerSecretJpaRepository extends JpaRepository<McpServerSecretEntity, UUID> {
    List<McpServerSecretEntity> findByServerId(UUID serverId);

    void deleteByServerId(UUID serverId);
}
