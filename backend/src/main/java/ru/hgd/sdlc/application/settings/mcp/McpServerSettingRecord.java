package ru.hgd.sdlc.application.settings.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record McpServerSettingRecord(
        UUID id,
        String canonicalName,
        String description,
        boolean enabled,
        McpTransport transport,
        JsonNode config,
        List<String> requiredEnv,
        String createdBy,
        Instant createdAt,
        String updatedBy,
        Instant updatedAt,
        long resourceVersion,
        UUID projectId
) {
    public McpServerSettingRecord {
        requiredEnv = requiredEnv == null ? List.of() : List.copyOf(requiredEnv);
    }
}
