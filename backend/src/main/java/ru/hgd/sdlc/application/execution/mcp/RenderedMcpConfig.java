package ru.hgd.sdlc.application.execution.mcp;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

public record RenderedMcpConfig(
        Map<Path, String> filesToWrite,
        List<String> additionalCliArgs,
        Map<String, Object> auditMetadata
) {
    public RenderedMcpConfig {
        filesToWrite = filesToWrite == null ? Map.of() : Map.copyOf(filesToWrite);
        additionalCliArgs = additionalCliArgs == null ? List.of() : List.copyOf(additionalCliArgs);
        auditMetadata = auditMetadata == null ? Map.of() : Map.copyOf(auditMetadata);
    }
}
