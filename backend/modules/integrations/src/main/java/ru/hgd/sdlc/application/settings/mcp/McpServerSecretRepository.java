package ru.hgd.sdlc.application.settings.mcp;

import ru.hgd.sdlc.domain.settings.mcp.McpServerSecretEntity;
import ru.hgd.sdlc.application.execution.mcp.McpSecretValueResolver;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface McpServerSecretRepository extends McpSecretValueResolver {
    Optional<McpServerSecretEntity> findById(UUID id);

    List<McpServerSecretEntity> findByServerId(UUID serverId);

    McpServerSecretEntity save(McpServerSecretEntity entity);

    void deleteByServerId(UUID serverId);

    void flush();
}
