package ru.hgd.sdlc.application.settings.mcp;

import com.fasterxml.jackson.databind.JsonNode;

public record RenderMcpServerPreviewCommand(
        String codingAgent,
        String canonicalName,
        JsonNode config
) {}
