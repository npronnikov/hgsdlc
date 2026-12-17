package ru.hgd.sdlc.adapters.rest.settings;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.settings.mcp.DiagnoseMcpServer;
import ru.hgd.sdlc.application.settings.mcp.DiagnoseMcpServerCommand;
import ru.hgd.sdlc.application.settings.mcp.McpDiagnosticResult;
import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;

@RestController
public class McpDiagnosticsController {
    private final DiagnoseMcpServer diagnosticsService;

    public McpDiagnosticsController(DiagnoseMcpServer diagnosticsService) {
        this.diagnosticsService = diagnosticsService;
    }

    @PostMapping({"/api/settings/mcp-servers/diagnose", "/api/projects/{projectId}/mcp-servers/diagnose"})
    public McpDiagnosticResult diagnose(@PathVariable(required = false) UUID projectId,
            @RequestBody DiagnoseMcpServerCommand command, @AuthenticationPrincipal User user) {
        return diagnosticsService.diagnose(user, projectId, command);
    }
}
