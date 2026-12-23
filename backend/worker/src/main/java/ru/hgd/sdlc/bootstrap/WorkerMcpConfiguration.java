package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.internal.worker.WorkerMcpDiagnosticsController;
import ru.hgd.sdlc.adapters.persistence.settings.mcp.McpServerSecretRepositoryImpl;
import ru.hgd.sdlc.adapters.plugin.agent.mcp.AgentMcpDiagnosticsAdapter;
import ru.hgd.sdlc.adapters.plugin.agent.mcp.AgentMcpProbe;
import ru.hgd.sdlc.application.execution.mcp.McpWorkspaceMaterializer;
import ru.hgd.sdlc.application.project.port.in.ProjectAccess;
import ru.hgd.sdlc.application.settings.mcp.McpDiagnosticsService;
import ru.hgd.sdlc.application.settings.mcp.McpSettingsValidator;

@Import({
        WorkerMcpDiagnosticsController.class,
        McpDiagnosticsService.class, McpSettingsValidator.class, AgentMcpDiagnosticsAdapter.class,
        AgentMcpProbe.class,
        McpWorkspaceMaterializer.class,
        McpServerSecretRepositoryImpl.class
})
public class WorkerMcpConfiguration {
    @Bean
    McpDiagnosticsService.ProjectMcpAccess projectMcpAccess(ProjectAccess projects) {
        return projects::requireProjectMcpManage;
    }
}
