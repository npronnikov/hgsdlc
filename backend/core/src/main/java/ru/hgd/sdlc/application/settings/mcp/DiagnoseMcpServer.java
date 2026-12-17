package ru.hgd.sdlc.application.settings.mcp;

import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;

public interface DiagnoseMcpServer {
    McpDiagnosticResult diagnose(User actor, UUID projectId, DiagnoseMcpServerCommand command);
}
