package ru.hgd.sdlc.application.settings.mcp;

import com.fasterxml.jackson.databind.JsonNode;

public record CreateMcpServerSettingCommand(
        String canonicalName,
        String description,
        boolean enabled,
        JsonNode config
) {
}
