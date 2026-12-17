package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.internal.worker.WorkerMcpDiagnosticsController;
import ru.hgd.sdlc.adapters.persistence.settings.mcp.McpServerSecretRepositoryImpl;
import ru.hgd.sdlc.adapters.plugin.agent.mcp.AgentMcpDiagnosticsAdapter;
import ru.hgd.sdlc.adapters.plugin.agent.mcp.ClaudeMcpDiagnostics;
import ru.hgd.sdlc.adapters.plugin.agent.mcp.CodexMcpDiagnostics;
import ru.hgd.sdlc.adapters.plugin.agent.mcp.QwenMcpDiagnostics;
import ru.hgd.sdlc.application.execution.mcp.McpWorkspaceMaterializer;
import ru.hgd.sdlc.application.settings.mcp.McpDiagnosticsService;
import ru.hgd.sdlc.application.settings.mcp.McpSettingsValidator;

@Import({
        WorkerMcpDiagnosticsController.class,
        McpDiagnosticsService.class, McpSettingsValidator.class, AgentMcpDiagnosticsAdapter.class,
        ClaudeMcpDiagnostics.class, CodexMcpDiagnostics.class, QwenMcpDiagnostics.class,
        McpWorkspaceMaterializer.class,
        McpServerSecretRepositoryImpl.class,
        McpRendererConfiguration.class
})
public class WorkerMcpConfiguration {
}
