package ru.hgd.sdlc.application.settings.mcp;

import com.fasterxml.jackson.databind.JsonNode;

public record UpdateMcpServerSettingCommand(
        String canonicalName,
        String description,
        boolean enabled,
        JsonNode config,
        Long resourceVersion
) {
}
