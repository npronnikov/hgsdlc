package ru.hgd.sdlc.adapters.internal.worker;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import ru.hgd.sdlc.application.settings.mcp.DiagnoseMcpServerCommand;

import java.util.UUID;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record WorkerMcpDiagnosticsRequest(String workerId, UUID incarnationId, long settingsRevision,
                                          UUID projectId, DiagnoseMcpServerCommand command) {
    public static final String PATH = "/internal/worker/mcp-servers/diagnose";
}
