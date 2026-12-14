package ru.hgd.sdlc.application.execution.mcp;

import java.util.Optional;
import java.util.UUID;

@FunctionalInterface
public interface McpSecretValueResolver {
    Optional<String> resolve(UUID secretId);
}
