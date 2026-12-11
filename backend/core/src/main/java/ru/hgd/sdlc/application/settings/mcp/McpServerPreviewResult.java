package ru.hgd.sdlc.application.settings.mcp;

import java.util.List;

public record McpServerPreviewResult(
        String codingAgent,
        String format,
        String path,
        String content,
        List<String> additionalCliArgs
) {
    public McpServerPreviewResult {
        additionalCliArgs = additionalCliArgs == null ? List.of() : List.copyOf(additionalCliArgs);
    }
}
