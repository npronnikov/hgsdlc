package ru.hgd.sdlc.application.settings.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;

public record UpdateMcpServerSettingCommand(
        String canonicalName,
        String description,
        boolean enabled,
        McpTransport transport,
        JsonNode config,
        Long resourceVersion
) {
}
