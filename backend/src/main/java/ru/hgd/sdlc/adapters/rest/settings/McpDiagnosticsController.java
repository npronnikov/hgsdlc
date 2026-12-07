package ru.hgd.sdlc.adapters.rest.settings;

import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.settings.mcp.DiagnoseMcpServerCommand;
import ru.hgd.sdlc.application.settings.mcp.McpDiagnosticResult;
import ru.hgd.sdlc.application.settings.mcp.McpDiagnosticsService;
import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;

@RestController
@RequiredArgsConstructor
public class McpDiagnosticsController {
    private final McpDiagnosticsService diagnosticsService;

    @PostMapping("/api/settings/mcp-servers/diagnose")
    public McpDiagnosticResult diagnoseGlobal(@RequestBody DiagnoseMcpServerCommand command,
            @AuthenticationPrincipal User user) {
        return diagnosticsService.diagnose(user, null, command);
    }

    @PostMapping("/api/projects/{projectId}/mcp-servers/diagnose")
    public McpDiagnosticResult diagnoseProject(@PathVariable UUID projectId,
            @RequestBody DiagnoseMcpServerCommand command, @AuthenticationPrincipal User user) {
        return diagnosticsService.diagnose(user, projectId, command);
    }
}
